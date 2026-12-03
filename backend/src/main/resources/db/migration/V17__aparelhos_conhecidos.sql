-- Fase 3.5d: aparelhos conhecidos de cada conta, para avisar por e-mail um login de aparelho novo. O aparelho é um
-- cookie HttpOnly com 256 bits aleatórios (agendai_device); aqui fica só o SHA-256 dele. No máximo 20 por conta (a
-- aplicação apaga o mais antigo). Sem RLS, como users: a conta é global.
CREATE TABLE known_devices (
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device_hash  VARCHAR(64) NOT NULL CHECK (device_hash ~ '^[0-9a-f]{64}$'),
    first_seen   TIMESTAMPTZ NOT NULL,
    last_seen    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, device_hash)
);
