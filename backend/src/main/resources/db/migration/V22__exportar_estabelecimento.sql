-- Fase 3.5g2a: exportar o estabelecimento. Os clientes saem do mais recente para trás, com teto (20.000): sem este
-- índice, o banco leria todos os clientes do estabelecimento para ordenar. (Os agendamentos usam ix_bookings_tenant_start.)
CREATE INDEX ix_customers_tenant_created ON customers (tenant_id, created_at DESC, id DESC);
