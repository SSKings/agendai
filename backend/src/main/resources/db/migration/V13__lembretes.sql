-- Fase 3c2: lembretes 24 h e 2 h antes do atendimento, por e-mail, enviados pelo worker (que não tem tabela de
-- estabelecimento: tudo por função, como na V12). Regra entre instâncias (docs/arquitetura.md): trabalho por linha →
-- SKIP LOCKED, e uma restrição única garante cada lembrete uma vez.

-- O que já foi lembrado. A chave inclui o horário por defesa (a remarcação cria outro agendamento). Só o dono mexe
-- (pelas funções): sai de todo mundo, como a idempotência na V12 (num banco antigo, os privilégios padrão de antes da
-- 3c1 ainda davam DML ao login da API).
CREATE TABLE reminders_sent (
    booking_id UUID        NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    kind       VARCHAR(8)  NOT NULL CHECK (kind IN ('24h', '2h')),
    starts_at  TIMESTAMPTZ NOT NULL,
    sent_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (booking_id, kind, starts_at)
);
CREATE INDEX ix_reminders_sent_starts ON reminders_sent (starts_at);
DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT DISTINCT a.grantee FROM pg_class c, aclexplode(c.relacl) a
              WHERE c.oid = 'public.reminders_sent'::regclass AND a.grantee <> c.relowner
    LOOP
        EXECUTE format('REVOKE ALL ON public.reminders_sent FROM %s',
                       CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE r.grantee::regrole::text END);
    END LOOP;
END $$;

-- os candidatos: confirmados que começam nas próximas 24 h
CREATE INDEX ix_bookings_confirmed_start ON bookings (starts_at) WHERE status = 'CONFIRMED';

-- Reivindica até max_rows lembretes vencidos e os marca como enviados (na transação de quem chamou: se ela desfaz, o
-- lembrete volta). O relógio é o do banco: quem chama não escolhe a hora (senão o login do worker leria os contatos de
-- agendamentos de qualquer época, e um relógio adiantado marcaria lembretes antes do tempo). Janelas: 24h — começa
-- em mais de 6 h e em até 24 h (atrasado, com o worker parado, e já perto do de 2 h, não sai: seriam dois e-mails
-- seguidos); 2h — começa em até 2 h e ainda não começou.
-- Pela página (source PUBLIC), só o que já estava confirmado antes de a janela abrir: quem agendou já dentro dela
-- acabou de receber a confirmação. "Confirmado até": pending_until (o código só vale até ali; V7) ou, sem pendente
-- (remarcação pelo link pessoal), created_at — valores que não mudam depois, ao contrário de updated_at.
-- Destinatário: só e-mail VERIFICADO — o de quem confirmou o código pela página (bookings.contact_*, V7; o cadastro
-- por telefone pode ser de outra pessoa) ou, no agendamento pelo painel, o do cadastro se ele já confirmou um código
-- neste estabelecimento. E-mail digitado no painel, ou deixado por uma reserva nunca confirmada, não recebe nada: o
-- Agendaí não manda e-mail para endereço que ninguém confirmou. Devolve também os sem destinatário (email nulo):
-- ficam marcados, e quem chama conta o lote inteiro. O que já foi lembrado sai antes do LIMIT (senão um lote cheio de
-- lembrados travaria a fila). FOR NO KEY UPDATE OF b SKIP LOCKED: várias instâncias dividem os agendamentos sem
-- segurar as chaves estrangeiras de ninguém; a chave primária de reminders_sent é a rede.
CREATE FUNCTION reminders_claim(max_rows integer)
    RETURNS TABLE (booking_id uuid, tenant_id uuid, kind varchar, email varchar, customer_name varchar, starts_at timestamptz,
                   time_zone varchar, business_name varchar, service_name varchar, professional_name varchar)
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
#variable_conflict use_column
DECLARE now_ts timestamptz := now();
BEGIN
    RETURN QUERY
    WITH due AS (
        SELECT b.id, b.tenant_id, b.starts_at, b.customer_id, b.service_id, b.professional_id, b.contact_email,
               b.contact_name, w.kind
          FROM bookings b
         CROSS JOIN LATERAL (SELECT CASE WHEN b.starts_at - now_ts > interval '6 hours' THEN '24h'
                                         WHEN b.starts_at - now_ts <= interval '2 hours' THEN '2h' END AS kind) w
         WHERE b.status = 'CONFIRMED'
           AND b.starts_at > now_ts AND b.starts_at <= now_ts + interval '24 hours'
           AND w.kind IS NOT NULL
           AND (b.source <> 'PUBLIC'
                OR COALESCE(b.pending_until, b.created_at)
                   <= b.starts_at - CASE w.kind WHEN '24h' THEN interval '24 hours' ELSE interval '2 hours' END)
           AND NOT EXISTS (SELECT 1 FROM reminders_sent r
                            WHERE r.booking_id = b.id AND r.kind = w.kind AND r.starts_at = b.starts_at)
         ORDER BY b.starts_at
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 500))
           FOR NO KEY UPDATE OF b SKIP LOCKED
    ), marked AS (
        INSERT INTO reminders_sent (booking_id, kind, starts_at, sent_at)
        SELECT d.id, d.kind, d.starts_at, now_ts FROM due d
        ON CONFLICT DO NOTHING
        RETURNING reminders_sent.booking_id, reminders_sent.kind
    )
    SELECT d.id, d.tenant_id, d.kind::varchar,
           (CASE WHEN d.contact_email IS NOT NULL THEN d.contact_email
                 WHEN EXISTS (SELECT 1 FROM bookings v
                               WHERE v.tenant_id = d.tenant_id AND v.customer_id = d.customer_id
                                 AND v.source = 'PUBLIC' AND v.status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
                                 AND lower(v.contact_email) = lower(c.email)) THEN c.email END)::varchar,
           COALESCE(d.contact_name, c.name)::varchar, d.starts_at, t.time_zone, t.name, s.name, p.name
      FROM marked m
      JOIN due d ON d.id = m.booking_id AND d.kind = m.kind
      JOIN customers c ON c.id = d.customer_id
      JOIN tenants t ON t.id = d.tenant_id
      JOIN services s ON s.id = d.service_id
      JOIN professionals p ON p.id = d.professional_id;
END
$$;

-- O worker grava o lembrete no outbox (sem estabelecimento na sessão, o RLS recusaria o INSERT direto). Só o tipo de
-- lembrete (fila própria: um pico de lembretes não atrasa os avisos de confirmação e cancelamento) e só um e-mail de
-- texto: exatamente to, subject e text, pequenos.
CREATE FUNCTION outbox_enqueue(tenant uuid, event_type varchar, content jsonb, at_ts timestamptz) RETURNS uuid
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE new_id uuid := gen_random_uuid();
BEGIN
    IF event_type IS DISTINCT FROM 'notification.reminder.v1' THEN
        RAISE EXCEPTION 'tipo de evento não permitido: %', event_type;
    END IF;
    IF content IS NULL OR jsonb_typeof(content) <> 'object' OR octet_length(content::text) > 16384
       OR (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(content) k) <> ARRAY['subject', 'text', 'to']
       OR jsonb_typeof(content -> 'to') <> 'string' OR jsonb_typeof(content -> 'subject') <> 'string'
       OR jsonb_typeof(content -> 'text') <> 'string' THEN
        RAISE EXCEPTION 'conteúdo do evento inválido: um e-mail de texto (to, subject, text) de até 16 KB';
    END IF;
    INSERT INTO outbox_events (id, tenant_id, type, payload, created_at)
    VALUES (new_id, tenant, event_type, content, LEAST(at_ts, now()));
    RETURN new_id;
END
$$;

-- Os lembretes de atendimentos que já passaram há mais de 7 dias não protegem mais nada.
CREATE FUNCTION reminders_purge(before timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE n integer;
BEGIN
    DELETE FROM reminders_sent WHERE ctid = ANY (ARRAY(
        SELECT ctid FROM reminders_sent
         WHERE starts_at < LEAST(before, now() - interval '7 days')
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000))
           FOR UPDATE SKIP LOCKED));
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END
$$;

REVOKE EXECUTE ON FUNCTION reminders_claim(integer), outbox_enqueue(uuid, varchar, jsonb, timestamptz),
    reminders_purge(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION reminders_claim(integer), outbox_enqueue(uuid, varchar, jsonb, timestamptz),
    reminders_purge(timestamptz, integer) TO agendai_role_worker;
