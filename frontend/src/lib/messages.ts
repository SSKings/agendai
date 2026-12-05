// Mensagens da API (inglês, estáveis) → português. Mensagem desconhecida vira texto genérico: nada técnico na tela.

const MESSAGES: Record<string, string> = {
  'Invalid email or password':
    'E-mail ou senha incorretos. Acabou de se cadastrar? Confirme pelo link do e-mail. Muitas tentativas erradas bloqueiam a conta por um tempo: "Esqueci a senha" desbloqueia na hora.',
  'Too many failed attempts. Try again later':
    'Muitas tentativas erradas: a conta foi bloqueada por um tempo. Use "Esqueci a senha" para desbloquear agora.',
  'Too many requests': 'Muitas tentativas seguidas. Aguarde um minuto.',
  'Too many emails to this address': 'Já enviamos muitos códigos para este e-mail. Tente de novo mais tarde ou use outro endereço.',
  'New email must be different from the current one': 'O e-mail novo precisa ser diferente do atual.',
  'Link already in use': 'Esse link já é usado por outro estabelecimento. Escolha outro.',
  'Link change limit reached': 'Limite de trocas de link atingido (até 3 links antigos guardados).',
  'Unknown time zone': 'Fuso horário desconhecido. Use, por exemplo, America/Sao_Paulo.',
  'Already owns a business': 'Você já tem um estabelecimento.',
  'Password does not match the signup': 'A senha não confere com a escolhida no cadastro.',
  'Password is too common. Choose a less predictable one': 'Senha muito comum. Escolha uma menos previsível.',
  'Password must not contain your name, your email or the app name':
    'A senha não pode conter seu nome, seu e-mail ou o nome do app.',
  'Invalid password': 'Senha atual incorreta.',
  'New password must be different from the current one': 'A nova senha precisa ser diferente da atual.',
  'Authentication required': 'Sua sessão terminou. Entre de novo.',
  'Invalid session': 'Sua sessão terminou. Entre de novo.',
  'Validation failed': 'Confira os campos.',
  'Tenant not found': 'Estabelecimento não encontrado.',
  'Session not found': 'Sessão não encontrada. Recarregue a página.',
  'Business not found': 'Estabelecimento não encontrado. Confira o link.',
  'Too many holds': 'Você já tem horários reservados agora. Conclua um deles ou espere 5 minutos.',
  'Hold expired': 'A reserva do horário venceu (5 minutos). Escolha o horário de novo.',
  'Invalid code': 'Código incorreto. Confira o e-mail e tente de novo.',
  'Booking expired': 'O prazo para confirmar acabou e o horário foi liberado. Escolha de novo.',
  'Too many attempts': 'Muitas tentativas erradas: o horário foi liberado. Escolha de novo.',
  'Email unavailable, try again': 'Não conseguimos enviar o e-mail agora. Tente de novo em instantes.',
  'Link not found': 'Link inválido ou vencido. Use o link do lembrete mais recente.',
  'Too late to change': 'O prazo para cancelar ou remarcar por aqui acabou. Fale com o estabelecimento.',
  'Reschedule keeps the service': 'Para trocar de serviço, cancele e agende de novo.',
  'Customer has upcoming bookings': 'Este cliente tem agendamento por acontecer: cancele antes de apagar os dados.',
  'Customer not found': 'Cliente não encontrado.',
  'Reschedule limit reached': 'Este agendamento já foi remarcado o máximo de vezes. Fale com o estabelecimento.',
  'Too many pending bookings, try again later': 'Muitos agendamentos aguardando confirmação agora. Tente de novo em alguns minutos.',
  'Request body too large': 'Os dados enviados são grandes demais.',
  'Only owners can do this': 'Só o dono do estabelecimento pode fazer isso.',
  'Service not found': 'Serviço não encontrado.',
  'Service name already in use': 'Já existe um serviço com esse nome.',
  'Service limit reached': 'Limite de serviços atingido.',
  'Professional not found': 'Profissional não encontrado.',
  'Professional name already in use': 'Já existe um profissional com esse nome.',
  'Professional limit reached': 'Limite de profissionais atingido.',
  'Unknown service': 'Algum serviço escolhido não existe mais. Recarregue a página.',
  'Durations must be multiples of 5 minutes': 'Duração e intervalo vão de 5 em 5 minutos.',
  'End must be after start': 'O fim precisa ser depois do início.',
  'Overlapping working hours': 'Há faixas sobrepostas no mesmo dia.',
  'Times must be multiples of 5 minutes': 'Os horários vão de 5 em 5 minutos.',
  'Time off not found': 'Bloqueio não encontrado. Recarregue a página.',
  'Time off already ended': 'Esse período já terminou.',
  'Time off longer than 92 days': 'Um bloqueio pode durar no máximo 92 dias.',
  'Time off limit reached': 'Limite de bloqueios futuros atingido.',
  'Date out of range': 'Escolha uma data entre hoje e 180 dias à frente.',
  'Professional does not perform this service': 'Esse profissional não faz esse serviço.',
  'Booking not found': 'Agendamento não encontrado. Recarregue a página.',
  'Service or professional inactive': 'O serviço ou o profissional está inativo.',
  'Invalid phone': 'Telefone inválido: informe DDD e número.',
  'Start in the past': 'Esse horário já passou.',
  'Outside working hours': 'Fora do expediente ou num bloqueio do profissional.',
  'Time slot not available': 'Esse horário acabou de ser ocupado. Escolha outro.',
  'Invalid status change': 'Esse agendamento já foi finalizado.',
  'Booking has not started': 'Só dá para marcar atendido ou falta depois do horário de início.',
  'Booking limit reached': 'Limite de agendamentos do dia atingido. Tente mais tarde.',
  'Phone registered with another name': 'Esse telefone já está cadastrado com outro nome. Confira o número ou use o nome do cadastro.',
  'Time does not exist or repeats on this day': 'Esse horário não existe ou se repete nesse dia (horário de verão).',
  'Busy, try again': 'O sistema está ocupado agora. Tente de novo em instantes.',
  'Only your own agenda': 'Você só pode mexer na sua própria agenda.',
  'Professional already has an account': 'Esse profissional já tem conta vinculada.',
  'Invalid or expired invite': 'Convite inválido, já usado ou vencido. Peça um novo ao dono do estabelecimento.',
  'Already a member of this business': 'Você já faz parte deste estabelecimento.',
  'Professional is inactive': 'Ative o profissional antes de convidar.',
  'Invalid or expired link': 'Link inválido, já usado ou vencido. Peça outro: em "Esqueci a senha" (redefinir) ou cadastrando-se de novo (confirmar).',
  'Professional has no linked account': 'Esse profissional não tem conta vinculada.',
  'Account is the only owner of a business': 'Você é o único dono de um estabelecimento: torne outra pessoa da equipe dono ou peça o encerramento dele antes de excluir a conta.',
  'Business is closing': 'O estabelecimento está em encerramento: nada de agendamento novo. Um dono pode desistir na tela "Estabelecimento".',
  'Business has upcoming bookings': 'Há agendamentos por acontecer (confirmados, ou aguardando o código do cliente): cancele os confirmados (os clientes são avisados), espere os pendentes vencerem e peça o encerramento de novo.',
  'Business needs another owner first': 'O estabelecimento precisa de outro dono antes: torne alguém da equipe dono primeiro.',
  'Account is an owner of this business': 'Essa conta é dona do estabelecimento: só ela pode sair ou deixar de ser dona.',
}

export const GENERIC_ERROR = 'Algo deu errado. Tente de novo.'
export const NO_LINKS = 'Nomes não podem ter endereço de site nem de e-mail (ex.: "exemplo.com", "www", "@").'
export const OFFLINE = 'Sem conexão com o servidor. Confira a internet e tente de novo.'

export function translate(message: string | undefined): string {
  return (message && MESSAGES[message]) || GENERIC_ERROR
}

/** Mesma regra do backend (AuthDtos.PASSWORD_POLICY): 8 a 72 caracteres, com letras e números. */
export const PASSWORD_RULE = /^(?=.*\p{L})(?=.*\d).{8,72}$/u
export const PASSWORD_HINT = 'De 8 a 72 caracteres, com letras e números. Evite senhas comuns e seu nome.'
