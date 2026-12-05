# Decisões de arquitetura (ADRs)

## ADR-001 — Monolito modular + worker de notificações

**Contexto:** projeto de uma pessoa, com foco em qualidade. Microsserviços trariam rede, versionamento e operação
sem benefício real neste tamanho.
**Decisão:** a API é um monolito com módulos de fronteiras verificadas por teste (ArchUnit). O envio de notificações
fica num **worker separado**, ligado por RabbitMQ — a parte que de fato se beneficia de isolamento (falha de e-mail não
derruba a API) e de escala independente.
**Consequência:** deploy simples; se um módulo precisar virar serviço, as fronteiras já existem.

## ADR-002 — Conflito de horário resolvido pelo banco (restrição de exclusão)

**Contexto:** "nunca dois clientes no mesmo horário" é a regra mais importante do produto e tem de valer com várias
instâncias e requisições simultâneas. Checar no código ("existe agendamento?" e depois inserir) tem janela de corrida.
**Decisão:** `EXCLUDE USING gist (professional_id WITH =, period WITH &&)` nos agendamentos ativos. O Redis só segura
o horário durante o preenchimento (experiência), nunca é a garantia.
**Consequência:** a regra vale mesmo com bug no código; exige a extensão `btree_gist` e testes de concorrência reais.

## ADR-003 — Eventos pelo padrão outbox

**Contexto:** publicar no RabbitMQ dentro da transação do agendamento ou depois dela perde eventos quando um dos dois
falha.
**Decisão:** o evento é gravado em `outbox_events` na mesma transação; um publicador o envia com confirmação; o worker
é idempotente (`processed_events`) e usa novas tentativas com espera crescente e fila de falhas.
**Consequência:** entrega "pelo menos uma vez" com efeito "exatamente uma vez" no worker; atraso de alguns segundos.

**Emenda (fase 2b, temporária até a fase 3):** o código de confirmação do agendamento pela página sai por e-mail
síncrono, na requisição, porque o outbox e o worker ainda não existem. Para não violar o espírito desta decisão: o
pendente é gravado numa transação própria e o e-mail sai fora dela (provedor lento não segura conexão nem trava); se
o envio falha, o pendente expira na hora e a resposta é 503 — nada fica valendo sem o código. Na fase 3 o envio passa
para o outbox.
**Emenda (fase 2c, temporária até a fase 3):** os avisos ao cliente (confirmado, com o link pessoal; cancelado;
remarcado) saem depois do commit, fora da transação, e são "melhor esforço": se o provedor falhar, o resultado já
gravado vale e o aviso se perde (fica no log). O link pessoal também aparece na tela da confirmação. A garantia "pelo
menos uma vez" deste ADR chega com o outbox da fase 3.
**Emenda (fase 3a):** os avisos ao cliente (confirmado, cancelado, remarcado) vão para o `outbox_events` na mesma
transação; o publicador (`OutboxPublisher`, a cada 1 s, `SKIP LOCKED` pela função `outbox_claim`) publica com
confirmação do broker e só então marca como publicado — e apaga o conteúdo (e-mail, texto com o link pessoal) do
banco. O worker (`EmailWorker`) é idempotente pelo id do evento (`processed_events`, na transação do envio). Falha de
envio (provedor fora) não dorme no thread nem se perde: a mensagem vai para uma fila de espera, que a devolve depois de
1 min, até 180 tentativas (3 h de provedor fora sem perder aviso); esgotadas, ou mensagem sem conserto (malformada),
vai para a fila de falhas (7 dias). O que o broker não consegue rotear (tipo sem fila) fica numa fila própria pelo
exchange alternativo, não some depois da confirmação. Os tipos de evento são versionados (`notification.email.v1`).
Ainda pode haver e-mail repetido num caso raro: o provedor aceitou e a transação do worker caiu antes do commit
("pelo menos uma vez"). O **código de confirmação continua síncrono**, por decisão: é parte da interação (o
cliente espera por ele na tela, e a falha vira 503 com o pendente expirado — emenda da 2b), e gravá-lo em claro no
outbox poria um segredo de 10 minutos no banco e no broker.
**Emenda (fase 3b1):** o backend roda em três papéis com a mesma imagem (perfis `migrate`, `api` e `worker`; em dev e
nos testes, sem perfil de papel, um processo faz tudo). O `migrate` aplica as migrações com o dono das tabelas e sai;
a API e o worker sobem depois dele e não dependem um do outro. A API só atende o HTTP: não tem conexão nem credencial
do RabbitMQ (o outbox é uma tabela), não roda jobs, não migra. O worker publica o outbox, consome as filas, declara a
topologia e roda os jobs de manutenção; não tem porta da API (o health fica no localhost do container) e não recebe
JWT, Redis nem a senha do dono das tabelas. O broker tem um único usuário, o do worker, com permissão só no que é
`agendai.*` (e no exchange padrão, para a espera e a fila de falhas), criado pelo `rabbitmqctl` via cookie do Erlang
(`deploy/rabbitmq/init-users.sh`) — sem administrador. Alternativas descartadas: (1) publicador na API, com um usuário
só de publicação — deixaria credencial do broker no processo exposto à internet, criaria uma corrida na primeira
subida (a API publicando antes de o worker declarar a topologia) e não ganharia nada: com o worker parado, o e-mail
não sai de qualquer jeito; (2) a API migrando o banco — daria a ela a senha do dono das tabelas e faria o worker
esperar a API saudável (que depende do SMTP e do Redis); (3) definições com hash da senha carregadas na partida do
broker — gerar o hash no deploy é mais frágil que deixar o próprio RabbitMQ gerá-lo.
**Emenda (fase 3c1):** cada processo tem seu usuário no banco, e as permissões das migrações vão para dois grupos de
nome fixo (`agendai_role_api`, `agendai_role_worker`) — as migrações não sabem os nomes de login, que vêm do ambiente.
Toda função executa só para quem a usa (nada de EXECUTE público; as do RLS ficam com a API — ADR-006 —, que precisa
delas para as políticas e para o PostgreSQL embutir as funções nos planos); o worker não tem nenhuma tabela de
estabelecimento, só as funções `SECURITY DEFINER` dele e INSERT na tabela de idempotência. O que o worker precisar
ler ou gravar daqui para frente (os lembretes da 3c2) vem por função `SECURITY DEFINER` dele, não por GRANT em tabela. Alternativa descartada: placeholders do Flyway com o
nome de cada login — amarraria as migrações já aplicadas a nomes que o operador pode trocar.
**Emenda (fase 3c2):** lembretes 24 h e 2 h antes, por um job do worker no módulo de agendamentos (`booking.Reminders`,
como a expiração e a retenção; o `notification` só oferece o outbox). Trabalho por linha: `reminders_claim` reivindica
com `SKIP LOCKED`, com o relógio do banco (quem chama não escolhe a hora), e marca em `reminders_sent` (chave
agendamento + tipo + horário); o aviso vai para o outbox por `outbox_enqueue` na mesma transação — o texto (e o fuso)
fica no Java, não em SQL. Tipo próprio, `notification.reminder.v1`, numa fila própria com um consumidor: um pico de
lembretes (muitos atendimentos na mesma hora cheia) não atrasa os avisos de confirmação e cancelamento. Só e-mail
verificado recebe (o de quem confirmou um código pela página): o Agendaí não manda e-mail para endereço que ninguém
confirmou. Alternativa descartada: uma tabela de lembretes agendados pela API em cada confirmação, remarcação e
cancelamento — três caminhos para manter em dia, quando o horário e o status do agendamento já dizem tudo. Na 3d
(WhatsApp, templates com parâmetros), decidir o contrato do evento: um por canal na mesma reivindicação, ou um evento
de domínio com os dados e o canal escolhido no consumidor.
**Emenda (fase 3d1):** descadastro dos lembretes por estabelecimento e por canal, pelo link de cada lembrete (token
aleatório gerado no banco, só o hash guardado, 90 dias) e pelo cabeçalho `List-Unsubscribe`. A rota pública passa
pelo guard da página (ADR-011) e só então chama a função, com o estabelecimento já resolvido; as tabelas
(`reminder_links`, `reminder_opt_outs`) ficam só com o dono, sem RLS, como `reminders_sent` — o acesso é só pelas
funções, cada uma de um papel. Alternativa descartada: token
assinado (HMAC) com um segredo dividido entre a API e o worker — sem tabela, mas mais um segredo para distribuir e
girar, e nenhum jeito de invalidar um link sem trocar o segredo de todos.
**Emenda (fase 3b2):** a operação dos eventos fica no worker: métricas (Micrometer, só no localhost do container) e
alertas no log em JSON, só na mudança de estado, com o campo `agendai.alert` para um coletor de log disparar — sem
Prometheus nem painel por enquanto (entram com a nuvem, fase 5). O reenvio da fila de falhas é um comando avulso
(perfil `redrive`), não um endpoint: exige acesso ao host e não abre porta. Ele publica direto na fila dos e-mails,
fora do outbox — exceção consciente: é a reentrega de uma mensagem que já existia (o worker é idempotente), não um
evento novo; e não estica a vida da mensagem (descarta o que passou de 7 dias da publicação ou de 3 reenvios). Para
tarefas de um executor só, uma trava do PostgreSQL (`ClusterLock`, advisory lock preso à transação) em vez de uma
biblioteca (ShedLock) ou do Redis: o banco já é a fonte de verdade, a trava some sozinha se a instância cair, e o
worker nem tem acesso ao Redis. Na limpeza ela poupa trabalho (as funções já usam `SKIP LOCKED` e duas réplicas só
dividiriam as linhas); o trabalho por linha, como os lembretes, continua com `SKIP LOCKED`.

## ADR-004 — TDD e 100% de cobertura exigidos pelo CI

**Contexto:** o objetivo do projeto é mostrar engenharia confiável; os projetos anteriores mostraram que cobertura
abaixo de 100% esconde exatamente os ramos de segurança (limpeza de memória, regras do validador).
**Decisão:** testes antes do código; o CI exige 100% de linhas e ramos, com exceções listadas e justificadas; PIT
≥ 95% no domínio e na segurança.
**Consequência:** desenvolvimento mais lento no começo; cada funcionalidade nasce com a prova de que funciona.

## ADR-005 — Sessão: access token em memória e refresh token em cookie HttpOnly com rotação

**Contexto:** no Bolso, o JWT no `localStorage` ficou como risco aceito (um XSS leria o token).
**Decisão:** access token de 15 min só na memória do front; refresh token em cookie `HttpOnly; Secure;
SameSite=Strict`, de uso único com rotação; reuso de um refresh já trocado revoga a família inteira (sinal de roubo).
**Consequência:** um XSS não consegue levar uma sessão de longa duração; o front renova o token em segundo plano.

**Emenda (3.5d) — cookie do aparelho:** além do refresh, o login (e a confirmação do cadastro) grava um segundo cookie,
`agendai_device` (256 bits aleatórios, HttpOnly, Secure, SameSite=Strict, Path=/api/auth, 400 dias), que não é
credencial: só identifica o navegador para avisar o dono de um login de aparelho novo. No banco, só o SHA-256 por conta
(`known_devices`, até 20). Não é apagado no logout (o aparelho continua conhecido).

**Emenda (3.5h1) — sessões por aparelho:** cada login (ou confirmação de cadastro, ou troca de senha) abre uma sessão
(`user_sessions`, V25): a família de refresh do ADR-005 ganha linha própria, com o rótulo do aparelho (navegador e
sistema por uma lista fechada, nunca o User-Agent cru; sem IP), quando entrou e o último uso (a renovação). O access
token leva o id da sessão (`sid`) e o filtro confere a cada requisição que ela segue ativa — uma consulta por chave
primária a mais, junto com a da conta: encerrar uma sessão derruba o access token dela na hora, não em 15 min.
**Sair passa a encerrar só a sessão deste aparelho** (antes revogava todas); "sair dos outros aparelhos" e encerrar um
aparelho específico ficam na tela da conta. Trocar ou redefinir a senha continua derrubando todas (versão do token).
A sessão não se liga ao cookie do aparelho: aquele cookie só serve ao aviso de aparelho novo, e uma sessão é um login,
não um navegador (dois logins no mesmo navegador são duas sessões até um deles sair). A versão do token (`tokenVersion`)
fica como segunda trava na troca e na redefinição de senha: derruba todos os access tokens mesmo se uma sessão escapar
da revogação em lote. O filtro confere conta, versão e sessão numa consulta só (junção por chaves primárias). A V25
cria uma sessão para cada família de refresh existente (ativa se ainda tem token utilizável), sem teste de migração
dedicado (o upgrade do CI de produção passa por ela com dados). **Atualização:** esta versão exige parar a API antiga
antes da migração (uma API antiga grava refresh sem sessão e o login dela falharia) e todos os access tokens emitidos
antes caem uma vez (sem `sid`; o front renova sozinho pelo refresh).

## ADR-006 — Isolamento entre estabelecimentos em três camadas, com Row-Level Security

**Contexto:** vazamento entre estabelecimentos é o pior incidente possível para o produto.
**Decisão:** (1) guard de acesso na API; (2) consultas e FKs compostas com `tenant_id`; (3) **RLS no PostgreSQL**, com o
`tenant_id` da requisição definido na transação (`set_config('app.tenant_id', ..., true)`, equivalente a `SET LOCAL`;
o usuário vai em `app.user_id`, definido pelo `RlsTransactionManager` no início de cada transação), e o usuário da API
sem permissão de ignorar o RLS. `users` e `refresh_tokens` são globais (sem `tenant_id`): ficam fora do RLS.
**Consequência:** um bug numa consulta não vaza dados; testes precisam cobrir as três camadas, inclusive cada uma
sozinha.

## ADR-007 — Redis para dados temporários e compartilhados

**Contexto:** limite por IP e reservas temporárias em memória local quebram com mais de uma instância.
**Decisão:** reservas (com expiração), limites por IP/estabelecimento e o cache de horários livres ficam no Redis.
Se o Redis cair, a API continua agendando (a garantia é o banco), sem cache e com limite degradado registrado em alerta.
Exceção (fase 2b): a página pública não reserva sem o Redis (503 "tente de novo") — a reserva de 5 min é parte do
fluxo do cliente; o painel continua agendando normalmente.
**Consequência:** mais um serviço na pilha; comportamento com o Redis fora é testado.

## ADR-008 — Tempo na agenda: expediente em hora local, bloqueios em UTC, horários livres com deslocamento

**Contexto:** o dono pensa em "segunda, das 09:00 às 18:00" no fuso do estabelecimento; o banco guarda instantes; o
front pode estar em outro fuso; zonas com horário de verão têm dias de 23 e 25 horas e horas repetidas.
**Decisão:**
- Expediente é **hora de parede**: dia da semana ISO + minutos desde 00:00 no fuso do estabelecimento (`24:00` = fim
  do dia), convertido para instantes no dia consultado. Na troca de horário de verão o expediente continua começando às
  09:00 locais.
- Bloqueios são **instantes** (`timestamptz`), mas a API recebe e devolve a data-hora **local, sem deslocamento**
  (`2026-12-25T00:00`, formato `local-date-time` no contrato): quem cadastra pensa no relógio da loja, não no do
  navegador. Valor com deslocamento ou `Z` é recusado (400), nunca reinterpretado.
- Horários livres saem como `OffsetDateTime` (`2026-11-30T09:15:00-03:00`): sem ambiguidade na hora repetida.
- Horários começam de 15 em 15 min a partir do início de cada faixa (grade da página pública); expediente, bloqueios e
  durações andam de 5 em 5. O agendamento manual do painel (1c) poderá usar qualquer início de 5 em 5 que caiba.
- A duração máxima de um bloqueio (92 dias) é em tempo real: atravessando o fim do horário de verão, 92 dias de
  calendário têm 1 hora a mais e são recusados.
- 180 dias é o teto técnico da consulta; a política do estabelecimento ("quantos dias à frente a agenda abre") ficará
  sempre abaixo dele.
- `working_hours` não tem restrição de exclusão: a semana é trocada inteira, validada na aplicação sob a trava de
  escrita do estabelecimento (`DbSession.lockTenant`), e o banco garante o resto com CHECKs. A restrição de exclusão
  dos agendamentos (ADR-002) precisa da extensão `btree_gist`, que o dono das tabelas não pode criar (só tem
  `CONNECT, TEMPORARY`): na 1c ela entra pelo superusuário, em `deploy/db-init` **e** em `test-roles.sql` (CI e
  produção iguais), com o passo documentado para banco já existente.
- Dependência entre módulos: `booking` (1c) usa `schedule` (expediente e bloqueios) — nunca o contrário. Para os
  horários livres considerarem agendamentos, `schedule` define uma porta ("períodos ocupados") que `booking`
  implementa.
**Consequência:** a conversão local ↔ UTC fica num lugar só (`ScheduleService`), coberta por testes de virada do dia
UTC × local e de horário de verão; a 1c herda o formato sem decidir de novo.

## ADR-009 — Ciclo de vida do agendamento e identidade do cliente

**Contexto:** a restrição de exclusão (ADR-002) depende de quais status "ocupam" o horário, e mudar o predicado
depois exige recriar o índice GiST com trava na tabela. A fase 2 traz a reserva pela página pública (PENDING) e a
confirmação por código; o cliente precisa de uma identidade estável por estabelecimento.
**Decisão:**
- Status: `CONFIRMED` → `COMPLETED` (atendido) | `NO_SHOW` (falta) | `CANCELLED`, todos finais. Atendido e falta só
  depois do início; cancelar a qualquer momento. A transição é um `UPDATE ... WHERE status = 'CONFIRMED'`: com dois
  pedidos simultâneos, um vale e o outro recebe 409.
- Ocupam o horário: `PENDING`, `CONFIRMED`, `COMPLETED`, `NO_SHOW` (atendido e falta mantêm o histórico do horário).
  O predicado da restrição já inclui o `PENDING` da fase 2; um status final novo que libere o horário (ex.: `EXPIRED`
  para reserva não confirmada) entra só no CHECK, sem recriar a restrição. No código, `BookingStatus.OCCUPYING` é a
  mesma lista e é usada em "o que ocupa".
- Fase 2b: a reserva de 5 min fica só no Redis; o `PENDING` nasce no banco quando o cliente manda os dados e pede o
  código, e segura o horário por 10 min. Vencido, um job passa para `EXPIRED` (um UPDATE idempotente pela função
  `expire_pending_bookings`, seguro com várias instâncias sem trava); antes disso, horários livres e novos agendamentos
  já ignoram o pendente vencido. Pela página, o nome e o e-mail de quem confirmou ficam no agendamento e são o que a
  agenda mostra (o cadastro por telefone pode ser de outra pessoa).
- Cliente: um por telefone (só dígitos) no estabelecimento. No painel, telefone já cadastrado com outro nome é 409 sem
  revelar o nome guardado. Na página pública (fase 2) esse 409 seria enumeração de clientes: lá a identidade vem da
  verificação por código, e o fluxo nunca responde diferente para telefone conhecido ou não.
- Horário local que não existe ou se repete no dia (horário de verão) é recusado ao agendar (400), nunca ajustado em
  silêncio.
- A duração máxima de um agendamento (serviço + preparo, 600 min) vem dos limites do catálogo e é CHECK no banco: as
  consultas "o que ocupa" contam com ela.
**Consequência:** a fase 2 acrescenta status sem mexer na restrição; a regra de agendar (oferta, grade, horizonte,
expediente, cliente) hoje mora em `BookingService.create`, atrás do guard de membro — na fase 2 ela vira um caso de
uso sem guard próprio (`Propagation.MANDATORY`), chamado pelo painel e pela página pública, cada um com o seu guard.

## ADR-010 — Entrada na equipe por convite: função SECURITY DEFINER e autorização por profissional

**Contexto:** quem aceita um convite ainda não participa do estabelecimento: o RLS esconde o convite e a política de
`memberships` (V1) só aceita o dono de um estabelecimento novo. Depois de entrar, o profissional precisa de uma regra
única de "em que agenda posso mexer", usada por vários módulos.
**Decisão:**
- Aceitar é a função `redeem_invite` (V5), `SECURITY DEFINER`, a **única** que grava com o RLS desligado (as da V1 só
  respondem sim/não) — exceção registrada ao ADR-006. Ela só cria participação `PROFESSIONAL` para o usuário da
  transação (`app_user()`), confere código/uso/revogação/validade/profissional ativo sem vínculo, trava o convite e o
  profissional, trata a corrida da mesma conta com `ON CONFLICT`, e não devolve nenhum dado do convite. `search_path`
  fixo com `pg_temp` por último (também aplicado às funções da V1). O instante vem da aplicação (o mesmo relógio que
  gravou a validade); só a aplicação chama a função (único papel com USAGE no schema).
- O vínculo `professionals.user_id` tem FK composta para a participação, `ON DELETE SET NULL (user_id)`: não existe
  vínculo sem participação, e tirar alguém da equipe (apagar a participação) desfaz o vínculo no banco.
- O convite mora em `catalog` (dono dos profissionais), não em `tenant`: `catalog` já depende de `tenant` (guard), e o
  contrário criaria um ciclo — garantido por ArchUnit.
- Autorização por profissional (`CatalogService.Actor`): o dono age em tudo; o profissional da equipe só no
  profissional **ativo** vinculado à conta dele; membro sem vínculo (ou com o profissional desativado), em nenhum. O que
  pode ser do estabelecimento inteiro (feriado) é só do dono (`actsOn(null)`). Na resposta de criação de agendamento,
  o profissional não recebe o e-mail guardado de um cliente que já existia.
**Consequência:** uma porta de escrita fora do RLS, pequena e testada sozinha (`InviteRowLevelSecurityTest`); a regra
"de quem é a agenda" num lugar só. Para a fase 2, o agendamento público precisa de uma origem "cliente" além do
`Actor` da equipe (ADR-009): a checagem de acesso fica na entrada, não no caso de uso.

## ADR-011 — Página pública: transação anônima dentro do estabelecimento do link

**Contexto:** o cliente agenda sem login (fase 2). A requisição anônima não tem `app.user_id` nem `app.tenant_id`, e
o RLS esconde tudo — inclusive o estabelecimento dono do link.
**Decisão:**
- O link (slug) vira o estabelecimento da transação pelo guard `tenant.PublicAccess`: formato validado, depois a
  função `tenant_by_slug` (`SECURITY DEFINER`, V6) devolve **só o id** — nenhum outro dado; link malformado ou
  inexistente dão o mesmo 404. A partir daí valem as políticas de sempre (`tenant_id = app_tenant()`), sem usuário.
- Rotas públicas só em `/api/public/{link}/…`; na 2a, só `GET`. O que sai é o mínimo para o cliente: nome e fuso,
  serviços ativos (sem preparo), profissionais ativos (só nome) e horários livres. Inativo, sem vínculo ou
  inexistente: o mesmo 404 (nada a deduzir).
- As regras são as do painel, chamadas sem guard próprio (`ScheduleService.slots`, `CatalogService.activeServices` /
  `activeProfessionalsFor`, com `Propagation.MANDATORY`) e só pela página pública — ArchUnit garante quem chama.
- Limite por IP próprio (120/min) e, somando todas as origens, por estabelecimento (1200/min), no Redis; separado do
  limite da autenticação. A página do cliente no front fica fora do contexto de sessão da equipe (não tenta renovar
  sessão, não gasta o limite de login do IP compartilhado do salão).
- Escrita anônima (2b) só por esse mesmo guard: reserva no Redis (5 min, `SET NX`, até 3 por origem), cliente e
  agendamento PENDING (segura o horário por 10 min), confirmado com o código de 6 dígitos enviado ao e-mail — o RLS
  continua valendo sem usuário. Expirar os pendentes vencidos de todos os estabelecimentos é a função
  `expire_pending_bookings` (V7, `SECURITY DEFINER`, um UPDATE idempotente), chamada por um job; os horários livres e a
  criação de agendamento já ignoram o pendente vencido antes disso.
- Link pessoal (2c): o token de acesso do agendamento (256 bits) consulta, cancela e remarca, pelas rotas
  `/bookings/lookup|cancel|reschedule`, dentro da política do estabelecimento (`TenantService.Policy`): a página e o
  link seguem a antecedência, a janela e o prazo; o painel não. Remarcar cancela o antigo e cria o novo na mesma
  transação, passando o token. Avisos por e-mail saem depois do commit e não desfazem nada se falharem.
**Consequência:** a página pública não tem caminho para dados de outro estabelecimento nem de clientes; os horários
seguem as mesmas regras do painel, mais a política na página e no link pessoal.

## ADR-012 — Cache dos horários livres: versão por estabelecimento, renovada a cada escrita gravada

**Contexto:** os horários livres da página pública são a leitura mais frequente e a mais cara (catálogo, expediente,
bloqueios e agendamentos do dia: ~10 idas ao banco). Meta: < 150 ms p95 com cache. Quase tudo que um estabelecimento
grava mexe neles (agendamento, cancelamento, expediente, bloqueio, serviço, vínculo), e esquecer uma invalidação
mostraria horário ocupado como livre.
**Decisão:**
- Chave no Redis com a **versão do estabelecimento**: `slots:{estabelecimento}:{versão}:{profissional}:{serviço}:{dia}`,
  60 s de TTL. A versão (`slots:v:{estabelecimento}`, `INCR`, sem expirar: se voltasse a 1, entradas velhas da
  versão 1 seriam servidas) sobe depois do commit de **toda transação que entrou no estabelecimento e escreveu** —
  quem avisa é `DbSession.enterTenant` (por onde toda escrita passa para o RLS deixar ver as linhas), com o evento
  `TenantDataChanged`. "Escreveu" é o PostgreSQL quem diz (`txid_current_if_assigned()` antes do commit): leitura,
  transação desfeita e tentativa anônima que não grava nada (um `confirm` com token inventado, em laço) não renovam.
  Nenhuma escrita precisa lembrar de invalidar.
- O aviso é um evento em memória, entregue no máximo uma vez e fora do outbox (ADR-003): perdê-lo (Redis fora, queda
  entre o commit e o `INCR`) só atrasa a renovação até o TTL. Erro no aviso nunca vira 500 depois do commit.
- O cache guarda só as regras do painel (o pesado). A política (janela, antecedência) e o "a partir de agora" são
  aplicados por cima em toda leitura; o TTL cobre o que muda sem escrita (pendente que venceu pelo relógio, ou pelo
  job sem estabelecimento na transação).
- Só a página pública usa o cache. A reserva (`POST /holds`) e o painel leem o banco; a restrição de exclusão
  continua sendo a garantia final.
- Redis fora do ar: calcula direto (leitura) e segue (aviso do commit) — o cache nunca derruba a página.
**Consequência:** horário mostrado pode estar até 60 s velho só no que muda sem escrita; tudo o que é gravado aparece
na leitura seguinte. Uma versão por estabelecimento renova também o que não mudou (escrita em um profissional renova
os outros): simples e correto, ao custo de mais recálculos em estabelecimentos muito ativos — medir com o k6.

## ADR-013 — E-mails da conta da equipe fora do outbox, em segundo plano na API

**Contexto:** a recuperação de senha (3.5a) manda por e-mail um link que é uma credencial (quem o tem troca a senha
da conta) e precisa responder igual, inclusive no tempo, com e sem conta para o endereço. O outbox (ADR-003) guarda o
conteúdo do aviso no banco até publicar e o RabbitMQ o guarda em disco até entregar; além disso, ele é por
estabelecimento (RLS), e a conta da equipe é global. Mandar o e-mail síncrono na requisição deixaria o tempo de
resposta revelar quem tem conta (SMTP leva centenas de milissegundos; gravar o token, alguns) e uma falha do provedor
viraria um 503 só para quem tem conta.
**Decisão:** os e-mails da conta saem pela API numa fila curta em memória (`AccountMail`: duas linhas de envio, até
100 na fila por instância; cheia, descarta com aviso). O "esqueci a senha" só conta os limites na requisição; procurar
a conta, gravar o token (transação própria) e enviar acontecem na fila. Os avisos de algo que a requisição fez (senha
redefinida) entram na fila só depois do commit. Falha do provedor é tentada de novo duas vezes (1 s e 2 s depois, na linha de envio; 3.5e1);
persistindo, vai para o log sem o endereço e não desfaz a operação. No banco fica só o hash do token (`account_tokens`). Só o módulo `auth` usa a fila (ArchUnit).
**Consequência:** o tempo do "esqueci a senha" não depende de haver conta e o token não passa por disco nenhum além da
caixa do destinatário. O preço: e-mail na fila se perde se a API cair antes de enviá-lo (a pessoa pede de novo) —
aceitável para um pedido que o próprio usuário repete; não serve para avisos que precisam chegar (esses continuam no
outbox).

## ADR-014 — Cadastro com confirmação de e-mail: conta pendente sem estabelecimento, confirmada com link e senha

**Contexto:** o cadastro respondia 409 para e-mail já cadastrado e o login, 429 para conta bloqueada — dois jeitos de
descobrir quem tem conta. Esconder isso exige que o cadastro responda igual nos dois casos, o que só é possível se a
conta nova não entrar na hora (senão "entrou" × "não entrou" já diz). E uma conta que vale sem confirmar o e-mail deixa
qualquer um usar o endereço de outra pessoa (página pública e e-mails a clientes em nome dela).
**Decisão:** o cadastro cria uma conta **não confirmada** e responde 202, sempre (o trabalho de verdade vai para a
fila da conta, ADR-013). O estabelecimento só nasce na confirmação (o nome espera na própria linha da conta): conta
pendente não tem página pública nem cliente. Confirmar exige o link do e-mail **e** a senha do cadastro — o link
sozinho não ativa uma conta cuja senha está com quem a criou em nome de outro. Cadastro repetido antes de confirmar
substitui os dados (quem perdeu o e-mail se cadastra de novo; um terceiro que sobrescreva não ganha nada: sem o e-mail,
não confirma). Redefinir a senha pelo link também confirma a conta pendente, mas **descarta o negócio pendente** (pode
ter sido digitado por esse terceiro, e viraria uma página pública em nome da dona do e-mail): ela cria o
estabelecimento depois de entrar (`POST /api/tenants`, só para quem ainda não é dono de nenhum). O login responde o mesmo 401, com o mesmo custo, para e-mail inexistente, senha errada, conta bloqueada
e não confirmada — e calcula o BCrypt antes de travar a linha da conta (senão dois logins simultâneos se esperariam só
quando a conta existe). Contas de antes da 3.5b contam como confirmadas.
**Consequência:** cadastro e login deixam de ser oráculos de conta; o dono do e-mail decide se a conta existe. O
preço: um passo a mais no cadastro, a mensagem de login recusado fica genérica (cita confirmação e bloqueio), e o
cadastro depende do Redis (limite por destino) e do e-mail. Contas que nunca confirmam são apagadas pela limpeza da 3.5h1 (7 dias sem link valendo).


## ADR-015 — Link do estabelecimento editável: o antigo continua e não volta ao mercado

**Contexto:** o link público (slug) vai nos e-mails já mandados — página de agendamento, link pessoal do cliente,
descadastro dos lembretes. Trocá-lo quebraria esses e-mails; e liberar o antigo deixaria outro estabelecimento ficar
com o endereço que os clientes deste conhecem (uma página falsa com o nome trocado).
**Decisão (3.5e2):** trocar o link guarda o antigo como apelido (`tenant_slug_aliases`), que continua levando ao mesmo
estabelecimento e conta como ocupado para todos os outros (`slug_taken`, `tenant_by_slug`). Até 3 antigos por
estabelecimento; voltar a um antigo próprio é permitido (ele deixa de ser apelido e o atual vira um). Nada de
redirecionamento HTTP: a página responde no endereço antigo como no novo.
**Consequência:** nenhum link enviado quebra; um endereço usado uma vez fica com o estabelecimento enquanto ele existir
(o encerramento, na 3.5g, decide o que acontece com eles). O teto de 3 evita que alguém acumule endereços.

## ADR-016 — Papel no RLS e log de auditoria só por função

**Contexto:** o RLS garantia "deste estabelecimento", mas "só o dono altera a equipe e o estabelecimento" estava só
na aplicação (`TenantAccess.owner`). E não havia registro de quem fez as ações sensíveis.
**Decisão (3.5f):** `app_role()` (`SECURITY DEFINER`, lê a participação de quem está logado no estabelecimento da
transação) entra nas políticas de escrita de `memberships`, `tenants` e `tenant_slug_aliases`. O log de auditoria é
uma tabela que só o dono das tabelas toca: a API grava por `audit_write` (o ator é o usuário da transação) e o dono
do estabelecimento lê por `audit_recent`; o worker expira por `audit_purge` (180 dias, piso no banco). Só ids e
códigos, nunca dado pessoal.
**Consequência:** um bug que pule o guard do dono não altera o estabelecimento nem a equipe; quem tomar a API não
apaga nem altera o rastro (ler e forjar linhas ainda pode, se passando por um usuário: o RLS por papel protege contra
bug, não contra a API comprometida). As ações da conta (sem estabelecimento) não aparecem para ninguém pela API, só
para quem consulta como dono das tabelas (operacao.md). O preço: cada política de escrita consulta a participação (uma busca por chave primária) e as
ações auditadas gravam uma linha a mais na própria transação.


## ADR-017 — Mais de um dono; todo estabelecimento tem pelo menos um

**Contexto:** o estabelecimento nascia com um dono e ficava preso a ele: não havia como passar o negócio adiante, nem
dividir a administração, nem um profissional sair sozinho da equipe.
**Decisão (3.5g1):** o papel `OWNER` pode estar em mais de uma participação. O dono torna dona a conta de um
profissional da equipe (só quem já entrou pelo convite); transferir é tornar o outro dono e depois sair ou deixar de
ser dono. Um dono não tira nem rebaixa outro dono (cada um sai ou deixa de ser dono por conta própria): quem divide a
administração não perde o negócio para o sócio. Qualquer participante sai sozinho (política `memberships_leave`, V21).
"Pelo menos um dono" é checado na aplicação depois da trava de escrita do estabelecimento (409) e garantido no banco
por um gatilho que pega a mesma trava antes de contar (inclusive na exclusão de conta, em cascata); apagar o próprio
estabelecimento não esbarra nele.
**Consequência:** a "uma conta, um estabelecimento próprio" vale para criar (`POST /api/tenants`), não para receber a
propriedade: uma conta pode ser dona de mais de um. Um dono que perca o acesso à conta é resolvido pelo outro dono ou
pelo suporte — o sistema nunca fica com um estabelecimento sem ninguém que o administre. (Exceção, 3.5g2c: o
estabelecimento em encerramento cujo único dono excluiu a conta — ver a emenda ao ADR-018.)

## Emenda ao ADR-015 (3.5g2b) — links de estabelecimento apagado

Ao apagar um estabelecimento encerrado (depois da carência), o link atual e os antigos vão para `retired_slugs` (só o
link e a data, nada que identifique o estabelecimento) e `slug_taken` os considera ocupados para sempre: os e-mails já
mandados aos clientes nunca levam à página de outro negócio. O custo é um link a menos por estabelecimento apagado.

## ADR-018 — Encerrar o estabelecimento: carência, trava compartilhada e apagar em cascata

**Contexto:** o dono precisa poder encerrar o negócio e ter os dados apagados (LGPD), mas um clique errado (ou uma
sessão roubada) não pode destruir tudo na hora, e um agendamento feito no mesmo instante não pode ficar órfão.
**Decisão (3.5g2b):** o pedido (com a senha de quem pede, conferida antes da trava) só marca `tenants.closing_at` =
agora + 30 dias; até lá qualquer dono desiste, e todos recebem e-mail nos dois casos. Recusa (409) se houver
agendamento confirmado por acontecer ou pendente dentro do prazo do código. Criar agendamento pega a trava do
estabelecimento em modo **compartilhado** (`DbSession.shareTenant`) e confere `closing_at`; pedir o encerramento e a
purga pegam a mesma trava em modo **exclusivo**: agendamentos simultâneos não se bloqueiam entre si, e nenhum entra
depois de o encerramento ter sido pedido. A purga é do worker (`ClosedTenantsPurge`, `ClusterLock`, lotes pequenos),
por uma função `SECURITY DEFINER` que reconfere sob a trava (desistir no último instante ganha), apaga em cascata —
inclusive o log de auditoria do estabelecimento, que é dado dele — e deixa uma linha `tenant.purged` sem
estabelecimento, com o id apagado como alvo e quem pediu o encerramento como ator.
**Consequência:** o dono fica até 30 dias com o estabelecimento "em encerramento" (sem página e sem agendamento novo, mas
exportando os dados) e, por ainda ter um estabelecimento próprio, não cria outro nesse tempo. Criar agendamento ganha
uma trava compartilhada a mais por transação (barata; entra na medição quando o teste de carga k6 existir).

**Emenda (3.5g2c):** a única dona de um estabelecimento em encerramento pode excluir a conta sem esperar a carência
(V24: o gatilho "pelo menos um dono" deixa passar a SAÍDA do único dono de um estabelecimento em encerramento;
rebaixá-lo continua barrado). Ele fica sem dono — os profissionais seguem na equipe, sem poder desistir —, fora do ar,
até a purga: o pedido de quem saiu é cumprido. É a única exceção ao ADR-017.

## ADR-019 — Cópias de segurança: pg_dump cifrado com chave pública, restauração testada no CI

**Contexto:** antes da nuvem (fase 5) o Agendaí pode rodar no compose de produção numa máquina só. Sem cópia, a perda do
disco ou um `DROP` errado apaga todos os estabelecimentos; e uma cópia em claro é um vazamento esperando acontecer
(dados pessoais de clientes, hashes de senha).
**Decisão:** um serviço `backup` no compose de produção faz `pg_dump` (formato próprio, comprimido) a cada 6 h,
cifra com o **age** usando só a **chave pública** (a privada é gerada e guardada fora do servidor e, na
restauração, entra só pela entrada padrão) e grava no volume
`backups`, renomeando o arquivo só no fim; guarda 14 dias e só apaga as antigas depois de uma cópia nova dar certo. O
usuário do banco dele só lê (`pg_read_all_data` + `BYPASSRLS`, sem escrita nem superusuário; `db-init/03-backup-role.sh`)
e fica na rede interna. O healthcheck do serviço falha se a cópia mais nova passar de 2 intervalos. Todo PR, no job de
produção, faz uma cópia com dados, confere que está cifrada e que não abre sem a chave, restaura num banco vazio e
compara com o original (linhas, políticas do RLS, funções, gatilhos, restrições, índices, permissões) e segue o
roteiro de operacao.md até o fim (troca de bancos, db-init, a pilha sobe, E2E). A cópia espera o `migrate` terminar
(não disputa travas com uma migração).
**Alternativas:** arquivamento contínuo do WAL (PITR, perda de minutos em vez de horas) — mais peças (cópia base,
`archive_command`, cifra por segmento, roteiro de reprodução) para um volume de dados ainda pequeno; fica para a nuvem,
onde o banco gerenciado já o oferece. GPG em vez de age — mais configuração (chaveiro) para o mesmo resultado.
**Consequência:** perde-se até 6 h de dados no pior caso (`BACKUP_EVERY_SECONDS` reduz). O servidor invadido não lê
as cópias antigas; mas pode apagá-las: **copiar o volume para fora da máquina** (outro disco, outro provedor) é parte
da operação (operacao.md) e ainda não é automática. Perder a chave privada é perder as cópias: ela fica em dois
lugares.
