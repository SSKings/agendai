-- Fase 3b2: operação dos eventos. O worker mede o outbox (alerta de outbox parado) e apaga o que já não serve. Sem
-- estabelecimento na transação (o RLS esconderia tudo), então, como na V10, funções que fazem só isto com os direitos
-- do dono das tabelas.

-- Pendentes e a idade do mais antigo: só números, nenhum conteúdo.
CREATE FUNCTION outbox_backlog()
    RETURNS TABLE (pending bigint, oldest timestamptz)
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$
    SELECT count(*), min(created_at) FROM outbox_events WHERE published_at IS NULL
$$;

-- Publicados há mais de `before` (o conteúdo já saiu na publicação; sobra id, tipo e datas). Os pendentes nunca:
-- esperam o broker voltar. Até `max_rows` por chamada (no máximo 10 mil): uma passada não segura a tabela. O banco
-- garante um piso (nada publicado há menos de 1 dia sai), seja qual for o `before` de quem chamou. Pelas posições
-- físicas (ctid): a deleção não depende do plano que o otimizador escolher para a subconsulta.
CREATE FUNCTION outbox_purge(before timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE n integer;
BEGIN
    DELETE FROM outbox_events WHERE ctid = ANY (ARRAY(
        SELECT ctid FROM outbox_events
         WHERE published_at IS NOT NULL AND published_at < LEAST(before, now() - interval '1 day')
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000))
           FOR UPDATE SKIP LOCKED));
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END
$$;

-- Idempotência do worker: guardar o id além do tempo em que o evento ainda pode chegar de novo (novas tentativas por
-- até 3 h, fila de falhas por até 7 dias, reenvio dela) não protege nada. Piso no banco: nada processado há menos de
-- 10 dias sai — um bug ou uma injeção de SQL que chame isto com "agora" não apaga a idempotência (e-mail em dobro).
CREATE FUNCTION processed_events_purge(before timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE n integer;
BEGIN
    DELETE FROM processed_events WHERE ctid = ANY (ARRAY(
        SELECT ctid FROM processed_events
         WHERE processed_at < LEAST(before, now() - interval '10 days')
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000))
           FOR UPDATE SKIP LOCKED));
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END
$$;

-- a limpeza procura pela data de publicação / de processamento
CREATE INDEX ix_outbox_published ON outbox_events (published_at) WHERE published_at IS NOT NULL;
CREATE INDEX ix_processed_events_at ON processed_events (processed_at);
