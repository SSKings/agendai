# Agendaí

Agendamento online para pequenos negócios — barbearias, salões, clínicas, estúdios. O estabelecimento publica um link,
o cliente escolhe o serviço, o profissional e o horário em segundos, sem criar conta, e recebe lembretes antes do
atendimento. Cancelou? A vaga vai sozinha para quem está na lista de espera.

> **Situação:** fases 0 a 2 completas e fase 3 em andamento. Já funciona: login da equipe, estabelecimento com
> isolamento em três camadas (incluindo Row-Level Security), catálogo, equipe por convite, expediente e bloqueios,
> agendamento sem conflito, página pública com confirmação por código no e-mail, link pessoal do cliente para
> consultar, cancelar ou remarcar, cache dos horários livres e LGPD (exportar/apagar dados). Da fase 3, já estão na
> `main` o outbox transacional com RabbitMQ, o worker em processo separado (papéis `migrate`, `api` e `worker`) e a
> operação dos eventos (alertas, reenvio da fila de falhas e limpeza — [docs/operacao.md](docs/operacao.md)), o
> papel próprio do worker no banco e os lembretes por e-mail 24 h e 2 h antes, com descadastro; próximo passo:
> WhatsApp (depois das credenciais). Em andamento, a fase 3.5 (conta e acesso): recuperação de senha e confirmação de e-mail no cadastro. Ver
> [docs/roadmap.md](docs/roadmap.md).

## Princípios (não negociáveis)

1. **Todo código entra com testes.** Desenvolvimento orientado a testes (TDD); a meta é **100% de cobertura** de
   linhas e de ramos, exigida pelo CI. Exceções só com justificativa registrada. Ver [docs/testes.md](docs/testes.md).
2. **Segurança desde o primeiro commit.** Cada controle de segurança tem um teste que falha sem ele. Ver
   [docs/seguranca.md](docs/seguranca.md).
3. **Escalabilidade.** API sem estado, pronta para várias instâncias; nada que funcione só com uma.
4. **Desempenho medido, não suposto.** Metas de latência (SLOs) e testes de carga com números no CI.

## Documentação

| Documento | Conteúdo |
|---|---|
| [docs/produto.md](docs/produto.md) | Problema, pessoas, funcionalidades e critérios de aceite do MVP |
| [docs/arquitetura.md](docs/arquitetura.md) | Componentes, modelo de dados, concorrência, eventos, escalabilidade e desempenho |
| [docs/seguranca.md](docs/seguranca.md) | Modelo de ameaças, controles e o teste de cada um |
| [docs/testes.md](docs/testes.md) | Política de testes: TDD, 100% de cobertura, mutação, concorrência, carga |
| [docs/roadmap.md](docs/roadmap.md) | Fases do projeto, entregas e critérios de pronto |
| [docs/adr.md](docs/adr.md) | Decisões de arquitetura e o porquê de cada uma |
| [CLAUDE.md](CLAUDE.md) | Regras de trabalho para o desenvolvimento assistido (Claude Code) |

## Rodando localmente

Pré-requisitos: Java 17, Node 22+ e Docker.

```bash
cd backend && ./mvnw spring-boot:run     # sobe PostgreSQL (com os três usuários), Redis, RabbitMQ e Mailpit do compose.yaml; API em :8080
cd frontend && npm ci && npm run dev     # http://localhost:5173 (chama a API pelo proxy /api)
```

E-mails de desenvolvimento (confirmação do cadastro — a conta só entra depois dela —, redefinição de senha, código de
confirmação do agendamento pela página pública): caixa do Mailpit em
http://localhost:8025 (sobe junto com o compose.yaml).

Documentação interativa da API (só em dev): http://localhost:8080/swagger-ui.html

Pilha de produção (nginx com TLS, backend em três papéis — migrate, API e worker —, PostgreSQL, Redis, RabbitMQ), como o CI sobe: veja o cabeçalho de
[deploy/docker-compose.prod.yml](deploy/docker-compose.prod.yml) e o teste ponta a ponta
[deploy/e2e-smoke.py](deploy/e2e-smoke.py). Alertas, métricas, reenvio da fila de falhas e
cópias de segurança cifradas (com o roteiro de restauração): [docs/operacao.md](docs/operacao.md).

**Atualizando um banco que já existe** (produção ou o volume de dev): o PostgreSQL só roda `deploy/db-init` com o
volume vazio, e algumas migrações dependem do que esses scripts criam (papéis, extensões como `btree_gist`). Antes de
subir a versão nova (o serviço `migrate` aplica as migrações), rode-os de novo — são idempotentes, e é o que o CI faz
no teste de upgrade. Vindo de antes da 3c1, ponha antes no `.env.prod` o usuário próprio do worker
(`DATABASE_WORKER_USERNAME`, `DATABASE_WORKER_PASSWORD`) — o compose recusa subir sem ele. Vindo de antes das cópias
de segurança, ponha `DATABASE_BACKUP_USERNAME`, `DATABASE_BACKUP_PASSWORD` e `BACKUP_AGE_RECIPIENT` (ver
[docs/operacao.md](docs/operacao.md), "Cópias de segurança") — idem. Entre o db-init e o worker
novo subir, o worker antigo pode falhar ao publicar ou enviar (o banco já não o deixa): é passageiro, nada se perde (os
e-mails voltam pela fila de espera e o outbox espera). Trocou o nome do worker? Apague o login antigo
(`DROP ROLE <antigo>`). Depois, `deploy/check-roles.sql` confere os papéis (o CI roda):

```bash
docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env.prod up -d --wait db
docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env.prod exec -T db \
  sh -c 'for f in /docker-entrypoint-initdb.d/*.sh; do bash "$f" || exit 1; done'
# dev: docker compose -f backend/compose.yaml exec -T postgres sh -c '…mesmo laço…'
```

## Stack

**Backend:** Java 17 · Spring Boot 4 · Spring Security · Spring Data JPA · Flyway · PostgreSQL (com RLS) · Redis ·
RabbitMQ · Testcontainers · ArchUnit · JaCoCo · PIT
**Frontend:** React · TypeScript · Vite · Tailwind CSS · Vitest · Testing Library (tipos gerados do contrato OpenAPI)
**Infra:** Docker · nginx · GitHub Actions · Trivy · CodeQL · Terraform (AWS) · OpenTelemetry · k6

## Como contribuir

- Trabalho em branch própria (de preferência num `git worktree`), sempre por PR — a `main` é protegida.
- Um PR só entra com todos os checks verdes: testes e cobertura, mutação, contrato da API, migrações, pilha de
  produção (com upgrade sobre a versão anterior), scan de imagens e CodeQL.
- Toda mudança de comportamento atualiza a documentação correspondente no mesmo PR.
