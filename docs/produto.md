# Produto

## Problema

Pequenos negócios de serviço agendam por WhatsApp, telefone ou caderno. O dono perde tempo respondendo "tem horário
amanhã?", erra na agenda, marca dois clientes no mesmo horário e perde dinheiro com faltas e cancelamentos de última
hora que deixam a cadeira vazia.

## Pessoas

| Pessoa | O que precisa |
|---|---|
| **Dono** do estabelecimento | Configurar serviços, profissionais e horários; ver a agenda de todos; reduzir faltas; saber a ocupação |
| **Profissional** | Ver a própria agenda do dia e da semana; bloquear horários (folga, almoço); marcar atendimento e falta |
| **Cliente** | Agendar em segundos pelo celular, sem criar conta; ser lembrado; cancelar ou remarcar sem ligar |

## Funcionalidades do MVP

### Conta da equipe

- Cadastro do dono (com o estabelecimento) ou só de profissional (vindo de um convite, sem estabelecimento), entrar,
  sair (só deste aparelho), trocar a senha; **aparelhos conectados** na tela da conta (navegador e sistema, último
  uso): encerrar um aparelho ou todos os outros (3.5h1).
- **Confirmação de e-mail (3.5b):** o cadastro sempre responde "enviamos um e-mail" — também quando o e-mail já tem
  conta (aí o dono recebe um aviso, e nada muda na conta dele). A conta só vale depois de a pessoa abrir o link (24 h)
  e entrar com a senha que escolheu; é na confirmação que o estabelecimento é criado. Antes disso, não entra, não tem
  página pública nem manda e-mail a clientes. Perdeu o e-mail? Cadastre-se de novo (os dados novos valem) ou use "Esqueci a senha", que também
  confirma a conta — nesse caso o estabelecimento é criado na tela inicial, depois de entrar. Login
  recusado mostra sempre a mesma mensagem (senha errada, conta não confirmada ou bloqueada).
- **Esqueci a senha (3.5a):** na tela de entrar, a pessoa informa o e-mail e recebe um link (vale 30 minutos, uma vez
  só) para criar uma senha nova; a tela responde igual com ou sem conta para o e-mail. Redefinir encerra as sessões
  em todos os aparelhos, desbloqueia a conta (bloqueada por tentativas erradas) e manda um aviso por e-mail. Até 3
  e-mails de redefinição por hora para o mesmo endereço.

- **Avisos da conta (3.5d):** e-mail quando a senha é trocada, quando a conta é bloqueada por tentativas erradas e
  quando alguém entra de um aparelho novo (com data, navegador, sistema e a rede aproximada). Errar a senha atual na
  troca de senha conta como tentativa errada.

- **Nome e e-mail (3.5e1):** em "Sua conta", trocar o nome na hora; trocar o e-mail pede a senha atual e só vale
  depois de abrir o link mandado ao endereço novo (24 h). O endereço antigo é avisado do pedido e da troca.

### Estabelecimento (dono)

- Cadastro do estabelecimento: nome, link público (slug), fuso horário, endereço, contato. **Editável pelo dono
  (3.5e2)** na aba "Estabelecimento"; trocar o link mantém o antigo funcionando (até 3 trocas) — os e-mails já
  mandados continuam valendo e ninguém mais pode usar o endereço antigo. Mudar o fuso não move o expediente (que é em
  hora local) nem os agendamentos já feitos (guardados em UTC). Telefone e endereço aparecem na página pública.
- **Exportar tudo** (dono, tela do estabelecimento): um JSON com o cadastro, a política, os serviços, a equipe com o
  expediente, os clientes e os agendamentos (até 20.000 de cada, os mais recentes). Na tela da conta, qualquer pessoa
  exporta os dados da própria conta.
- **Encerrar o estabelecimento** (dono, com a senha): a página de agendamento sai do ar na hora e o painel para de
  aceitar agendamento novo; depois de 30 dias tudo é apagado (equipe, serviços, agenda, clientes, agendamentos). Até lá,
  qualquer dono desiste, e todos recebem e-mail nos dois casos. Antes, é preciso cancelar os agendamentos por acontecer
  (os clientes são avisados). O link do estabelecimento nunca volta a ser usado por outro. A conta do dono fica. Enquanto o
  encerramento corre, o dono não cria outro estabelecimento (ADR-018).
- **Excluir a conta** (tela da conta, com a senha): apaga a conta e tira a pessoa de todas as equipes; os agendamentos
  que ela atendeu ficam com os estabelecimentos (o profissional fica sem conta vinculada) e os convites que ela
  mandou deixam de valer. Quem é a única dona de um
  estabelecimento precisa antes torná-lo de outra pessoa ou pedir o encerramento dele (aí pode excluir a conta sem
  esperar os 30 dias; o estabelecimento segue fora do ar, sem dono, até ser apagado). Um e-mail confirma a exclusão.
- **Serviços:** nome, duração (múltiplos de 5 min), preço, intervalo de preparo após o atendimento, ativo/inativo.
- **Profissionais:** quem faz quais serviços; convite por link de uso único (72 h) para entrar na equipe: quem aceita,
  com a própria conta, vira profissional do estabelecimento vinculado àquele profissional. O profissional da equipe vê
  e mexe só na própria agenda (agendamentos, status, folgas e almoço); expediente, catálogo, feriados e convites são do
  dono, que também tira da equipe quem saiu (o profissional e os agendamentos ficam; o acesso, não). Qualquer um sai
  sozinho da equipe ("Sua participação", na tela da equipe). **Mais de um dono:** o dono torna dona a conta de um
  profissional da equipe; para passar o negócio adiante, torna o outro dono e depois sai ou deixa de ser dono
  (continua como profissional). O estabelecimento sempre tem pelo menos um dono (o último não sai nem deixa de ser
  dono), e um dono não tira nem rebaixa o outro. Limitação: a lista da equipe só marca como dono quem está vinculado
  a um profissional (um dono sem agenda própria não aparece nela). Quem não tem conta cria uma pelo
  cadastro a partir do convite **sem cadastrar negócio** (3.5g3): a conta nasce só para a equipe, e depois de confirmar
  o e-mail a tela segue para o convite se estiver na mesma aba; senão, é abrir de novo o link do convite. Se um dia quiser o próprio estabelecimento, cria no início.
- Limites por estabelecimento: até 100 serviços e 50 profissionais (cobre com folga o público-alvo; evita listas sem
  limite).
- **Expediente:** horários por dia da semana e por profissional (mais de uma faixa no dia = pausa, ex.: almoço; até
  28 faixas na semana); feriados (o estabelecimento inteiro) e bloqueios pontuais de um profissional, de até 92 dias
  cada e até 200 ainda por acontecer.
- **Horários livres:** começam de 15 em 15 minutos a partir do início de cada faixa; atendimento + preparo precisam
  caber inteiros na faixa e não encostar em bloqueio; hoje, só daqui para frente; consulta de hoje até 180 dias à
  frente. Serviço ou profissional inativo não tem horário.
- **Política:** antecedência mínima para agendar, até quantas horas antes o cliente pode cancelar sozinho, quantos
  dias à frente a agenda abre.

Nomes (do estabelecimento, serviços, profissionais e clientes) não aceitam endereço de site nem de e-mail (3.5c):
eles aparecem nos e-mails que o Agendaí manda.

**Agendamento manual (painel):** qualquer pessoa da equipe escolhe um horário livre e informa nome, telefone (com DDD)
e, se quiser, e-mail e observação; o mesmo telefone é o mesmo cliente. Precisa caber no expediente, fora dos
bloqueios, de hoje (a partir de agora) até 180 dias; horário que não existe ou se repete na troca de horário de verão
é recusado. Telefone já cadastrado com outro nome é recusado (confira o número ou use o nome do cadastro). Na agenda do dia ou da semana: atendido e falta só depois do
início; cancelar libera o horário; status finais não mudam.

**Critérios de aceite:** horários livres respeitam expediente, bloqueios, duração + preparo e agendamentos
existentes; mudar o expediente não apaga agendamentos já feitos (eles aparecem como "fora do expediente" para
decisão do dono).

### Agendamento público (cliente)

- Página pública `agendai.app/{slug}`: serviço → profissional (ou "qualquer um") → dia → horário.
- **Reserva temporária:** ao escolher o horário, ele fica segurado por 5 minutos enquanto o cliente preenche nome,
  telefone e e-mail (no máximo 3 reservas abertas por origem).
- **Confirmação por código** de 6 dígitos no e-mail (impede agendamento falso em nome de outra pessoa e spam): até lá o
  agendamento fica "aguardando o código" na agenda do dono e segura o horário por 10 minutos; código errado 5 vezes
  ou prazo vencido liberam o horário.
- Link pessoal (de uso restrito, sem login) para **cancelar ou remarcar**, dentro da política: vai no e-mail de
  confirmação e aparece na tela; vale até o fim do atendimento; remarcar mantém o serviço (outro horário ou
  profissional) e o mesmo link.
- **Política** (o dono define; o painel não segue): antecedência mínima para agendar pela página (padrão 60 min),
  até quantas horas antes o cliente cancela ou remarca sozinho (padrão 24 h) e quantos dias à frente a agenda abre
  (padrão 60, no máximo 180).

**Critérios de aceite:** nunca dois agendamentos sobrepostos para o mesmo profissional, nem sob concorrência; reserva
temporária expirada libera o horário sozinha; o cliente nunca vê dados de outros clientes.

### Agenda (dono e profissionais)

- Visão do dia e da semana, por profissional; criar agendamento manual (cliente que ligou).
- Marcar atendido, falta (no-show) ou cancelado pelo estabelecimento (com aviso ao cliente).

### Notificações

- Confirmação do agendamento, lembrete 24 h e 2 h antes, cancelamento e remarcação.
- Canal inicial: e-mail. WhatsApp (API oficial) como canal adicional numa fase posterior.
- O cliente pode descadastrar os lembretes de um estabelecimento pelo link de cada lembrete (e desfazer); os avisos
  do próprio agendamento — confirmação, cancelamento — são sempre enviados.

### Lista de espera

- Horário ocupado → o cliente entra na fila daquele dia/profissional/serviço.
- Cancelamento → a vaga é oferecida ao primeiro da fila por tempo limitado (ex.: 15 min); se ele não aceitar, passa ao
  próximo.

### Painel

- Ocupação da agenda, cancelamentos, faltas, serviços mais procurados, no período.

## Fora do MVP

Pagamento antecipado/sinal, app mobile nativo, múltiplas unidades por estabelecimento, avaliações, programa de
fidelidade, integração com Google Agenda. Ficam para depois e entram no roadmap só com decisão registrada.

## Métricas de sucesso do produto

- Tempo para o cliente concluir um agendamento (meta: < 60 s).
- Taxa de faltas antes × depois dos lembretes.
- Vagas de cancelamento preenchidas pela lista de espera.
