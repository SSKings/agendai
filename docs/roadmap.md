# Roadmap

Cada fase termina com o app utilizável, **100% coberto por testes**, revisado em segurança e com as metas de
desempenho da fase medidas. Nenhuma fase começa antes de a anterior estar mergeada.

| Fase | Conteúdo | Situação |
|---|---|---|
| 0 — Fundação | Base do projeto e rede de proteção no CI | concluída (PR #1) |
| 1 — Agenda | Serviços, profissionais, expediente, horários livres, agendamento sem conflito | concluída (PRs #6–#10) |
| 2 — Agendamento público | Link público, reserva temporária, confirmação por código, cancelar/remarcar | concluída (PRs #11–#14) |
| 3 — Eventos e notificações | Outbox, RabbitMQ, worker, lembretes | em andamento: 3a a 3d1 concluídas (PRs #15, #16, #18, #21, #25, #26); falta 3d2 WhatsApp (espera as credenciais da API oficial) |
| 3.5 — Conta e acesso | Recuperar senha, confirmar e-mail, avisos e limites da conta, editar conta e estabelecimento, RLS por papel, auditoria, ciclo de vida, sessões por aparelho, TOTP, termos | em andamento: 3.5a a 3.5g3 concluídas (PRs #27–#37 e #39: 3.5g2a exportar #35, 3.5g2b encerrar #36, 3.5g2c excluir a conta #37, 3.5g3 cadastro só de profissional #39); backups cifrados (ADR-019, PR #38); 3.5h1 sessões por aparelho e limpeza das contas (PR #40); falta 3.5h2 e 3.5i |
| 4 — Lista de espera e indicadores | Oferta de vaga, política de cancelamento, faltas, painel | |
| 5 — Nuvem | Terraform na AWS, deploy contínuo, demo pública | |

## Critério de pronto (vale para toda fase)

- [ ] Testes escritos antes; **100% de cobertura** de linhas e ramos (exceções listadas e justificadas)
- [ ] Mutação (PIT) ≥ 95% no domínio e na segurança
- [ ] Controles de segurança da fase com teste que falha sem eles; revisão do `revisor-seguranca` registrada
- [ ] Metas de desempenho da fase medidas com k6 e dentro do SLO; revisão do `revisor-desempenho`
- [ ] Contrato da API atualizado; tipos do front regerados
- [ ] Documentação atualizada (produto, arquitetura, segurança, ADRs)
- [ ] CI verde, inclusive a pilha de produção com upgrade e o scan de imagens

## Fase 0 — Fundação

**Entrega:** repositório pronto para o desenvolvimento com toda a rede de proteção, antes de qualquer funcionalidade.

- Backend Spring Boot 4 (Java 17), Flyway, Testcontainers com PostgreSQL e Redis. O RabbitMQ entra na fase 3, junto
  com o primeiro evento (outbox): antes disso seria infraestrutura sem uso para manter e escanear.
- Frontend React + TypeScript + Vite + Tailwind, com Vitest.
- Login da equipe (cadastro do dono, senha forte, bloqueio progressivo, access + refresh token com rotação).
- Estabelecimento (tenant) e isolamento em três camadas, inclusive RLS.
- CI: testes com cobertura 100%, PIT, contrato OpenAPI, migrações imutáveis, ArchUnit, pilha de produção com upgrade,
  Trivy, CodeQL; Dependabot; `main` protegida.
- Docker Compose de dev e de produção (nginx TLS, três usuários no banco, containers sem root).

**Testes-chave:** isolamento de todas as rotas (com o RLS sozinho também barrando); rotação e reuso de refresh token;
API não sobe com configuração insegura.

## Fase 1 — Agenda

Em quatro PRs: **1a** catálogo e equipe (serviços, profissionais, quem faz o quê) — PR #6; **1b** expediente, bloqueios
e horários livres — PR #7; **1c** agendamento sem conflito (restrição de exclusão no banco, agendamento manual pelos
horários livres, agenda do dia/semana, atendido/falta/cancelado) — PR #8; **1d** convite para a equipe (vínculo de um
profissional a uma conta), que também restringe o profissional à própria agenda.

- Serviços (duração, preço, preparo), profissionais, quem faz o quê, convite para a equipe.
- Expediente por profissional e dia, bloqueios e feriados.
- Cálculo de horários livres (fuso do estabelecimento) e agendamento manual pelo painel.
- Restrição de exclusão no banco (nunca dois agendamentos sobrepostos).
- Agenda do dia e da semana; marcar atendido, falta, cancelado.

**Testes-chave:** 100 pedidos simultâneos no mesmo horário → 1 agendamento; horários livres na virada do dia UTC ×
local; expediente alterado não apaga agendamentos. **Desempenho:** agenda da semana e horários livres dentro do SLO.

## Fase 2 — Agendamento público

Em quatro PRs: **2a** página pública por link, só leitura (serviço → profissional → dia → horários livres), com limite
por IP próprio; **2b** reserva temporária no Redis e confirmação por código no e-mail — PR #12; **2c** link pessoal para cancelar ou
remarcar e política do estabelecimento — PR #13; **2d** cache dos horários livres (ADR-012) e LGPD (exportar e apagar os
dados de um cliente, retenção, finalidade na página).

- Página pública por slug, fluxo serviço → profissional → dia → horário.
- Reserva temporária de 5 min no Redis; confirmação por código no e-mail.
- Link pessoal para cancelar ou remarcar dentro da política.
- Limite por IP e por estabelecimento no Redis; LGPD (finalidade, exportação, exclusão).

**Testes-chave:** reserva expira e libera o horário; robô não consegue segurar a agenda inteira; link de outro
agendamento não funciona; nenhum dado de outro cliente aparece. **Desempenho:** horários livres com cache < 150 ms p95.

## Fase 3 — Eventos e notificações

Em PRs: **3a** RabbitMQ, outbox, publicador com confirmação e consumidor idempotente com novas tentativas e fila de
falhas (os avisos ao cliente deixam de ser "melhor esforço"); **3b1** worker como processo separado (papéis `migrate`,
`api` e `worker`, a mesma imagem; só o worker fala com o RabbitMQ, com o mínimo de permissão); **3b2** métricas e alerta (outbox
parado, fila de falhas, não roteados), reenvio da fila de falhas e limpeza de `outbox_events`/`processed_events` (com
trava distribuída) — roteiro em [operacao.md](operacao.md); **3c1** papel próprio do worker no banco (EXECUTE só nas funções dele, nenhuma tabela de estabelecimento); **3c2**
lembretes 24 h e 2 h antes (fila própria; só e-mail verificado); **3d1** descadastro dos lembretes (link em cada
lembrete, `List-Unsubscribe`; pendente o descadastro de um clique, `List-Unsubscribe-Post`, quando o volume pedir);
**3d2** WhatsApp (canal opcional, com o contrato do evento decidido em ADR; o descadastro já é por canal).

- Outbox na transação do agendamento; publicador com `SKIP LOCKED` e *publisher confirms*.
- Worker de notificações separado: e-mail, idempotência, novas tentativas, fila de falhas, alerta.
- Lembretes 24 h e 2 h antes, reivindicados por linha (`SKIP LOCKED`); WhatsApp (API oficial) como canal opcional.

**Testes-chave:** RabbitMQ fora durante o agendamento → o aviso sai quando ele volta; evento entregue duas vezes →
um e-mail só; várias instâncias → cada lembrete uma vez. **Desempenho:** evento → envio < 30 s.

## Fase 3.5 — Conta e acesso

Saiu de uma auditoria depois da 3d1: o essencial da conta da equipe que faltava antes de haver uso real. Exceção à
regra "nenhuma fase começa antes de a anterior estar mergeada": a fase 3 fica aberta só pela 3d2 (WhatsApp), que
espera as credenciais da API oficial. Em PRs pequenos, nesta ordem:

- **3.5a** Recuperação de senha por e-mail (que também desbloqueia a conta): tokens de conta (só o hash, finalidade,
  30 min, uso único); pedir responde sempre igual (sem revelar se o e-mail tem conta), com limite por origem e por
  e-mail de destino; redefinir aplica a política de senha, encerra todas as sessões, zera o bloqueio e avisa por
  e-mail; link com o token no fragmento da URL.
- **3.5b** Confirmação de e-mail no cadastro e fim da enumeração de contas (resposta única no cadastro, aviso ao dono
  real; conta não confirmada não publica página nem dispara e-mail a clientes; login de conta bloqueada com o mesmo
  custo e resposta).
- **3.5c** Abuso do e-mail do Agendaí: limite por e-mail de destino nos envios da página pública; nada de URL ou
  domínio nos nomes que vão em e-mail; SPF/DKIM/DMARC documentados.
- **3.5d** Avisos e limites da conta: e-mails de senha trocada, login de aparelho novo e conta bloqueada; limite e
  contagem de falhas na troca de senha.
- **3.5e** Em dois PRs: **3.5e1** trocar e-mail (confirmação no novo, aviso no antigo) e nome; **3.5e2** editar o
  estabelecimento (nome, link, fuso, contato).
- **3.5f** RLS por papel (`app_role()`, políticas de `memberships`/`tenants` só para o dono) e log de auditoria das
  ações sensíveis (sem dado pessoal, com retenção).
- **3.5g** Ciclo de vida, em PRs: **3.5g1** sair da equipe, segundo dono e transferir a propriedade (ADR-017);
  **3.5g2a** exportar os dados da conta e do estabelecimento; **3.5g2b** encerrar o estabelecimento (carência de 30
  dias, página fora do ar, apagado por job); **3.5g2c** excluir a conta (com a senha; única dona só depois de passar a propriedade ou pedir o
  encerramento);
  **3.5g3** cadastro só de profissional (convite sem criar estabelecimento).
- **3.5h** Em dois PRs: **3.5h1** sessões por aparelho com revogação seletiva (sair encerra só este aparelho;
  emenda ao ADR-005), limpeza de refresh tokens, sessões, tokens de conta, contas nunca confirmadas e bloqueios de
  login antigos (`AccountsCleanup`) e dos convites (`InvitesCleanup`), e teste de que o log não leva dado pessoal;
  **3.5h2** TOTP opcional com códigos de recuperação. Pendente (decisão de produto): por quanto tempo guardar os
  bloqueios de agenda já terminados (o motivo é texto livre).
- **3.5i** Termos de uso e política de privacidade, aceite versionado no cadastro, papel de operador do Agendaí, canal
  do titular.

Ordem (pedido do usuário): 3.5g2 → **backups** cifrados com roteiro de restauração testado no CI (antes da nuvem, se
houver uso real) → 3.5g3 → 3.5h → 3.5i. **Backups:** cópia cifrada a cada 6 h no compose de produção, com restauração
testada no CI (ADR-019) — falta automatizar a cópia para fora da máquina e o PITR (WAL), que ficam para a fase 5.

**Testes-chave:** pedir o link responde igual com e sem conta; link vencido, usado ou de outra finalidade não vale;
redefinir derruba todas as sessões; nenhum token em claro no banco.

## Fase 4 — Lista de espera e indicadores

- Fila por dia/profissional/serviço; cancelamento oferece a vaga ao primeiro por tempo limitado, depois ao próximo.
- Política de cancelamento e registro de faltas.
- Painel: ocupação, cancelamentos, faltas, serviços mais procurados.

**Testes-chave:** dois aceites simultâneos da mesma vaga → só um vale; oferta expirada passa ao próximo.

## Fase 5 — Nuvem

- Terraform na AWS (opção econômica: VM pequena com Docker Compose; opção completa: ECS + RDS — decidir com o custo).
- Deploy contínuo da `main`, domínio com HTTPS, backups cifrados e teste de restauração.
- Demo pública com dados fictícios recriados todo dia; teste de carga com os números no README.

**Testes-chave:** `terraform plan` validado no CI; restauração de backup testada; smoke contra o ambiente publicado.
