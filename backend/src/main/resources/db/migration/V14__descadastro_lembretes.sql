-- Fase 3d1: descadastro dos lembretes (LGPD, antispam). Cada lembrete leva um link próprio; quem o usa deixa de
-- receber os lembretes daquele estabelecimento por aquele canal (os avisos do próprio agendamento — confirmação,
-- cancelamento — seguem: são da transação, não lembretes). O token vai no e-mail (e passa pelo outbox e pela fila até
-- ser entregue, como o link pessoal); no banco fica só o hash (V7). Por canal: hoje só 'email'; o WhatsApp (3d2) entra
-- com o telefone como endereço, sem mudar estas tabelas.

-- Os links enviados: token (hash) → estabelecimento, canal e endereço (hash). Valem 90 dias. Só o dono mexe, pelas
-- funções (como reminders_sent: sem RLS, o estabelecimento vem da chave e quem chama já passou pelo guard).
CREATE TABLE reminder_links (
    token_hash   BYTEA       PRIMARY KEY,
    tenant_id    UUID        NOT NULL REFERENCES tenants (id) ON DELETE CASCADE,
    channel      VARCHAR(16) NOT NULL CHECK (channel IN ('email')),
    address_hash BYTEA       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_reminder_links_created ON reminder_links (created_at);
CREATE INDEX ix_reminder_links_tenant ON reminder_links (tenant_id);   -- o ON DELETE CASCADE não varre a tabela

-- Quem não quer lembretes de um estabelecimento por um canal: só o hash do endereço. Fica enquanto o estabelecimento
-- existir (lista de supressão: o interesse é do próprio titular — não voltar a receber); é dado pseudonimizado (hash
-- sem sal de um endereço conhecido se confirma por dicionário), não anônimo — docs/seguranca.md.
CREATE TABLE reminder_opt_outs (
    tenant_id    UUID        NOT NULL REFERENCES tenants (id) ON DELETE CASCADE,
    channel      VARCHAR(16) NOT NULL CHECK (channel IN ('email')),
    address_hash BYTEA       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, channel, address_hash)
);

DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT DISTINCT c.relname, a.grantee FROM pg_class c, aclexplode(c.relacl) a
              WHERE c.oid IN ('public.reminder_links'::regclass, 'public.reminder_opt_outs'::regclass)
                AND a.grantee <> c.relowner
    LOOP
        EXECUTE format('REVOKE ALL ON public.%I FROM %s', r.relname,
                       CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE r.grantee::regrole::text END);
    END LOOP;
END $$;

-- O mesmo endereço com outra caixa ou espaço é o mesmo destinatário. Caixa baixa "C": só ASCII, igual em qualquer
-- configuração de idioma do banco (o hash não muda se a collation mudar).
CREATE FUNCTION reminder_address_hash(address text) RETURNS bytea
    LANGUAGE sql IMMUTABLE SET search_path = public, pg_temp AS
$$ SELECT sha256(convert_to(lower(btrim(address) COLLATE "C"), 'UTF8')) $$;

-- Worker: um link novo para o lembrete por e-mail (244 bits aleatórios; só o hash fica). Devolve o token em claro.
CREATE FUNCTION reminder_link(tenant uuid, email varchar) RETURNS varchar
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE token varchar := replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '');
BEGIN
    IF tenant IS NULL OR email IS NULL OR btrim(email) = '' THEN
        RAISE EXCEPTION 'link de descadastro sem estabelecimento ou e-mail';
    END IF;
    INSERT INTO reminder_links (token_hash, tenant_id, channel, address_hash, created_at)
    VALUES (sha256(convert_to(token, 'UTF8')), tenant, 'email', reminder_address_hash(email), now());
    RETURN token;
END
$$;

-- API (página pública, sem login), depois do guard da página (PublicAccess: formato do link, estabelecimento, RLS da
-- transação): com um link válido (até 90 dias) DESTE estabelecimento, descadastra ou desfaz, no canal do link.
-- Devolve se o link valeu; desconhecido, vencido ou de outro estabelecimento: false (a API responde 404, sem dizer qual).
CREATE FUNCTION reminder_opt_out(tenant uuid, token text, opt_out boolean) RETURNS boolean
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE link record;
BEGIN
    SELECT l.channel, l.address_hash INTO link
      FROM reminder_links l
     WHERE l.token_hash = sha256(convert_to(COALESCE(token, ''), 'UTF8'))
       AND l.created_at > now() - interval '90 days'
       AND l.tenant_id = tenant;
    IF NOT FOUND THEN
        RETURN false;
    END IF;
    IF opt_out THEN
        INSERT INTO reminder_opt_outs (tenant_id, channel, address_hash, created_at)
        VALUES (tenant, link.channel, link.address_hash, now()) ON CONFLICT DO NOTHING;
    ELSE
        DELETE FROM reminder_opt_outs WHERE tenant_id = tenant AND channel = link.channel AND address_hash = link.address_hash;
    END IF;
    RETURN true;
END
$$;

-- Lembretes (V13) com três mudanças: quem se descadastrou do e-mail daquele estabelecimento não recebe (fica marcado,
-- como o sem e-mail verificado); e-mail vazio conta como sem e-mail (o link não seria criado e o lote inteiro
-- desfaria, a cada minuto); e volta também o endereço público do estabelecimento (o link de descadastro).
DROP FUNCTION reminders_claim(integer);
CREATE FUNCTION reminders_claim(max_rows integer)
    RETURNS TABLE (booking_id uuid, tenant_id uuid, kind varchar, email varchar, customer_name varchar, starts_at timestamptz,
                   time_zone varchar, business_name varchar, service_name varchar, professional_name varchar,
                   business_slug varchar)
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
    ), addressed AS (
        SELECT d.*, c.name AS customer_name,
               CASE WHEN d.contact_email IS NOT NULL THEN d.contact_email
                    WHEN EXISTS (SELECT 1 FROM bookings v
                                  WHERE v.tenant_id = d.tenant_id AND v.customer_id = d.customer_id
                                    AND v.source = 'PUBLIC' AND v.status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
                                    AND lower(v.contact_email) = lower(c.email)) THEN c.email END AS email_to
          FROM marked m
          JOIN due d ON d.id = m.booking_id AND d.kind = m.kind
          JOIN customers c ON c.id = d.customer_id
    )
    SELECT a.id, a.tenant_id, a.kind::varchar,
           (CASE WHEN NOT EXISTS (SELECT 1 FROM reminder_opt_outs o
                                   WHERE o.tenant_id = a.tenant_id AND o.channel = 'email'
                                     AND o.address_hash = reminder_address_hash(a.email_to))
                 THEN NULLIF(btrim(a.email_to), '') END)::varchar,   -- vazio conta como sem e-mail (não trava o lote)
           COALESCE(a.contact_name, a.customer_name)::varchar, a.starts_at, t.time_zone, t.name, s.name, p.name, t.slug
      FROM addressed a
      JOIN tenants t ON t.id = a.tenant_id
      JOIN services s ON s.id = a.service_id
      JOIN professionals p ON p.id = a.professional_id;
END
$$;

-- O lembrete pode levar o link de descadastro (cabeçalho List-Unsubscribe): só http/https — em produção o validador já
-- exige https no endereço do front — e sem espaço, quebra de linha nem < > (nada que injete cabeçalho no e-mail). O
-- resto da regra da V13 segue.
CREATE OR REPLACE FUNCTION outbox_enqueue(tenant uuid, event_type varchar, content jsonb, at_ts timestamptz) RETURNS uuid
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE new_id uuid := gen_random_uuid();
BEGIN
    IF event_type IS DISTINCT FROM 'notification.reminder.v1' THEN
        RAISE EXCEPTION 'tipo de evento não permitido: %', event_type;
    END IF;
    IF content IS NULL OR jsonb_typeof(content) <> 'object' OR octet_length(content::text) > 16384
       OR NOT ((SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(content) k)
               IN (ARRAY['subject', 'text', 'to'], ARRAY['subject', 'text', 'to', 'unsubscribe']))
       OR jsonb_typeof(content -> 'to') <> 'string' OR jsonb_typeof(content -> 'subject') <> 'string'
       OR jsonb_typeof(content -> 'text') <> 'string'
       OR (content ? 'unsubscribe' AND (jsonb_typeof(content -> 'unsubscribe') <> 'string'
                                         OR content ->> 'unsubscribe' !~ '^https?://[^[:space:]<>]+$')) THEN
        RAISE EXCEPTION 'conteúdo do evento inválido: um e-mail de texto (to, subject, text e, opcional, unsubscribe http/https) de até 16 KB';
    END IF;
    INSERT INTO outbox_events (id, tenant_id, type, payload, created_at)
    VALUES (new_id, tenant, event_type, content, LEAST(at_ts, now()));
    RETURN new_id;
END
$$;

-- A limpeza dos lembretes leva junto os links vencidos (mais de 90 dias): eles já não servem para nada.
CREATE OR REPLACE FUNCTION reminders_purge(before timestamptz, max_rows integer) RETURNS integer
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
    DELETE FROM reminder_links WHERE ctid = ANY (ARRAY(
        SELECT ctid FROM reminder_links
         WHERE created_at < now() - interval '90 days'
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000))
           FOR UPDATE SKIP LOCKED));
    RETURN n;
END
$$;

REVOKE EXECUTE ON FUNCTION reminder_address_hash(text), reminder_link(uuid, varchar), reminder_opt_out(uuid, text, boolean),
    reminders_claim(integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION reminder_link(uuid, varchar), reminders_claim(integer) TO agendai_role_worker;
GRANT EXECUTE ON FUNCTION reminder_opt_out(uuid, text, boolean) TO agendai_role_api;
