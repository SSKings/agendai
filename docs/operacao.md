# Operação — eventos e notificações

Roteiro para quem mantém a pilha de produção (`deploy/docker-compose.prod.yml`). Nos comandos,
`dc` = `docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env.prod`.

## Alertas

O worker (`MessagingWatch`) mede o outbox e as filas a cada minuto e escreve no log **só quando o estado muda**: uma
linha `ALERTA <nome>` ao começar e `Alerta resolvido: <nome>` ao acabar. Em produção o log é JSON (ECS) e cada linha
dessas leva o campo `agendai.alert` — é por ele que um coletor de log (Loki, CloudWatch, Datadog…) dispara a
notificação. Com várias réplicas do worker, cada uma avisa (num painel, agregar as métricas por máximo, não por soma).

**Worker parado não avisa nada** — sem log, parece saúde. O coletor também precisa alertar quando o worker fica
`unhealthy` (`dc ps worker`) ou some do log por mais de alguns minutos.

| Alerta | Quando | O que fazer |
|---|---|---|
| `outbox` | o evento pendente mais antigo tem mais de 5 min (`agendai.watch.outbox-stuck`) | o worker publica a cada 1 s: ou ele está sem falar com o RabbitMQ (log `Outbox sem publicar`), ou o broker está fora (`dc ps rabbitmq`). Nada se perde: os eventos saem quando ele volta. |
| `dlq` | há mensagens na fila de falhas | ver o motivo no log do worker (`Envio falhou`, `malformada`); corrigida a causa, [reenviar](#reenvio-da-fila-de-falhas). |
| `unrouted` | há eventos em `agendai.unrouted` | um tipo de evento sem fila (versão nova sem consumidor, binding apagado). Corrigir a topologia; as mensagens ficam lá até 7 dias. |
| `broker` | não deu para medir as filas | RabbitMQ fora ou fila apagada (`dc ps rabbitmq`, log do broker). O worker declara as filas de novo ao reconectar. |
| `db` | não deu para medir o outbox | PostgreSQL fora ou sem conexão livre (`dc ps db`, log do worker). |

Ver a fila de espera (`agendai.notifications.email.wait`) com mensagens **não** é alerta: é o normal com o provedor
de e-mail fora (cada e-mail tenta de novo a cada 1 min, por até 3 h).

## Métricas

No worker, só no localhost do container (não sai para a rede):

```bash
dc exec worker wget -qO- http://127.0.0.1:8081/actuator/metrics/agendai.outbox.pending
dc exec worker wget -qO- http://127.0.0.1:8081/actuator/metrics/agendai.outbox.oldest.age
dc exec worker wget -qO- "http://127.0.0.1:8081/actuator/metrics/agendai.queue.messages?tag=queue:agendai.notifications.email.dlq"
```

`-1` = não deu para medir (antes da primeira passada, ou broker fora). Um Prometheus/painel entra com a nuvem (fase 5).

## Reenvio da fila de falhas

Comando avulso (papel `redrive`, com o ambiente e o usuário do RabbitMQ do worker): devolve até `AGENDAI_REDRIVE_MAX`
e-mails (padrão 1000) para a fila deles, com as tentativas zeradas, e sai. Seguro de repetir: um e-mail que já tinha
saído não sai de novo (o worker guarda os ids processados por 14 dias), e o que falhar de novo volta para a fila de
falhas. **Descarta** (tira sem reenviar) o que foi publicado há mais de 7 dias — um aviso tão velho já não vale, e
reenviar esticaria o tempo em que o e-mail e o link pessoal ficam no broker — e o que já foi reenviado 3 vezes.

Os reenviados entram no fim da fila, na frente dos e-mails novos que chegarem depois: com o provedor lento ou num
horário de pico, reenvie aos poucos (`AGENDAI_REDRIVE_MAX=100`) para não atrasar os avisos novos nem bater no limite
de envio do provedor.

```bash
dc run --rm --no-deps -e SPRING_PROFILES_ACTIVE=prod,redrive -e AGENDAI_REDRIVE_MAX=100 worker
# log: "Reenvio da fila de falhas: N e-mail(s) devolvido(s)"
```

Mensagem malformada (sem id, JSON quebrado) não tem conserto: volta para a fila de falhas, marcada com
`x-agendai-redriven`, e no terceiro reenvio é descartada.

## Limpeza

O worker (`EventsCleanup`, de hora em hora, uma réplica por vez pela trava `ClusterLock`) apaga do banco os eventos
publicados há mais de 7 dias (o conteúdo já tinha saído na publicação) e os ids processados há mais de 14 dias. Os
pendentes nunca: esperam o broker voltar. Lotes de 5000, até 20 por passada; se todos vierem cheios, o log avisa
`Limpeza dos eventos não acompanhou` — suba `AGENDAI_CLEANUP_BATCH` ou rode mais vezes (`AGENDAI_CLEANUP_EVERY`).

O worker também limpa as contas (`AccountsCleanup`, de hora em hora, uma réplica por vez; função `accounts_cleanup`,
V25, com os prazos no banco): refresh tokens vencidos há 7 dias e sessões encerradas (ou sem token) há 7 dias; links
de conta vencidos há 1 dia; contas nunca confirmadas com mais de 7 dias e sem link valendo; a escada do bloqueio de
login de quem não se bloqueia há 30 dias. E os convites terminados há 30 dias (`InvitesCleanup`, a cada 6 h, função
`invites_purge`). Lotes de 1000 por tipo, até 20 por passada; o log diz só contagens; se todos vierem cheios, avisa
`Limpeza das contas não acompanhou` (ou `dos convites`) — rode mais vezes (`AGENDAI_ACCOUNTS_EVERY`,
`AGENDAI_INVITES_EVERY`).

**Atualização para a versão das sessões por aparelho (V25):** pare a API antes de migrar (`dc stop api` e depois o
`up -d` de sempre): uma API antiga de pé depois da migração grava refresh token sem sessão e o login dela dá erro. Todos
os access tokens emitidos antes caem uma vez; o front renova sozinho pelo refresh, ninguém precisa entrar de novo.

## Lembretes

O worker (`Reminders`, a cada minuto) manda por e-mail o lembrete 24 h e 2 h antes de cada atendimento confirmado,
no fuso do estabelecimento, só para e-mail verificado: o de quem confirmou o código pela página ou, no agendamento
pelo painel, o do cadastro que já confirmou um código no estabelecimento (e-mail só digitado no painel não recebe).
Pela página, não lembra quem confirmou já dentro da janela (acabou de receber a confirmação); nenhum sai para cliente
sem e-mail verificado nem para atendimento que já começou. Os lembretes têm fila própria
(`agendai.notifications.reminders`, um consumidor), separada dos avisos: num pico (hora cheia), ela cresce e drena em
minutos sem atrasar confirmações e cancelamentos; uma falha de envio segue a mesma espera e a mesma fila de falhas dos
e-mails. Worker parado por um tempo: o de 24 h que vencer enquanto isso sai quando ele voltar,
se ainda faltar mais de 6 h (senão, só o de 2 h — evita dois e-mails seguidos); o de 2 h, se o atendimento ainda não
começou. O registro do que foi lembrado some 7 dias depois do atendimento.

Cada lembrete leva o link de descadastro daquele estabelecimento (vale 90 dias; a limpeza dos lembretes leva os
vencidos). Quem se descadastra continua recebendo confirmação e cancelamento. Para conferir se alguém está fora, só
pelo hash do e-mail: `dc exec db psql -U <dono> -c "SELECT created_at FROM reminder_opt_outs WHERE channel = 'email'
AND address_hash = reminder_address_hash('cliente@exemplo.com')"`.

## Usuários do RabbitMQ

Só existe o `agendai_worker` (o `rabbitmq-init` cria, troca a senha a cada `up` e apaga qualquer outro). Para depurar,
use o `rabbitmqctl` de dentro do container do broker — não crie usuário à mão (o próximo `up` o apaga):

```bash
dc exec rabbitmq rabbitmqctl list_queues name messages consumers
```

## E-mail: remetente autenticado (SPF, DKIM, DMARC)

O Agendaí manda e-mail em nome do próprio domínio (`MAIL_FROM`, padrão `nao-responda@agendai.app`) para endereços
digitados por qualquer pessoa (código de confirmação, cadastro, redefinição de senha). Sem autenticação do remetente,
esses e-mails caem no spam e qualquer um forja o nosso domínio. Antes de abrir para uso real, no DNS do domínio do
`MAIL_FROM`:

1. **SPF** — autoriza só o provedor de SMTP a mandar pelo domínio. Registro TXT na raiz (ou no subdomínio do
   remetente), com o `include` que o provedor indicar e `-all` no fim (recusa o resto):
   `v=spf1 include:<spf-do-provedor> -all`. Um único registro SPF por nome; no máximo 10 consultas de DNS.
2. **DKIM** — o provedor assina cada e-mail; publique a chave pública que ele gerar (TXT ou CNAME em
   `<seletor>._domainkey.<domínio>`), de 2048 bits. Troque a chave uma vez por ano (seletor novo, antigo removido
   depois de alguns dias).
3. **DMARC** — diz aos destinatários o que fazer com e-mail que falha no SPF/DKIM alinhados ao domínio do `From`.
   Comece observando, depois endureça:
   - `_dmarc.<domínio>` TXT `v=DMARC1; p=none; rua=mailto:<caixa-de-relatórios>` por 2 a 4 semanas, lendo os
     relatórios (confira que só o provedor aparece como origem legítima). Alinhamento relaxado (o padrão): o
     Return-Path do provedor costuma ficar num subdomínio de bounce, e com `aspf=s` o SPF nunca alinharia — só use o
     estrito se configurar no provedor um MAIL FROM (Return-Path) no próprio domínio e o DKIM com `d=` igual ao do
     `From`;
   - depois `p=quarantine`, e por fim `p=reject`.
4. Confira com o próprio provedor e com um teste externo (cabeçalho `Authentication-Results` de um e-mail recebido:
   `dkim=pass` e `dmarc=pass`; `spf=pass` vale para o domínio do Return-Path).

Do lado da aplicação (3.5c): o `MAIL_FROM` precisa ser do domínio autenticado (o provedor recusa ou o DMARC reprova
se não for); nomes com link ou e-mail são recusados (`@NoLinks`) e cada caixa (variações como `ana+x@` contam juntas) recebe no
máximo 5 códigos por hora e 10 por dia da página pública (`MailDestinationLimit`), mais os limites do cadastro e do
"esqueci a senha". Cada recusa por esse limite deixa no log a linha `Limite de e-mails por destino atingido na página
pública` (sem endereço). Se aparecer abuso (relatório DMARC com volume estranho, reclamação do provedor, muitas dessas
linhas): os limites por destino são fixos no código (mudar exige versão nova); o que dá para ajustar na hora é o
limite por origem da página pública (`PUBLIC_RATE_LIMIT_PER_MINUTE`, `PUBLIC_RATE_LIMIT_PER_BUSINESS_MINUTE`), que
segura um robô concentrado, não um distribuído.

## Exportações (3.5g2a)

O dono exporta o estabelecimento inteiro e cada conta exporta a própria (JSON, até 20.000 clientes e 20.000
agendamentos, montado na memória da API — uns 10–15 MB no teto). Limite por IP: `EXPORT_RATE_LIMIT_PER_MINUTE`
(padrão 10), separado do login. Cada exportação fica no log de auditoria (`tenant.exported`, `account.exported`).

## Encerramento de estabelecimento (3.5g2b)

O dono pede o encerramento (com a senha); 30 dias depois, o worker (`ClosedTenantsPurge`, `agendai.closing.every`,
padrão de hora em hora, até 100 por passada) apaga tudo do estabelecimento. Para conferir os que estão na fila:
`SELECT id, closing_at FROM tenants WHERE closing_at IS NOT NULL ORDER BY closing_at` (como dono das tabelas). Cada
apagamento deixa a linha `tenant.purged` (alvo = id) no log de auditoria; os links ficam em `retired_slugs`. Cópias de
segurança antigas ainda têm os dados até vencerem.

Conta excluída (3.5g2c) é apagada na hora, sem carência; no log fica `account.deleted` com o id (ator nulo). Um
estabelecimento em encerramento pode ficar sem dono (o único dono excluiu a conta; os profissionais seguem na equipe):
segue fora do ar e é apagado na data, com `tenant.purged` de ator nulo. Excluir a conta e a purga travam
estabelecimentos em ordens diferentes: um ciclo raro é desfeito pelo PostgreSQL (a exclusão responde 503 e a pessoa
tenta de novo; a purga repete na passada seguinte).

## Cópias de segurança (ADR-019)

O serviço `backup` do compose de produção copia o banco a cada `BACKUP_EVERY_SECONDS` (padrão 6 h; falhou, tenta de
novo em 1 min, dobrando) para o volume `backups`: `agendai-AAAAMMDDTHHMMSSZ.dump.age`, cifrado com a chave pública do
age (`BACKUP_AGE_RECIPIENT`), com o `.sha256` ao lado, por `BACKUP_KEEP_DAYS` (padrão 14). Ocupa cerca de 60 vezes
o tamanho de uma cópia (4 por dia × 15 dias): olhe o disco. O CI faz uma cópia, a restaura e sobe a pilha sobre ela em
todo PR (`deploy/backup/test-restore.sh`).

Nos comandos abaixo, `dc` é `docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env.prod`, e as
variáveis vêm de `set -a; . deploy/.env.prod; set +a`.

**Antes de subir a primeira vez** (na SUA máquina, nunca no servidor):

```bash
age-keygen -o agendai-backup.key        # imprime a chave pública (age1...): vai para BACKUP_AGE_RECIPIENT
```

Guarde `agendai-backup.key` (a chave privada) **e uma cópia do `.env.prod`** (a cópia do banco traz os nomes dos
usuários; restaurar com outros nomes falha) em dois lugares seguros e longe do servidor (cofre de senhas + mídia
offline). Sem a chave as cópias não abrem; no servidor, quem o invadir as abre. Ponha `DATABASE_BACKUP_USERNAME` e
`DATABASE_BACKUP_PASSWORD` no `.env.prod` e, num banco que já existe, rode o db-init de novo (README) — o
`03-backup-role.sh` cria o usuário só de leitura.

**No dia a dia:**

- O healthcheck fica `unhealthy` se a cópia mais nova passar de 2 intervalos: `dc ps backup` e `dc logs backup` (cada
  cópia loga "cópia de segurança pronta" ou "FALHOU").
- Cópia agora (antes de um deploy arriscado): `dc exec backup backup.sh once`.
- **Tire as cópias da máquina** (a perda do disco leva o volume junto), por exemplo todo dia:
  `dc run --rm --no-deps -v /destino:/out --entrypoint sh backup -c 'cp -n /backups/agendai-* /out/'` (o `/destino`
  gravável pelo uid 70) e depois `rsync`/`rclone` para outro provedor, com retenção própria lá (ex.: 90 dias).
  Cifradas, podem ir para um armazenamento qualquer. Guarde os `.sha256` junto: quem invadir o servidor tem a chave
  pública e pode **forjar** uma cópia (o age não diz quem cifrou), e restaurar é feito como superusuário — depois de
  um incidente, restaure uma cópia de antes dele, conferida pelo sha256 guardado fora.

**Restaurar** (perda ou estrago do banco; ensaie antes de precisar — é o que o CI faz):

1. Pare quem escreve: `dc stop web api worker backup`. Numa máquina nova: `.env.prod` guardado, `dc up -d --wait db`
   (o db-init cria papéis, extensões e o usuário das cópias).
2. Restaure num banco ao lado (numa transação só: ou tudo, ou nada). A chave privada entra pela entrada padrão e
   nunca fica no disco do servidor:

   ```bash
   dc exec -T db psql -U "$DATABASE_ADMIN_USERNAME" -d postgres -c 'CREATE DATABASE agendai_restaurado'
   dc run --rm --no-deps -T -e PGUSER="$DATABASE_ADMIN_USERNAME" -e PGPASSWORD="$DATABASE_ADMIN_PASSWORD" \
     backup restore /backups/agendai-AAAAMMDDTHHMMSSZ.dump.age agendai_restaurado < agendai-backup.key
   ```

   Cópia vinda de fora do volume: confira o sha256 e monte-a legível pelo uid 70
   (`-v /caminho/arquivo.dump.age:/r.dump.age:ro`, use `/r.dump.age`).
3. Troque os bancos (o antigo some: na dúvida, renomeie-o em vez de apagar):

   ```bash
   dc exec -T db psql -U "$DATABASE_ADMIN_USERNAME" -d postgres \
     -c "DROP DATABASE $DATABASE_NAME WITH (FORCE)" -c "ALTER DATABASE agendai_restaurado RENAME TO $DATABASE_NAME"
   ```

4. Rode o db-init de novo (README: permissões do banco, como o CONNECT), confira os papéis (`deploy/check-roles.sql`) e
   suba tudo: `dc up -d --wait`. O `migrate` vê o histórico do Flyway restaurado e aplica só o que for mais novo.

**O que volta no tempo:** tudo o que foi gravado depois da cópia (até 6 h) some — agendamentos feitos nesse intervalo
não existem mais: avise os estabelecimentos. E-mails podem sair **em dobro**: os eventos que ainda não tinham sido
publicados na hora da cópia são publicados de novo, e o registro de lembretes enviados também volta. As mensagens que
estavam no RabbitMQ apontam para linhas que não existem mais e acabam na fila de falhas: antes de subir o worker, dá
para esvaziar as filas (`dc exec rabbitmq rabbitmqctl purge_queue <fila>`).

## Auditoria

O log de ações sensíveis (`audit_log`, 3.5f) guarda só ids, o código da ação e a rede truncada; o dono de cada
estabelecimento vê as 100 mais recentes pela API. O worker apaga o que passou de 180 dias a cada 6 h
(`agendai.audit.every`), uma instância por vez; a passada que apagou algo deixa no log `Auditoria: N linhas com mais
de 180 dias apagadas`. Para investigar além do que a API mostra, consulte como dono das tabelas (o login da API não
lê a tabela):

```bash
dc exec -T db psql -U "$DATABASE_MIGRATION_USERNAME" -d agendai -c \
  "SELECT created_at, action, actor_id, target_id, network FROM audit_log WHERE tenant_id = '<id>' ORDER BY created_at DESC LIMIT 50"
```

