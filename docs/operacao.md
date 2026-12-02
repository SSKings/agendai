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
