# Segurança

Regra de ouro: **cada controle desta página tem um teste que falha sem ele.** Controle sem teste não conta como feito.
A coluna "Teste" aponta o teste que falha sem o controle (ou a fase em que o controle entra).

## O que protegemos

| Ativo | Por quê |
|---|---|
| Dados pessoais dos clientes (nome, e-mail, telefone, histórico) | LGPD; vazamento entre estabelecimentos seria grave |
| Agendas dos estabelecimentos | Concorrentes não podem ver a agenda nem a clientela uns dos outros |
| Contas da equipe | Quem entra como dono altera tudo |
| Rotas públicas de agendamento | Abertas na internet: alvo de spam, robôs e esgotamento da agenda |
| Credenciais de terceiros (e-mail, WhatsApp, AWS) | Dão acesso a envio em nome da loja e à infraestrutura |

## Ameaças e controles

| Ameaça | Controle | Teste |
|---|---|---|
| Ver ou alterar dados de outro estabelecimento | Guard de acesso a cada requisição + consultas filtradas por `tenant_id` + FKs compostas + **Row-Level Security** no PostgreSQL | Teste de isolamento varrendo **todas** as rotas com ids de outro estabelecimento; teste que desliga o guard e confirma que o RLS ainda barra. Hoje: `TenantIsolationTest`, `RowLevelSecurityTest` (sem guard, como `agendai_app`), `TenantAccessTest`; catálogo: `CatalogIntegrationTest.isolation` / `onlyOwnerWrites` (só o dono altera) e `CatalogRowLevelSecurityTest` (RLS sozinho e FK composta impedindo ligar dados de estabelecimentos diferentes); agenda: `ScheduleIntegrationTest` (`*Access`: 404 para profissional, serviço ou bloqueio alheio; só o dono altera) e `ScheduleRowLevelSecurityTest` (RLS, FK composta e CHECKs do banco) |
| Agendamento falso em nome de outra pessoa / spam | Pela página pública o agendamento nasce PENDING e só vale com o código de 6 dígitos enviado ao e-mail digitado (no banco, SHA-256 de "id:código"; 10 min; até 5 tentativas contadas por UPDATE atômico — a 5ª errada expira e libera o horário); comparação em tempo constante; o token de acesso (256 bits) só o cliente tem; telefone de cliente existente não revela nada nem muda o cadastro | `PublicReservationIntegrationTest` (`fullFlow`, `codeAttempts`, `existingCustomer`, `validation`) |
| Página pública vazando dados (equipe, clientes, outros estabelecimentos) | Rotas sem login só em `/api/public/{link}/…` (GET de leitura; POST de reserva, pedido de código e confirmação); o link vira o estabelecimento da transação por uma função que devolve só o id (`tenant_by_slug`), e daí o RLS de sempre; respostas só com nome/fuso, serviços ativos (sem preparo), profissionais ativos (nome) e horários livres; link malformado ou inexistente: o mesmo 404 | `PublicBookingIntegrationTest` (`browse`, `sameRulesAsPanel`, `isolation`, `readOnly`), `PublicRowLevelSecurityTest` |
| Robô varrendo a página pública; página pública derrubando o login da equipe | Limite por IP próprio (120/min) e por estabelecimento somando origens (1200/min), no Redis, separado do da autenticação; a página do cliente não chama a renovação de sessão (ADR-011) | `PublicBookingIntegrationTest.rateLimit`, `RateLimitFilterTest.publicPerIpAndPerBusiness`, front `publicPage.test.tsx` |
| Robô esgotando a agenda com reservas temporárias | Reserva no Redis por 5 min só de horário livre, `SET NX` por horário, no máximo 3 abertas por origem (IPv6 por /64), uso único; limite por IP e por estabelecimento; o pendente vence em 10 min e libera sozinho (o vencido não ocupa nem antes do job); Redis fora: a página não reserva (503), o painel segue | `PublicReservationIntegrationTest.holdRules` / `pendingExpires`, `RedisDownIntegrationTest.holdsNeedRedis` |
| Força bruta no login da equipe | Bloqueio progressivo por conta, limite por IP (IPv6 por /64), mesma resposta para e-mail inexistente. Limitação conhecida: quem sabe o e-mail do dono pode bloqueá-lo de novo logo depois de ele desbloquear, e gastar os 3 e-mails de redefinição da hora daquele endereço (adia o desbloqueio em até 1 h); o dono segue logado nos aparelhos com sessão (o refresh não passa pelo bloqueio) e recebe o aviso de conta bloqueada (3.5d, linha "Conta tomada"); limite por conta independente de origem se aparecer abuso | `AuthIntegrationTest.lockout` / `lockoutCap` / `login` (mesma resposta para e-mail inexistente), `RateLimitIntegrationTest.limitPerIp` / `ipv6Block`, `RateLimitFilterTest` (Redis fora: não derruba a API) |
| Bug que pula o guard do dono; ação sensível sem rastro (3.5f) | **RLS por papel:** `app_role()` (V20, `SECURITY DEFINER`, só a API executa) diz o papel de quem está logado no estabelecimento da transação; as políticas de UPDATE/DELETE de `memberships`, UPDATE de `tenants` e INSERT/DELETE de `tenant_slug_aliases` exigem `OWNER` — um caminho que esqueça o `TenantAccess.owner` esbarra no banco (a checagem da aplicação fica: é ela que responde 403). **Log de auditoria** (`audit_log`): senha trocada/redefinida, conta bloqueada, cadastro confirmado, pedido e troca de e-mail, nome; política, cadastro e link do estabelecimento; convite e saída da equipe; exportar e apagar dados de cliente. Só ids, um código de ação e a rede truncada (IPv4 sem o último número, IPv6 pelo /64) — nada de e-mail, nome ou conteúdo (ids e rede são pseudônimos: dado pessoal mesmo assim, por isso a retenção). Só cresce pela função `audit_write` (o ator é o usuário da transação ou, nas ações pelo link do e-mail e no bloqueio, a conta afetada — mesmo com o navegador logado em outra conta; o estabelecimento só o da transação); a API não acessa a tabela diretamente (não apaga nem altera o rastro; ler e forjar, só se passando por um usuário — o RLS por papel protege contra bug, não contra a API comprometida); o dono lê as 100 mais recentes (`GET /api/tenants/{id}/audit`, função `audit_recent`, que confere o papel no banco); o worker apaga o que passou de 180 dias (`audit_purge`, com piso no banco, uma instância por vez). `deploy/check-roles.sql` confere os privilégios | `AuditIntegrationTest` (`ownerReadsLog`, `tableIsClosed`, `rlsByRole`, `retention`, `ownerSeesOnlyTenant`), `AccountAuditIntegrationTest`, `AuditTest`, `AuditRetentionTest`, auditoria conferida em `InviteIntegrationTest` e `CustomerPrivacyIntegrationTest`, `WorkerDatabaseRoleTest`, CI de produção (`check-roles.sql` depois do upgrade) |
| Estabelecimento sem dono; sócio que toma o negócio; saída da equipe (3.5g1) | **Pelo menos um dono:** sair e deixar de ser dono checam "há outro dono" depois da trava de escrita do estabelecimento (409); o gatilho `memberships_keep_owner` (V21, `SECURITY DEFINER`, ninguém executa diretamente) pega a mesma trava e recusa apagar ou rebaixar o último dono — também na exclusão em cascata da conta, não na do estabelecimento inteiro. **Um dono não derruba o outro:** as políticas de UPDATE/DELETE de `memberships` (V21) só deixam o dono mexer nas participações de profissionais e na própria; remover da equipe (`DELETE .../professionals/{id}/account`) recusa conta dona (409); tornar dono só vale para conta que já entrou pelo convite e só o dono faz (403; RLS por papel na V20). **Sair:** a política `memberships_leave` deixa cada um apagar só a própria participação. Auditado: `team.owner_added`, `team.owner_stepped_down`, `team.member_left` | `TeamIntegrationTest` (`secondOwner`, `transfer`, `stepDownKeepsMembership`, `professionalLeaves`, `concurrentLeaves`, `triggerSerializes`, `databaseRules`), `TenantAccessTest.neverRemovesOwner`, `WorkerDatabaseRoleTest` |
| Perda do banco; cópia de segurança vazando dados (ADR-019) | Serviço `backup` no compose de produção: `pg_dump` a cada 6 h **cifrado com a chave pública do age** (a privada fica fora do servidor: quem invadir não lê as cópias), arquivo gravado como `.part` e renomeado só inteiro, com sha256, 14 dias no volume; a chave privada entra na restauração só pela entrada padrão; usuário do banco só de leitura (`pg_read_all_data` + `BYPASSRLS`, sem escrita, sem superusuário, rede interna; `db-init/03-backup-role.sh`); healthcheck falha sem cópia recente. Cópia para fora da máquina e conferência do sha256 contra cópia forjada: roteiro em operacao.md (ainda manual) | CI, job "Produção": `deploy/backup/test-restore.sh` (usuário só lê; cópia cifrada e ilegível sem a chave; restaurada num banco vazio, igual ao original: linhas, políticas, funções, gatilhos, restrições, índices e permissões; e o roteiro até o fim, com a pilha subindo sobre o banco restaurado e o E2E), `check-roles.sql` (`agendai.check_backup`); scan da imagem `agendai-backup` |
| Encerramento por quem tomou a sessão; dados que somem sem aviso; link reaproveitado (3.5g2b) | **Encerrar** (`POST /api/tenants/{id}/closure`) só o dono, com a senha (falha conta para o bloqueio, numa transação própria; rota no limite por IP das que conferem senha), senha conferida antes da trava do estabelecimento, sem agendamento por acontecer (confirmado, ou pendente no prazo do código; 409: cancelar avisa os clientes) e com **carência de 30 dias**: a página sai do ar na hora (`tenant_by_slug` não acha estabelecimento em encerramento), o painel não aceita agendamento novo (`requireOpen`, com a trava compartilhada do estabelecimento — um agendamento simultâneo ou entra antes e barra o encerramento, ou espera e recebe 409), **todos os donos recebem e-mail** e qualquer um desiste (`DELETE .../closure`, também com e-mail). Depois da carência, o worker (`tenants_purge_closed`, V23, só o worker executa, uma instância por vez) apaga o estabelecimento e tudo dele em cascata — inclusive o log de auditoria dele — e deixa uma linha `tenant.purged` sem estabelecimento (ator: quem pediu; ADR-018); os links (o atual e os antigos) vão para `retired_slugs` e nunca voltam (`slug_taken`). Auditado: `tenant.closure_requested`, `tenant.closure_cancelled` | `BusinessClosureIntegrationTest` (`request`, `cancel`, `purge`, `cancelWins`, `bookWhileClosing`, `reserveWhileClosing`), `ClosedTenantsPurgeTest`, `WorkerDatabaseRoleTest`, `RateLimitFilterTest` |
| Link de estabelecimento reaproveitado para enganar clientes (3.5e2) | Só o dono edita o estabelecimento (`PUT /api/tenants/{id}/profile`; a equipe vê; outro estabelecimento, 404). Trocar o link (slug) guarda o antigo em `tenant_slug_aliases` (V19, RLS por estabelecimento): os links já mandados por e-mail (página, link pessoal, descadastro) continuam levando ao mesmo estabelecimento e **ninguém mais toma** o endereço antigo (`slug_taken` e `tenant_by_slug`, `SECURITY DEFINER`, passam a olhar os antigos); até 3 antigos por estabelecimento (não vira estoque de endereços); voltar a um antigo próprio vale. A consulta do link antigo próprio filtra pelo estabelecimento além do RLS (camada 2, ADR-006). Nome com as regras do cadastro (`@NoLinks`); fuso numa lista fechada (os do Brasil: um identificador que o navegador do cliente não conheça derrubaria a página pública); telefone só dígitos; endereço sem caracteres de controle. O contato aparece na página pública (o que o dono escolheu publicar); os e-mails levam sempre o link atual, mesmo quando a página foi aberta por um antigo. Limitações: o limite da página pública por estabelecimento conta por link digitado, então cada link antigo tem a própria cota (até 4 × 1200/min somados); dois estabelecimentos indo ao mesmo link novo no mesmo instante — o perdedor recebe o 409 genérico, não o "link em uso" | `TenantProfileIntegrationTest` (`edit`, `validation`, `changeSlug`), `PublicBookingIntegrationTest.browse`; front: `business.test.tsx` |
| Sequestro da conta pela troca de e-mail (3.5e1) | Trocar o e-mail (`POST /api/me/email`) exige a senha atual (errar conta como falha de login, a rota está no limite por IP) e só vale depois de o endereço novo confirmar pelo link mandado a ele (`POST /api/auth/email/change/confirm`: 24 h, uso único, só o hash; o endereço novo espera no próprio token, `account_tokens.new_email`, V18; um pedido novo invalida o anterior). Resposta sempre 202: endereço novo que já tem conta recebe um aviso em vez do link (quem pediu não descobre que ele existe). O endereço antigo é avisado do pedido (quando o link sai de fato) e da troca, com o novo mascarado (`a***@domínio`), e é por ele que o dono desfaz um pedido que não fez: redefinir a senha, ou trocá-la logado, gasta o pedido aberto. A confirmação é por um clique na página (não ao abrir: um leitor de links não confirma sozinho). Na troca, os links de redefinição mandados ao endereço antigo deixam de valer. Limitações: confirmada a troca, as sessões abertas continuam (o dono as vê e encerra na lista de aparelhos, 3.5h1) e não há como desfazê-la pelo sistema (o aviso ao endereço antigo orienta procurar o suporte; canal do titular na 3.5i); com o endereço novo já cadastrado ou o limite do destino estourado, o antigo não recebe aviso de pedido. Endereço que ganhou conta entre o pedido e a confirmação: o mesmo 400 (a unicidade é conferida também na gravação). Nome: as regras do cadastro (`@PlainText`, `@NoLinks`) | `AccountChangesIntegrationTest` (`changeName`, `changeEmail`, `emailTaken`, `linkRules`, `failuresCount`, `passwordChangeCancelsEmailChange`, `linksDoNotCross`, `requiresLoginAndRateLimited`), `EmailChangesTest` (corridas, limite), `RateLimitFilterTest`; front: `auth.test.tsx` |
| Conta tomada sem o dono perceber; força bruta pela troca de senha (3.5d) | Avisos por e-mail ao dono (fila da conta, depois do commit): **senha trocada**, **conta bloqueada** por tentativas erradas (com o caminho para desbloquear) e **login de aparelho novo**. Aparelho = cookie próprio `agendai_device` (256 bits, HttpOnly, Secure, SameSite=Strict, só em /api/auth, 400 dias), só o SHA-256 em `known_devices` (V17, 20 por conta); o primeiro aparelho da conta (confirmação do cadastro ou primeira entrada depois desta versão) não avisa. O aviso diz quando, navegador e sistema por lista fechada (nada do User-Agent cru) e a rede truncada (IPv4 sem o último número, IPv6 pelo /64). Na troca de senha logado (`PUT /api/me/password`), a senha atual errada conta como falha de login (o mesmo bloqueio progressivo; bloqueada, 429 sem conferir) e a rota entrou no limite por IP da autenticação — antes, um access token roubado testava senhas sem limite. Acertar a senha atual zera a escada do bloqueio, como no login. Limitações: apagar o cookie (aba anônima) faz cada entrada parecer aparelho novo (mais avisos, nunca menos); os avisos vão pela fila em memória da conta (ADR-013), que descarta quando cheia — uma onda de cadastros pode atrasar ou descartar um aviso; horário no fuso de Brasília. O cookie do aparelho é um identificador persistente de segurança (entra na política de privacidade, 3.5i) | `AuthIntegrationTest` (`newDeviceNotice`, `changePasswordFailuresAndNotices`, `changePasswordRateLimited`, `refreshDoesNotTouchDevice`), `DevicesTest`, `RateLimitFilterTest` |
| Agendaí como disparador de e-mail e de phishing (3.5c) | O código de confirmação da página pública vai para qualquer endereço digitado, com o remetente do Agendaí e o nome do estabelecimento no assunto: **limite por e-mail de destino** somando todos os estabelecimentos e origens (5 por hora, 10 por dia; no Redis, chave só com o SHA-256 do endereço normalizado para a caixa — `ana+x@`, maiúsculas e pontos no Gmail contam juntos; já acima, 429 antes de gravar o pendente ou gastar a reserva; corrida entre a checagem e o envio, 429 e o pendente desfeito; uma recusa não gasta a cota do dia; Redis fora, 503). Limitação: quem sabe o e-mail de alguém consegue gastar a cota dele e impedir que receba código por esse endereço até o dia virar (UTC) — a mensagem sugere usar outro. **Nomes sem link nem e-mail** (`@NoLinks`: `http(s):`, `www.`, `@` e "palavra.domínio", inclusive com os pontos que a normalização de domínio aceita, como `．`) no estabelecimento (cadastro e criação), serviço, profissional e cliente (página e painel) — os nomes que vão nos e-mails. Remetente autenticado (SPF, DKIM, DMARC — roteiro em operacao.md). Limitação: a regra pega o óbvio, não o disfarçado ("exemplo [ponto] com"); nomes gravados antes da 3.5c não são revistos | `PublicReservationIntegrationTest` (`destinationLimit`, `noLinksInCustomerName`), `MailDestinationLimitTest` (Redis fora, corrida), `CommonTest` (`noLinks`, `emailKeys`), `AuthIntegrationTest.registerValidation`, `CatalogIntegrationTest.serviceValidation`, `BookingIntegrationTest.validation`, `PasswordResetIntegrationTest.resetConfirmsPendingSignup` (criar estabelecimento); front: `client.test.ts` |
| Enumeração de contas e cadastro em nome de outra pessoa (3.5b) | O cadastro (`POST /api/auth/register`; o nome do negócio é opcional desde a 3.5g3 — qualquer cadastro pode vir sem; a conta fica sem estabelecimento até aceitar um convite ou criar o seu, o mesmo estado da conta confirmada pelo "esqueci a senha"; recadastrar antes de confirmar troca também o negócio pendente, inclusive para nenhum — e passa pelas mesmas regras quando vem) responde sempre 202 sem corpo: na requisição só se valida a senha (a resposta depende só do que foi digitado), calcula o BCrypt (o mesmo custo com e sem conta) e contam os limites (10/h por origem; 3/h por destino, orçamento próprio, à parte do "esqueci a senha"); procurar a conta e mandar o e-mail acontecem em segundo plano (ADR-013). E-mail novo vira conta **não confirmada**, sem estabelecimento (o nome do negócio espera em `pending_business_name`; o banco recusa conta confirmada com negócio pendente); conta não confirmada não entra, não tem página pública nem manda e-mail a cliente nenhum. E-mail de conta confirmada: nada muda nela e o dono recebe um aviso. Cadastro repetido antes de confirmar substitui os dados e invalida o link anterior. Confirmar (`POST /api/auth/email/confirm`) exige o link (24 h, uso único, só o hash) **e a senha do cadastro**: quem recebe o e-mail de um cadastro feito por outra pessoa não ativa, ao clicar, uma conta cuja senha está com ela. Redefinir a senha pelo link também confirma (prova o mesmo), mas descarta o negócio pendente — pode ter sido digitado por quem fez o cadastro em nome dela; ela cria o estabelecimento depois de entrar (`POST /api/tenants`, só quem ainda não é dono de nenhum). Login: o mesmo 401, com um BCrypt, para e-mail inexistente, senha errada, conta bloqueada (mesmo com a senha certa) e conta não confirmada; o BCrypt roda antes de travar a linha da conta (dois logins simultâneos no mesmo e-mail não se esperam — a espera diria que a conta existe) e a senha é conferida de novo depois da trava. O cadastro depende do Redis (limite por destino): fora do ar, 503 para todos. Limitações: dois primeiros cadastros simultâneos do mesmo e-mail — o segundo bate na unicidade e é refeito uma vez como recadastro; contas que nunca confirmam são apagadas depois de 7 dias sem link valendo (`AccountsCleanup`, 3.5h1); a fila de e-mails da conta é dividida entre cadastro e "esqueci a senha" (muitos cadastros de muitas origens podem atrasar ou descartar e-mails de redefinição) | `AuthIntegrationTest` (`registerCreatesOwnerAndTenant`, `registerExistingEmail`, `registerAgainBeforeConfirming`, `confirmationExpiryAndLimits`, `loginSameResponse`, `lockout`), `PasswordResetIntegrationTest` (`resetConfirmsPendingSignup`, `purposesDoNotMix`), `AuthServiceTest` (BCrypt antes da trava, senha trocada no meio, conta apagada no meio), `SignupsTest` (a requisição não toca o banco; 429 antes do BCrypt; unicidade refeita; negócio descartado pelo reset), `RedisDownIntegrationTest.forgotNeedsRedis`; front: `auth.test.tsx` (cadastro e confirmação); E2E de produção (cadastro → e-mail → confirmação pelo nginx), `AuthIntegrationTest.registerWithoutBusiness` (3.5g3, com o recadastro que tira o negócio pendente), `InviteIntegrationTest.professionalOnlyAccount`; front: `auth.test.tsx` ("cadastro só de profissional") |
| Recuperação de senha virando porta de entrada, oráculo de contas ou disparador de e-mail (3.5a) | Pedir o link (`POST /api/auth/password/forgot`) responde sempre 202 sem corpo, com ou sem conta: na requisição só contam os limites; procurar a conta, gravar o token e mandar o e-mail acontecem depois, numa fila em memória da API (`AccountMail`, ADR-013) — nem o tempo nem uma falha do banco ou do SMTP dependem de haver conta. Limite por origem (10/h, IPv6 por /64 → 429) e por e-mail de destino (3/h, chave só com o SHA-256 do endereço; acima dele, o mesmo 202 sem e-mail), no Redis; Redis fora → 503 para todos (sem o limite por destino não sai e-mail); no nginx, a mesma zona rígida do login. Token de 256 bits, só o SHA-256 no banco (`account_tokens`, V15), finalidade própria, 30 min (o banco recusa mais de 1 h), uso único: redefinir trava a conta e depois o token (ordem fixa: dois links ao mesmo tempo não se travam em ciclo); no fragmento da URL (`/redefinir-senha#token`) e no corpo do POST; a página o tira da barra de endereço e não tenta renovar sessão. Redefinir aplica a política de senha do cadastro, encerra todas as sessões (versão do access token e todos os refresh), zera as falhas e a escada do bloqueio, gasta os outros links abertos e avisa o dono por e-mail; trocar a senha logado também gasta os links abertos. Link inválido, usado, vencido ou malformado: a mesma resposta | `PasswordResetIntegrationTest` (`fullFlow`, `sameResponse`, `expiryAndConsumption`, `limits`, `resetClearsLockState`, `concurrentUse`, `changePasswordConsumesLinks`, `validation`), `PasswordResetTest` (a requisição não toca o banco; fronteiras; conta apagada; link malformado; chaves do limite; Redis fora), `AccountMailTest` (só depois do commit; provedor fora, preparação com erro e fila cheia não derrubam nada; log sem endereço; desligamento), `RedisDownIntegrationTest.forgotNeedsRedis`, `ArchitectureTest.accountMailOnlyForAccounts`; front: `passwordReset.test.tsx` |
| Senha fraca | Política com lista de senhas comuns e disfarces (`s3nh@`), sem nome/e-mail | `PasswordStrengthTest`, `AuthIntegrationTest.registerValidation` |
| Sessão roubada | Access token curto (15 min) **só em memória** no front + refresh token em cookie `HttpOnly; Secure; SameSite=Strict` com rotação e detecção de reuso (ADR-005). **Sessões por aparelho (3.5h1):** a tela da conta lista onde a conta está logada (rótulo da lista fechada, sem User-Agent cru nem IP) e encerra um aparelho ou todos os outros; o access token leva a sessão (`sid`) e o filtro confere a cada requisição que ela segue ativa, então encerrar derruba o token na hora; sessão de outra conta ou já encerrada: o mesmo 404; sessão encerrada não renova nem com um refresh ainda não usado (o último uso grava com UPDATE condicional — nunca reabre uma sessão encerrada); a lista só mostra as que ainda renovam (até 50); encerrar a sessão atual pela lista também apaga o cookie. Sair encerra a sessão deste aparelho; trocar ou redefinir a senha encerra todas. Auditado: `account.session_revoked`, `account.sessions_revoked` | `SessionsIntegrationTest` (`listAndRevoke`, `revokeOthersAndLogout`, `revokedSessionDoesNotRotate`, `changePasswordLeavesOnlyThis`, `staleSessionsHidden`), `CurrentUserTest.sessionId`, `ArchitectureTest.securityDoesNotDependOnAuth`, `AuthIntegrationTest.refreshRotates` / `refreshReuseRevokesFamily` / `expiry` / `logout` / `changePassword`, `JwtServiceTest` (sem `sid` ou `sid` inválido recusado), `JwtAuthFilterTest` (versão antiga, outra sessão e sessão encerrada recusadas); front: `sessions.test.tsx`, `client.test.ts` (nenhum token de sessão em `localStorage`/`sessionStorage`; um refresh por vez, inclusive entre abas); E2E: atributos do cookie, rotação e reuso através do nginx |
| Link de cancelar/remarcar vazado | Token de 256 bits (o mesmo da confirmação), só o SHA-256 no banco, escopo de um agendamento, vale até o fim do atendimento; vai no fragmento da URL (`/gerenciar#token`, nunca no servidor nem no Referer) e no corpo das chamadas; ações só dentro do prazo da política; remarcar passa o token para o agendamento novo e o antigo deixa de responder; a consulta não devolve telefone nem e-mail | `ManageLinkIntegrationTest` (`lookupAndCancel`, `tooLateAndExpiredLink`, `reschedule`, `rescheduleFailuresKeepBooking`, `isolation`) |
| Convite para a equipe reutilizado ou vazado | Código de 256 bits mostrado uma vez, só o SHA-256 no banco, uso único, expira em 72 h, revogável (novo convite revoga o anterior); vai no fragmento da URL (`/convite#código`, nunca enviado ao servidor nem no Referer) e no corpo do POST; antes do login fica só em `sessionStorage` desta aba (some ao aceitar, recusar, sair da conta ou fechar a aba); resposta igual para código inválido, usado, revogado ou vencido; aceitar passa por função `SECURITY DEFINER` com o usuário da transação (a política de `memberships` continua barrando entrada direta) | `InviteIntegrationTest` (fluxo, `invalidCodes`, `concurrentAccept`), `InviteRowLevelSecurityTest` |
| Profissional vendo ou mexendo na agenda de outro (dados de clientes); ex-funcionário | Agenda, agendamentos, status e bloqueios só do profissional **ativo** vinculado à conta (ADR-010); o dono, em todos; membro sem vínculo, em nenhum; o dono tira a conta da equipe (`DELETE .../account`) e o vínculo some pela FK; ao agendar com telefone de cliente existente, o profissional não recebe o e-mail guardado | `InviteIntegrationTest.ownAgendaBookings` / `ownTimeOff` / `inactiveProfessional` / `removeAccount` / `customerEmailNotLeaked`, `ActorTest` |
| Campo extra no JSON (mass assignment) | `fail-on-unknown-properties`; DTOs separados das entidades | `AuthIntegrationTest.registerValidation` (`role` extra → 400); E2E; `ArchitectureTest.noEntitiesInApi` |
| Injeção (SQL, HTML, cabeçalho de e-mail) | Só consultas parametrizadas; texto sem caracteres de controle; e-mails com conteúdo escapado | `AuthIntegrationTest.registerValidation` (quebra de linha, NUL e U+2028 recusados); consultas parametrizadas (CodeQL); e-mails: fase 3 |
| XSS | React sem `dangerouslySetInnerHTML`; CSP `script-src 'self'`; token fora do `localStorage` | E2E (CSP `script-src 'self'`, `frame-ancestors 'none'`); `client.test.ts` (token fora do armazenamento do navegador) |
| CSRF | Rotas da API com `Authorization` (não cookie); a única rota com cookie (refresh) exige `SameSite=Strict` + cabeçalho próprio. Por isso o CSRF do Spring Security fica desligado: o token dele exigiria um cookie legível pelo JavaScript só para proteger uma rota já protegida (alerta `java/spring-disabled-csrf-protection` do CodeQL dispensado como falso positivo, PR #1) | `AuthIntegrationTest.refreshRotates` (refresh sem `X-Requested-With` → 403), `SecurityHardeningIntegrationTest.cors`; E2E |
| Erro vazando detalhe interno | Respostas de erro padronizadas, sem stack trace, SQL ou classe | `GlobalExceptionHandlerTest`, `SecurityHardeningIntegrationTest.errorsDoNotLeak` |
| Configuração insegura em produção | A API não sobe com segredo fraco, CORS aberto, banco errado ou usuário do banco com privilégio de dono | `ProductionConfigValidatorTest` (inclui senha do Redis e cookie `Secure`) |
| Falha de SQL virar controle do banco | Três usuários no PostgreSQL: superusuário só cria; dono só migra; API só DML | `RowLevelSecurityTest.appUserIsUnprivileged` (a API conecta sem superusuário nem BYPASSRLS); CI sobe a produção com os três usuários |
| Dependência ou imagem vulnerável | Dependabot (versões e alertas), Trivy no CI barrando HIGH/CRITICAL corrigíveis, CodeQL, Actions e imagens fixadas por hash | CI: Trivy nas imagens (falha em HIGH/CRITICAL corrigível), CodeQL, Dependabot |
| Segredo commitado | Varredura de segredos + proteção de push do GitHub; `.env*` no `.gitignore` | `.gitignore`; varredura de segredos e proteção de push: ativar nas configurações do GitHub |
| Dados pessoais em log ou trace | Logs sem e-mail/telefone (só ids e contagens), traces sem corpo de requisição. **Teste de log (3.5h1):** os fluxos da conta (cadastro novo e repetido, login certo e errado até bloquear, esqueci a senha com e sem conta, redefinição inválida, troca de senha errada e certa, refresh revogado, sessões, sair) (e o reuso de um refresh) rodam com um coletor no logger raiz, nos níveis configurados; depois de todos os e-mails saírem, nenhuma linha (mensagem, exceção, MDC) traz e-mail, nome, senha, IP, User-Agent ou token | `LogPrivacyIntegrationTest`, `AccountMailTest` (log sem endereço) |

## Eventos (fases 3a e 3b)

- O RabbitMQ fica só na rede interna (`data`). Filas *quorum* em disco.
- Só o worker tem usuário no broker (3b1, `deploy/rabbitmq/init-users.sh`): `agendai_worker` declara, lê e publica
  só em `agendai.*` e no exchange padrão (espera e fila de falhas). Pelo exchange padrão ele alcançaria qualquer fila
  do vhost — hoje só existem as `agendai.*`; uma fila de outro sistema no mesmo vhost ficaria ao alcance dele. A API
  não tem credencial do RabbitMQ (a autoconfiguração fica excluída no papel `api`). Senha aleatória de 16+
  caracteres, só `[A-Za-z0-9._-]` (o script recusa; o validador de produção cobra o tamanho). Não existe administrador:
  o script fala com o nó pelo cookie do Erlang (volume do broker, montado só leitura no container de init) e apaga
  qualquer outro usuário (o `guest` da imagem, o administrador da 3a; o CI confere depois do upgrade). A senha vai
  num arquivo do tmpfs do container de init, nunca na linha de comando. Para depurar, `rabbitmqctl` de dentro do
  container do broker, não um usuário criado à mão (o próximo `up` o apaga).
- Três processos, cada um com o que usa (3b1): o `migrate` é o único com a senha do dono das tabelas (roda e sai); a
  API, exposta à internet, não tem a do dono nem a do RabbitMQ; o worker não tem porta da API (health na 8081, só no
  localhost do container), não recebe o segredo do JWT (sem ele, sorteia uma chave: nenhum token vale ali; onde a API
  roda, segredo ausente impede a partida), a senha do Redis nem a do dono, e sai para o SMTP por uma rede própria
  (`egress`), fora do alcance do nginx. Produção exige exatamente um papel por processo; sem papel, ou com mais de um,
  não sobe.
- O conteúdo do aviso (e-mail do cliente, texto com o link pessoal) fica no `outbox_events` só até ser publicado: ao
  marcar como publicado, o `payload` vira nulo (`CHECK` garante). O `outbox_events` tem RLS por estabelecimento; o
  publicador lê por funções `SECURITY DEFINER` que só pegam e marcam.
- Na fila, a mensagem fica até ser consumida (segundos; até 3 h com o provedor fora); na fila de falhas e na dos não
  roteados, no máximo 7 dias (TTL e teto de 10 mil; o reenvio conta os 7 dias da publicação e descarta o que passou,
  e o que já foi reenviado 3 vezes — reenviar não estica o prazo). Risco aceito: nesse tempo o link pessoal (token em claro) e o
  e-mail ficam no disco do RabbitMQ, na rede interna e no volume dele — fora do alcance da anonimização (LGPD). O
  código de confirmação nunca passa pelo outbox (emenda ao ADR-003).
- Container do RabbitMQ sem root (usuário da imagem), sem capacidades, sistema de arquivos somente leitura (dados no
  volume), memória limitada com alarme abaixo do limite (`deploy/rabbitmq/90-agendai.conf`). Portas internas (métricas,
  distribuição) só na rede `data`.
- `processed_events` não tem `tenant_id` nem RLS, de propósito: guarda só o id do evento e a hora (nenhum dado de
  estabelecimento ou cliente).
- Operação (3b2): as métricas do worker ficam no localhost do container (`health,metrics` na 8081, nada sai para a
  rede); os alertas vão para o log só com números e nomes de fila, nunca conteúdo de mensagem. O reenvio da fila de
  falhas é um comando avulso (`redrive`), que exige acesso ao host — nenhum endpoint, nenhuma porta. A limpeza apaga os
  eventos publicados (já sem conteúdo) depois de 7 dias e os ids processados depois de 14, por funções `SECURITY
  DEFINER` que só fazem isso (V11), e nunca os pendentes. O banco garante um piso, seja qual for a data que quem chama
  mandar: nada publicado há menos de 1 dia, nem processado há menos de 10 (mais que 3 h de tentativas + 7 dias da fila
  de falhas) — um bug ou uma injeção de SQL que chame a limpeza com "agora" não apaga a idempotência.
- Papéis no banco por processo (3c1, V12 e `deploy/db-init/01-roles.sh`): dois grupos sem login com nome fixo
  (`agendai_role_api`, `agendai_role_worker`), porque as migrações não sabem os nomes de login. **Nenhuma função tem
  EXECUTE público**: a V12 fecha as que existiam, e o db-init retira o EXECUTE padrão de PUBLIC das que o dono criar
  (global, sem `IN SCHEMA`: com ele o REVOKE não desfaz o padrão embutido). A API executa as do RLS e da página
  pública; o worker, só as dele (outbox, limpeza, expiração de pendentes, retenção). O worker tem login próprio
  (`DATABASE_WORKER_USERNAME`) **sem nenhuma tabela de estabelecimento** — só INSERT na `processed_events`, que a API,
  por sua vez, não lê nem grava. O worker não consulta tabela de estabelecimento; vê só, pelas funções dele, o conteúdo
  dos avisos pendentes (o e-mail a enviar) e o que a expiração e a retenção alteram. Uma falha na API não apaga a
  idempotência nem roda a retenção. O db-init recusa nome de grupo como login e tira da API qualquer tabela que uma
  migração tenha dado ao worker. Em dev e nos testes (um processo), o usuário da aplicação fica nos dois grupos.
  Lembretes (3c2, V13): o worker lê, por `reminders_claim`, só o nome e o e-mail do cliente e o horário, serviço e
  profissional dos confirmados que entraram na janela — com o relógio do banco: quem chama não escolhe a hora (senão
  o login do worker leria os contatos de agendamentos de qualquer época, e um relógio adiantado suprimiria lembretes).
  Grava o aviso por `outbox_enqueue`: só o tipo de lembrete e só um e-mail de texto (exatamente `to`, `subject`,
  `text`, até 16 KB). **Só e-mail verificado recebe lembrete**: o de quem confirmou o código pela página ou, pelo
  painel, o do cadastro que já confirmou um código no mesmo estabelecimento. E-mail só digitado pela equipe, ou
  deixado no cadastro por uma reserva nunca confirmada (alguém com o telefone da vítima e o próprio e-mail), não
  recebe nada — senão os lembretes de outra pessoa iriam para ele, e o painel viraria um disparador de e-mail para
  endereços de terceiros com conteúdo escolhido pelo estabelecimento. O registro do que foi lembrado (`reminders_sent`) é só do dono, sai 7 dias depois do atendimento, e o db-init
  não o devolve à API ao rodar de novo (passa ao grupo só o que o login da API já tinha). O lembrete não leva o link
  pessoal (o token não fica guardado em claro). Risco aceito: cancelado no instante em que o lembrete foi
  reivindicado (o cancelamento espera a transação do worker) ou entre o outbox e o envio, o lembrete ainda sai — o
  aviso de cancelamento chega logo depois.
  Descadastro (3d1, V14): cada lembrete leva um link próprio (`/agendar/{link}/lembretes#token`) e o cabeçalho
  `List-Unsubscribe`. O token (244 bits aleatórios, gerado no banco) vai no e-mail; no banco fica o hash, o
  estabelecimento, o canal e o hash do endereço (`reminder_links`, 90 dias). Como o link pessoal, o token passa em
  claro pelo outbox até ser publicado e pelo RabbitMQ (até 7 dias na fila de falhas) — risco aceito: quem lê o banco
  ou o volume do broker nesse tempo liga ou desliga os lembretes daquela pessoa, e só isso. O token vai no fragmento
  (não chega ao servidor no endereço nem ao log do nginx) e segue no corpo; a página só age no botão (programa que
  abre os links do e-mail para checar não descadastra ninguém). A rota passa pelo guard da página pública (formato do
  link, estabelecimento, RLS da transação) e a função só aceita links daquele estabelecimento: link de outro,
  desconhecido ou vencido dá o mesmo 404, e a resposta não traz o endereço. Só o descadastro sai pela API, por função
  (`reminder_opt_out`); o worker só cria links (`reminder_link`). O link no cabeçalho só passa se for http(s) sem
  espaço, quebra de linha nem `< >` (banco e worker): nada injeta cabeçalho no e-mail. Os avisos do próprio
  agendamento (confirmação, cancelamento) continuam: são da transação. LGPD: `reminder_opt_outs` (estabelecimento,
  canal, hash do endereço) fica enquanto o estabelecimento existir, mesmo depois de apagar ou anonimizar o cliente —
  é a lista de supressão, no interesse do próprio titular (não voltar a receber); `reminder_links` guarda o hash do
  endereço por até 90 dias. Hash sem sal de um endereço conhecido se confirma por dicionário: é dado pseudonimizado,
  não anônimo. Pendente: `List-Unsubscribe-Post` (descadastro de um clique, exigido pelo Gmail para remetente de
  volume), que pede o token na URL.
  Testes: `WorkerDatabaseRoleTest` (matriz de funções e tabelas lida do catálogo, por sondas de um grupo só; o banco
  dos testes nasce com as funções abertas, como um antigo, e quem fecha é a V12), `DbInitRolesTest` (o script de
  produção de verdade: dev, produção, banco antigo, configuração recusada, função nova fechada) e, no CI de produção,
  `deploy/check-roles.sql` no banco que passou pelo upgrade.
- Risco aceito: a senha das definições vai do `rabbitmqctl` ao nó pela distribuição do Erlang, sem TLS, na rede
  interna `data` — o mesmo nível do login AMQP dos serviços.
- Testes: `OutboxIntegrationTest` (RabbitMQ fora → o aviso sai quando volta; duplicado → um e-mail; evento travado
  por outra instância → pulado, e o livre ao lado sai na hora; malformado → fila de falhas; fila de espera devolve;
  sem fila → não roteados), `OutboxRowLevelSecurityTest` (RLS; aviso desfeito com a transação; fora de transação,
  recusado), `EmailWorkerTest` (espera × fila de falhas), `ManageLinkIntegrationTest.noticeFailureKeepsResult`
  (provedor fora por mais que uma tentativa) e a regra ArchUnit "RabbitMQ só pelo `notification`". Na 3b1:
  `RabbitPermissionsTest` (o script de produção num broker com o administrador da 3a: o que o worker pode e não pode,
  troca de senha, usuário à mão apagado, senha fraca ou fora do alfabeto recusada), `RolesTest` (o que cada papel
  sobe), `MigrateOnlyTest`, `ProductionConfigValidatorTest` (o que cada papel exige) e o E2E de produção (upgrade da
  3a: o aviso sai pelo worker separado e só sobra o usuário do worker no broker). Na 3b2: `EventsCleanupTest` (o que
  sai e o que fica, pendente nunca, uma instância por vez, lote), `ClusterLockTest`, `MessagingWatchTest` (limites e
  mudança de estado), `DeadLetterRedriveTest` (limite, ordem, só o que estava lá, malformada) e, no CI de produção, o
  comando de reenvio e as métricas do worker com a configuração real.

Risco aceito (3.5a): os e-mails da conta (link de redefinir senha e avisos) saem por uma fila em memória da API, não
pelo outbox — o link é uma credencial e não fica em claro no banco nem no disco do RabbitMQ. Se a API reiniciar com
e-mail na fila (até 100 por instância; cheia, descarta com aviso no log; ao desligar, o que não saiu em 10 s vai ao
log como contagem), ele se perde e a pessoa pede de novo. Quem dispara muitos pedidos de muitas origens para contas
reais pode encher a fila e atrasar ou descartar e-mails legítimos (o limite por destino segura cada endereço). A
chave do limite por destino é o SHA-256 sem sal do e-mail: quem lê o Redis confirma, por dicionário, se um endereço
conhecido pediu redefinição na última hora. ADR-013.

## Riscos aceitos (revisão da fase 0) — resolvidos na fase 3.5

Os dois riscos aceitos na revisão da fase 0 foram fechados:

- **Descobrir se um e-mail tem conta** (o cadastro respondia 409; a conta bloqueada, 429): desde a 3.5b o cadastro
  responde sempre 202 e o login responde o mesmo 401, com o mesmo custo, para e-mail inexistente, senha errada, conta
  bloqueada e conta não confirmada (linha "Enumeração de contas", acima).
- **Bloqueio de conta como negação de serviço** (quem sabe o e-mail do dono o mantinha bloqueado por até 24 h): desde a
  3.5a o dono desbloqueia na hora pelo "esqueci a senha" (linha "Recuperação de senha", acima). Resta o que a linha
  "Força bruta" registra.

Corrigido na mesma revisão: a política de INSERT em `memberships` aceitava o próprio usuário em **qualquer**
estabelecimento (um bug futuro que deixasse o `tenant_id` vir do cliente bastaria). Agora só entra quem cria um
estabelecimento ainda sem membros; teste `RowLevelSecurityTest.cannotJoinForeignTenant`.

Fase 1c (agendamentos): horário duplo impossível no banco (restrição de exclusão, teste com 100 pedidos simultâneos);
RLS e FKs compostas também em `bookings` e `customers` (`BookingRowLevelSecurityTest`). Revisão: teto de 1000
agendamentos criados por estabelecimento em 24 h (criar e cancelar em laço não enche o banco); telefone já cadastrado
com outro nome é 409 sem revelar o nome (não vira consulta "telefone → cliente"); mudança de status atômica (dois
pedidos simultâneos não se sobrescrevem); `@PlainText` passa a barrar também controles fora do ASCII (NEL) e
caracteres invisíveis de formatação (inversão de sentido), e vale para o e-mail do cliente. Desde a 1d, o profissional
da equipe só age na própria agenda (linha "Profissional vendo ou mexendo na agenda de outro", acima).

Fase 2b (agendar pela página): e-mail fora do ar → 503 e nada fica (a transação desfaz o pendente;
`PublicReservationIntegrationTest.mailDown`); o e-mail é texto puro; o código e o token nunca vão para log.
O e-mail do código não leva o nome digitado (é enviado pelo Agendaí a um endereço qualquer). Tetos por origem: os
agendamentos da página têm teto diário próprio e de pendentes abertos (50 por estabelecimento) — um robô não trava o
painel. Pendências: limite por e-mail de destino e barrar URL nos nomes que vão no e-mail (resolvidas na 3.5c); clientes de tentativas nunca confirmadas ficam guardados (resolvido na 2d: a retenção os anonimiza em 30 dias); EXECUTE da
função de expiração restrito ao papel da API (hoje vale o USAGE do schema, só dele).

Fase 1d (convite), riscos aceitos e pendências: o 409 "telefone com outro nome" confirma a um profissional da equipe
que aquele telefone é cliente do estabelecimento (sem revelar nome nem e-mail); o aceite de convite não tem limite por
IP (código de 256 bits, exige login); a página de aceite não mostra o nome do estabelecimento antes de aceitar
(prévia por hash, com limite, fica para depois). Convites usados/vencidos/revogados saem 30 dias depois (`InvitesCleanup`, função `invites_purge`, 3.5h1).

Revisão da fase 1b (agenda): datas fora de uma janela razoável (listagem de 1 ano para trás a 2 para a frente; bloqueio
terminando em até 2 anos) viram 400 em vez de 500 com stack no log, e nenhum bloqueio "eterno" ocupa o teto dos
futuros; os horários livres só leem bloqueios ainda não terminados (no máximo 200), por maior que seja o histórico.
Pendente: retenção dos bloqueios de agenda antigos (o motivo é texto livre; apagar depois de quanto tempo é decisão de produto — fica registrada no roadmap).

## LGPD

- **Mínimo necessário:** do cliente, só nome, e-mail e telefone; nada de CPF.
- **Finalidade explícita** na página pública; consentimento separado para lembretes por WhatsApp.
- **Direitos do titular (2d):** o estabelecimento é o controlador; o cliente pede a ele, e só o **dono** responde, pela
  agenda: exportar (`GET /customers/{id}/export`, JSON com o cadastro e os agendamentos, inclusive o contato que a
  página registrou) e apagar (`DELETE /customers/{id}`). Apagar anonimiza: nome vira "Cliente removido", telefone e
  e-mail somem do cadastro; nos agendamentos somem o contato, a observação e o link pessoal; ficam horário, serviço,
  profissional, status e preço (agenda e caixa). Com agendamento por acontecer (pendente ou confirmado), 409 (cancele
  antes). O telefone liberado pode voltar num cadastro novo. Testes: `CustomerPrivacyIntegrationTest` (só o dono;
  outro estabelecimento 404; o link pessoal para de valer).
- **Dados do dono e da equipe (3.5g2a):** cada conta exporta os próprios dados (`GET /api/me/export`: cadastro, os
  estabelecimentos de que participa e as datas dos aparelhos conhecidos — nada de hash de senha, versão do token,
  contadores de bloqueio ou marca do aparelho); o **dono** exporta o estabelecimento inteiro (`GET
  /api/tenants/{id}/export`: cadastro, política, serviços, equipe com expediente, clientes e agendamentos — nada do
  código de confirmação, do link pessoal nem da conta de ninguém da equipe), com teto de 20.000 clientes e 20.000
  agendamentos (os mais recentes, com `customersTruncated`/`bookingsTruncated`), numa foto só do banco (REPEATABLE
  READ). As duas levam `formatVersion` e são auditadas (`account.exported`, `tenant.exported`). Limite próprio por IP
  (`RateLimitFilter.forExports`, `rl:export:`, 10/min, junto com a exportação de cliente): exportar não gasta o
  orçamento do login de quem está atrás do mesmo IP.
  Testes: `AccountChangesIntegrationTest.exportAccount`, `CustomerPrivacyIntegrationTest.businessExport` (profissional
  403, outro estabelecimento 404) e `businessExportTruncated`, `RateLimitFilterTest`.
- **Excluir a conta (3.5g2c):** `POST /api/me/deletion` com a senha (falha conta para o bloqueio, numa transação
  própria; rota no limite por IP das que conferem senha); pega a trava de cada estabelecimento da conta em ordem fixa e
  relê a participação e os donos já com a trava e recusa (409) se ela for a única dona de um que não
  esteja em encerramento — o banco garante o mesmo (gatilho da V21,
  que a V24 deixa passar só a saída do único dono de um estabelecimento em encerramento — rebaixá-lo continua
  barrado). Apaga em cascata as participações, sessões (refresh),
  links por e-mail, aparelhos conhecidos e convites criados por ela; o profissional vinculado fica sem conta e os
  agendamentos ficam. No log: `team.member_left` em cada equipe e `account.deleted` (alvo = id), com o ator nulo depois
  da exclusão; e-mail de aviso ao endereço; o cookie da sessão é apagado na resposta e o access token deixa de valer
  (a conta não existe). Testes: `AccountDeletionIntegrationTest` (`refusals`, `deletes`, `noTeams`, `waitsForTheLock`),
  `RateLimitFilterTest`; front: `accountDeletion.test.tsx`.
- **Titular certo:** a página liga o agendamento ao cadastro pelo telefone, e outra pessoa pode ter agendado com ele.
  A agenda mostra quem agendou e, quando difere, o cadastro (`registeredName`) — é sobre ele que exportar e apagar
  agem, e a confirmação nomeia o cadastro e o telefone. A exportação não entrega o contato de terceiro (nome e e-mail
  diferentes do cadastro): fica só a marca `otherContact`.
- **Apagar × agendar ao mesmo tempo:** apagar trava a linha do cadastro (`FOR UPDATE`) e quem agenda a lê com
  `FOR SHARE`: ou o agendamento termina antes e conta para o 409, ou chega depois e cria um cadastro novo — nunca fica
  ligado ao anonimizado (`bookWhileForgetting`).
- **O que fica depois de anonimizar:** e-mails já enviados (no provedor e na caixa do cliente), backups do banco até
  vencerem e logs de acesso com IP; nada disso sai pela API.
- **Retenção (2d):** um job (a cada 6 h, lotes de 500, função `anonymize_stale_customers` — V9, `SECURITY DEFINER`,
  `SKIP LOCKED`, relógio limitado ao `now()` do banco) anonimiza a tentativa pela página nunca confirmada depois de 30
  dias e o cliente sem agendamento há 24 meses.
- **Finalidade (2d):** o formulário da página diz para que os dados servem, por quanto tempo ficam e a quem pedir
  cópia ou exclusão.
- **Pendências (2d):** o dono só alcança um cliente pela agenda (até 366 dias para trás): o cliente com último
  agendamento entre 1 ano e 24 meses ainda não tem caminho pela interface (busca por telefone, só para o dono); EXECUTE
  de `anonymize_stale_customers` restrito ao papel da API (como o da V7: o nome do papel vem do ambiente; hoje vale o
  USAGE do schema).
- **Motivo de bloqueio** ("médico", "exame") pode ser dado de saúde da equipe: só o dono vê; o resto da equipe vê só
  o período (`ScheduleIntegrationTest.timeOffAccess`), e a página pública nunca o recebe.

## Processo

- Toda funcionalidade nova passa pelo agente `revisor-seguranca` antes do PR, e o resultado vai para a descrição do PR.
- Revisões de segurança completas ao fim de cada fase, registradas aqui (achados, correção e teste de cada um).
- Teste de mutação (PIT) obrigatório nos pacotes `security`, `auth` e nas regras de agendamento.
