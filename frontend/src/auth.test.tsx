import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { renderApp } from './test/render'
import { ME, NO_SESSION, USER, mockApi, session } from './test/mockApi'
import { getAccessToken } from './api/client'
import { render } from '@testing-library/react'
import { useAuth } from './auth/AuthContext'
import type { Me } from './api/types'

const logged = (extra: Record<string, unknown> = {}) => ({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': ME, ...extra })

describe('sessão ao abrir o app', () => {
  it('com cookie de refresh válido: entra direto, sem pedir senha, e mostra os estabelecimentos', async () => {
    const m = mockApi(logged())
    renderApp('/')
    expect(screen.getByText('Carregando…')).toBeInTheDocument()
    expect(await screen.findByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
    const cards = screen.getAllByRole('listitem')
    expect(within(cards[0]).getByText('Barbearia da Ana')).toBeInTheDocument()
    expect(within(cards[0]).getByText('Página pública: /agendar/barbearia-da-ana')).toBeInTheDocument()
    expect(within(cards[0]).getByText('Dono')).toBeInTheDocument()
    expect(within(cards[1]).getByText('Profissional')).toBeInTheDocument()
    expect(m.last('GET', '/api/me')!.headers.Authorization).toBe('Bearer tok')
  })

  it('sem sessão: área logada manda para Entrar', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/conta')
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('sem conexão ao abrir: tela de entrar (não fica carregando para sempre)', async () => {
    mockApi({})
    globalThis.fetch = (() => Promise.reject(new TypeError('offline'))) as typeof fetch
    renderApp('/')
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('sessão renovada mas /api/me falha: volta para Entrar', async () => {
    mockApi({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': [500, undefined] })
    renderApp('/')
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
    expect(getAccessToken()).toBeNull()
  })

  it.each(['/entrar', '/cadastro'])('logado, %s leva para o início', async (path) => {
    mockApi(logged())
    renderApp(path)
    expect(await screen.findByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
  })

  it('rota desconhecida vai para o início', async () => {
    mockApi(logged())
    renderApp('/qualquer/coisa')
    expect(await screen.findByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
  })

  it('sessão encerrada em outro aparelho: a próxima chamada recusada leva para Entrar', async () => {
    let refreshes = 0
    mockApi({
      'POST /api/auth/refresh': () => (refreshes++ === 0 ? session('tok') : NO_SESSION),
      'GET /api/me': ME,
      'PUT /api/me/password': [401, { status: 401, message: 'Authentication required' }],
    })
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('Senha atual'), 'Antiga123')
    await userEvent.type(screen.getByLabelText('Nova senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Trocar senha' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('useAuth fora do provedor é erro de programação, com mensagem clara', () => {
    function Bad() {
      useAuth()
      return null
    }
    const err = console.error
    console.error = () => {}
    try {
      expect(() => render(<Bad />)).toThrow('useAuth fora do AuthProvider')
    } finally {
      console.error = err
    }
  })
})

describe('entrar', () => {
  it('e-mail e senha certos: entra; o e-mail vai sem espaços; nada de token no armazenamento', async () => {
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/login': session('tok'), 'GET /api/me': ME })
    renderApp('/entrar')
    await userEvent.type(await screen.findByLabelText('E-mail'), '  ana@teste.com')
    await userEvent.type(screen.getByLabelText('Senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }))
    expect(await screen.findByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/login')!.body).toEqual({ email: 'ana@teste.com', password: 'Cadeira-Azul-77' })
    expect(localStorage.length).toBe(0)
  })

  it('senha errada: mensagem traduzida e o botão volta', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/login': [401, { status: 401, message: 'Invalid email or password' }] })
    renderApp('/entrar')
    await userEvent.type(await screen.findByLabelText('E-mail'), 'ana@teste.com')
    await userEvent.type(screen.getByLabelText('Senha'), 'errada123')
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('E-mail ou senha incorretos.')
    expect(screen.getByRole('button', { name: 'Entrar' })).toBeEnabled()
  })

  it('erro inesperado (não da API): mensagem padrão do formulário', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/login': session('tok'), 'GET /api/me': ME })
    renderApp('/entrar')
    await screen.findByLabelText('E-mail')
    globalThis.fetch = (() => Promise.resolve({ status: 200, ok: true, json: () => Promise.reject(new Error('x')) })) as unknown as typeof fetch
    await userEvent.type(screen.getByLabelText('E-mail'), 'ana@teste.com')
    await userEvent.type(screen.getByLabelText('Senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Não foi possível entrar.')
  })

  it('link para o cadastro', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/entrar')
    await userEvent.click(await screen.findByRole('link', { name: 'Cadastre seu negócio' }))
    expect(screen.getByRole('heading', { name: 'Cadastre seu negócio' })).toBeInTheDocument()
  })
})

describe('cadastro', () => {
  async function fill(password: string) {
    await userEvent.type(await screen.findByLabelText('Seu nome'), ' Ana Souza ')
    await userEvent.type(screen.getByLabelText('Nome do negócio'), ' Barbearia da Ana ')
    await userEvent.type(screen.getByLabelText('E-mail'), ' ana@teste.com ')
    await userEvent.type(screen.getByLabelText('Senha'), password)
    await userEvent.click(screen.getByRole('button', { name: 'Criar conta' }))
  }

  it('envia o cadastro (sem espaços nas pontas) e pede para confirmar pelo e-mail, sem entrar', async () => {
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/register': [202] })
    renderApp('/cadastro')
    await fill('Cadeira-Azul-77')
    expect(await screen.findByRole('heading', { name: 'Confira seu e-mail' })).toBeInTheDocument()
    expect(screen.getByText(/Enviamos um link para ana@teste.com/)).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/register')!.body).toEqual({
      name: 'Ana Souza', businessName: 'Barbearia da Ana', email: 'ana@teste.com', password: 'Cadeira-Azul-77',
    })
    expect(m.count('GET', '/api/me')).toBe(0)
    await userEvent.click(screen.getByRole('link', { name: 'Voltar para entrar' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('senha fora da regra: avisa antes de enviar', async () => {
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/cadastro')
    expect(await screen.findByLabelText('Senha')).toHaveAccessibleDescription(/De 8 a 72 caracteres/)
    await fill('semnumero')
    expect(await screen.findByRole('alert')).toHaveTextContent('Senha fraca. De 8 a 72 caracteres')
    expect(m.count('POST', '/api/auth/register')).toBe(0)
  })

  it('erro da API: mensagem traduzida', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/register': [400, { status: 400, message: 'Password is too common. Choose a less predictable one' }] })
    renderApp('/cadastro')
    await fill('Cadeira-Azul-77')
    expect(await screen.findByRole('alert')).toHaveTextContent('Senha muito comum.')
  })

  it('link para entrar', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/cadastro')
    await userEvent.click(await screen.findByRole('link', { name: 'Entrar' }))
    expect(screen.getByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })
})

describe('área logada', () => {
  it('sair: avisa a API (revoga as sessões) e volta para Entrar', async () => {
    const m = mockApi(logged({ 'POST /api/auth/logout': [204] }))
    renderApp('/')
    await userEvent.click(await screen.findByRole('button', { name: 'Sair' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/logout')!.headers.Authorization).toBe('Bearer tok')
    expect(getAccessToken()).toBeNull()
  })

  it('sair com a API fora do ar: encerra a sessão local mesmo assim', async () => {
    mockApi(logged({ 'POST /api/auth/logout': [500, undefined] }))
    renderApp('/')
    await userEvent.click(await screen.findByRole('button', { name: 'Sair' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('menu: nome leva à conta; logo volta ao início', async () => {
    mockApi(logged())
    renderApp('/')
    await userEvent.click(await screen.findByRole('link', { name: USER.name }))
    expect(screen.getByRole('heading', { name: 'Sua conta' })).toBeInTheDocument()
    expect(screen.getByText(USER.email)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('link', { name: 'Agendaí' }))
    expect(screen.getByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
  })

  it('trocar senha: usa o novo token devolvido, limpa o formulário e confirma', async () => {
    const m = mockApi(logged({ 'PUT /api/me/password': session('tok2') }))
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('Senha atual'), 'Antiga123')
    await userEvent.type(screen.getByLabelText('Nova senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Trocar senha' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Senha trocada')
    expect(m.last('PUT', '/api/me/password')!.body).toEqual({ currentPassword: 'Antiga123', newPassword: 'Cadeira-Azul-77' })
    expect(getAccessToken()).toBe('tok2')
    expect(screen.getByLabelText('Senha atual')).toHaveValue('')
    expect(screen.getByLabelText('Nova senha')).toHaveValue('')
  })

  it('trocar senha com a conta bloqueada por tentativas erradas: mensagem com o caminho para desbloquear', async () => {
    mockApi(logged({ 'PUT /api/me/password': [429, { status: 429, message: 'Too many failed attempts. Try again later' }] }))
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('Senha atual'), 'Antiga123')
    await userEvent.type(screen.getByLabelText('Nova senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Trocar senha' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Muitas tentativas erradas: a conta foi bloqueada')
  })

  it('trocar senha: nova fora da regra avisa sem enviar; senha atual errada mostra o erro da API', async () => {
    const m = mockApi(logged({ 'PUT /api/me/password': [400, { status: 400, message: 'Invalid password' }] }))
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('Senha atual'), 'Antiga123')
    await userEvent.type(screen.getByLabelText('Nova senha'), 'curta1')
    await userEvent.click(screen.getByRole('button', { name: 'Trocar senha' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Senha fraca.')
    expect(m.count('PUT', '/api/me/password')).toBe(0)
    await userEvent.clear(screen.getByLabelText('Nova senha'))
    await userEvent.type(screen.getByLabelText('Nova senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Trocar senha' }))
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('Senha atual incorreta.'))
    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })
})

describe('confirmar o cadastro pelo link', () => {
  const TOKEN = 'B'.repeat(43)

  it('tira o token da barra de endereço, confirma com a senha do cadastro e entra', async () => {
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/email/confirm': session('tok'), 'GET /api/me': ME })
    renderApp(`/confirmar-email#${TOKEN}`)
    expect(await screen.findByRole('heading', { name: 'Confirmar cadastro' })).toBeInTheDocument()
    expect(screen.getByTestId('location').textContent).toBe('/confirmar-email')
    await userEvent.type(screen.getByLabelText('Senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Confirmar e entrar' }))
    expect(await screen.findByRole('heading', { name: 'Olá, Ana!' })).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/email/confirm')!.body).toEqual({ token: TOKEN, password: 'Cadeira-Azul-77' })
  })

  it('senha diferente da do cadastro: mensagem própria', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/email/confirm': [400, { status: 400, message: 'Password does not match the signup' }] })
    renderApp(`/confirmar-email#${TOKEN}`)
    await userEvent.type(await screen.findByLabelText('Senha'), 'Outra-123')
    await userEvent.click(screen.getByRole('button', { name: 'Confirmar e entrar' }))
    expect(await screen.findByText('A senha não confere com a escolhida no cadastro.')).toBeInTheDocument()
  })

  it('sem token: avisa e oferece cadastrar de novo', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/confirmar-email')
    expect(await screen.findByText(/Link incompleto/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('link', { name: 'cadastre-se de novo' }))
    expect(await screen.findByRole('heading', { name: 'Cadastre seu negócio' })).toBeInTheDocument()
  })
})

describe('conta sem estabelecimento', () => {
  const EMPTY: Me = { ...ME, tenants: [] }

  it('oferece criar o estabelecimento e mostra a lista depois', async () => {
    let me: Me = EMPTY
    const m = mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': () => me,
      'POST /api/tenants': () => ((me = ME), [201, ME.tenants[0]]),
    })
    renderApp('/')
    await userEvent.type(await screen.findByLabelText('Nome do negócio'), ' Barbearia da Ana ')
    await userEvent.click(screen.getByRole('button', { name: 'Criar' }))
    expect(await screen.findByText('Seus estabelecimentos:')).toBeInTheDocument()
    expect(m.last('POST', '/api/tenants')!.body).toEqual({ businessName: 'Barbearia da Ana' })
  })

  it('erro da API aparece traduzido', async () => {
    mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': EMPTY,
      'POST /api/tenants': [409, { status: 409, message: 'Already owns a business' }],
    })
    renderApp('/')
    await userEvent.type(await screen.findByLabelText('Nome do negócio'), 'Outra')
    await userEvent.click(screen.getByRole('button', { name: 'Criar' }))
    expect(await screen.findByText('Você já tem um estabelecimento.')).toBeInTheDocument()
  })
})

it('link de confirmação vencido: mensagem traduzida', async () => {
  mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/email/confirm': [400, { status: 400, message: 'Invalid or expired link' }] })
  renderApp(`/confirmar-email#${'C'.repeat(43)}`)
  await userEvent.type(await screen.findByLabelText('Senha'), 'Cadeira-Azul-77')
  await userEvent.click(screen.getByRole('button', { name: 'Confirmar e entrar' }))
  expect(await screen.findByText(/Link inválido, já usado ou vencido/)).toBeInTheDocument()
})

describe('conta: nome e e-mail', () => {
  const logged = (extra: Record<string, unknown> = {}) => ({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': ME, ...extra })

  it('troca o nome (sem espaços nas pontas) e confirma', async () => {
    const m = mockApi(logged({ 'PUT /api/me/name': { ...USER, name: 'Ana Lima' } }))
    renderApp('/conta')
    const field = await screen.findByLabelText('Nome')
    await userEvent.clear(field)
    await userEvent.type(field, ' Ana Lima ')
    await userEvent.click(screen.getByRole('button', { name: 'Salvar nome' }))
    expect(await screen.findByText('Nome atualizado.')).toBeInTheDocument()
    expect(m.last('PUT', '/api/me/name')!.body).toEqual({ name: 'Ana Lima' })
  })

  it('erro ao trocar o nome aparece traduzido', async () => {
    mockApi(logged({ 'PUT /api/me/name': [400, { status: 400, message: 'Validation failed', errors: ['name: must not contain links or email addresses'] }] }))
    renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Salvar nome' }))
    expect(await screen.findByText(/Nomes não podem ter endereço de site/)).toBeInTheDocument()
  })

  it('pede a troca do e-mail com a senha e avisa que o link foi para o endereço novo', async () => {
    const m = mockApi(logged({ 'POST /api/me/email': [202] }))
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('E-mail novo'), ' nova@teste.com ')
    await userEvent.type(screen.getByLabelText('Senha atual (para confirmar)'), 'Antiga123')
    await userEvent.click(screen.getByRole('button', { name: 'Pedir troca' }))
    expect(await screen.findByText(/Enviamos um link para nova@teste.com/)).toBeInTheDocument()
    expect(m.last('POST', '/api/me/email')!.body).toEqual({ newEmail: 'nova@teste.com', currentPassword: 'Antiga123' })
  })

  it('pedido recusado (mesmo e-mail): mensagem traduzida', async () => {
    mockApi(logged({ 'POST /api/me/email': [400, { status: 400, message: 'New email must be different from the current one' }] }))
    renderApp('/conta')
    await userEvent.type(await screen.findByLabelText('E-mail novo'), 'ana@teste.com')
    await userEvent.type(screen.getByLabelText('Senha atual (para confirmar)'), 'Antiga123')
    await userEvent.click(screen.getByRole('button', { name: 'Pedir troca' }))
    expect(await screen.findByText('O e-mail novo precisa ser diferente do atual.')).toBeInTheDocument()
  })

  it('confirma o e-mail novo pelo link, tirando o token da barra de endereço', async () => {
    const m = mockApi({ 'POST /api/auth/email/change/confirm': [204] })
    renderApp(`/confirmar-novo-email#${'D'.repeat(43)}`)
    expect(screen.getByTestId('location').textContent).toBe('/confirmar-novo-email')
    expect(m.count('POST', '/api/auth/email/change/confirm')).toBe(0)
    await userEvent.click(await screen.findByRole('button', { name: 'Usar este e-mail na minha conta' }))
    expect(await screen.findByText(/entre com o e-mail novo/)).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/email/change/confirm')!.body).toEqual({ token: 'D'.repeat(43) })
  })

  it('link vencido: mensagem traduzida; sem token: link incompleto', async () => {
    mockApi({ 'POST /api/auth/email/change/confirm': [400, { status: 400, message: 'Invalid or expired link' }] })
    const { unmount } = renderApp(`/confirmar-novo-email#${'E'.repeat(43)}`)
    await userEvent.click(await screen.findByRole('button', { name: 'Usar este e-mail na minha conta' }))
    expect(await screen.findByText(/Link inválido, já usado ou vencido/)).toBeInTheDocument()
    unmount()
    renderApp('/confirmar-novo-email')
    expect(await screen.findByText(/Link incompleto/)).toBeInTheDocument()
  })
})

describe('cadastro só de profissional (3.5g3)', () => {
  it('vindo de um convite: sem o nome do negócio; a confirmação segue para o convite', async () => {
    sessionStorage.setItem('agendai.invite', 'c'.repeat(43))
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/register': [202] })
    const { unmount } = renderApp('/cadastro')
    expect(await screen.findByRole('heading', { name: 'Crie sua conta' })).toBeInTheDocument()
    expect(screen.queryByLabelText('Nome do negócio')).toBeNull()
    await userEvent.type(screen.getByLabelText('Seu nome'), 'Duda Reis')
    await userEvent.type(screen.getByLabelText('E-mail'), 'duda@teste.com')
    await userEvent.type(screen.getByLabelText('Senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Criar conta' }))
    expect(await screen.findByText(/abra de novo o link do convite/)).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/register')!.body).toEqual({ name: 'Duda Reis', email: 'duda@teste.com', password: 'Cadeira-Azul-77' })
    unmount()
    mockApi({
      'POST /api/auth/refresh': NO_SESSION,
      'POST /api/auth/email/confirm': session('tok'),
      'GET /api/me': { ...ME, tenants: [] },
    })
    renderApp(`/confirmar-email#${'t'.repeat(43)}`)
    await userEvent.type(await screen.findByLabelText('Senha'), 'Cadeira-Azul-77')
    await userEvent.click(screen.getByRole('button', { name: 'Confirmar e entrar' }))
    expect(await screen.findByRole('button', { name: 'Aceitar convite' })).toBeInTheDocument()
  })

  it('convite guardado, mas a pessoa quer cadastrar o próprio negócio: volta ao cadastro completo', async () => {
    sessionStorage.setItem('agendai.invite', 'c'.repeat(43))
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/cadastro')
    await userEvent.click(await screen.findByRole('button', { name: 'Quero cadastrar meu negócio' }))
    expect(screen.getByRole('heading', { name: 'Cadastre seu negócio' })).toBeInTheDocument()
    expect(screen.getByLabelText('Nome do negócio')).toBeInTheDocument()
    expect(sessionStorage.getItem('agendai.invite')).toBeNull()
  })

  it('sem estabelecimento, o início lembra do link do convite', async () => {
    mockApi({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': { ...ME, tenants: [] } })
    renderApp('/')
    expect(await screen.findByText(/Abra o link do convite que você recebeu/)).toBeInTheDocument()
  })
})
