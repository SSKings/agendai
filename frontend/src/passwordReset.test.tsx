import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { renderApp } from './test/render'
import { NO_SESSION, mockApi } from './test/mockApi'

const TOKEN = 'A'.repeat(43)

describe('esqueci a senha', () => {
  it('o login leva à página; pedir o link mostra a mesma mensagem, sem dizer se o e-mail tem conta', async () => {
    const m = mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/password/forgot': [202] })
    renderApp('/entrar')
    await userEvent.click(await screen.findByRole('link', { name: 'Esqueci a senha' }))
    expect(screen.getByRole('heading', { name: 'Esqueci a senha' })).toBeInTheDocument()
    await userEvent.type(screen.getByLabelText('E-mail'), '  ana@teste.com ')
    await userEvent.click(screen.getByRole('button', { name: 'Enviar link' }))
    expect(await screen.findByText(/Se houver uma conta com esse e-mail/)).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/password/forgot')!.body).toEqual({ email: 'ana@teste.com' })
  })

  it('erro da API aparece traduzido', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/password/forgot': [429, { status: 429, message: 'Too many requests' }] })
    renderApp('/esqueci-senha')
    await userEvent.type(await screen.findByLabelText('E-mail'), 'ana@teste.com')
    await userEvent.click(screen.getByRole('button', { name: 'Enviar link' }))
    expect(await screen.findByText('Muitas tentativas seguidas. Aguarde um minuto.')).toBeInTheDocument()
  })

  it('login recusado: a mensagem aponta a confirmação do cadastro e o caminho para desbloquear', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, 'POST /api/auth/login': [401, { status: 401, message: 'Invalid email or password' }] })
    renderApp('/entrar')
    await userEvent.type(await screen.findByLabelText('E-mail'), 'ana@teste.com')
    await userEvent.type(screen.getByLabelText('Senha'), 'Qualquer123')
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }))
    expect(await screen.findByText(/Confirme pelo link do e-mail.*"Esqueci a senha" desbloqueia na hora/)).toBeInTheDocument()
  })
})

describe('redefinir a senha pelo link', () => {
  it('tira o token da barra de endereço, não tenta renovar sessão, manda o token no corpo e leva a entrar', async () => {
    const m = mockApi({ 'POST /api/auth/password/reset': [204], 'POST /api/auth/refresh': NO_SESSION })
    renderApp(`/redefinir-senha#${TOKEN}`)
    expect(await screen.findByRole('heading', { name: 'Redefinir senha' })).toBeInTheDocument()
    expect(screen.getByTestId('location').textContent).toBe('/redefinir-senha')
    await userEvent.type(screen.getByLabelText('Nova senha'), 'Pirilampo9182')
    await userEvent.click(screen.getByRole('button', { name: 'Salvar senha nova' }))
    expect(await screen.findByRole('heading', { name: 'Senha redefinida' })).toBeInTheDocument()
    expect(m.last('POST', '/api/auth/password/reset')!.body).toEqual({ token: TOKEN, newPassword: 'Pirilampo9182' })
    expect(m.count('POST', '/api/auth/refresh')).toBe(0)
    await userEvent.click(screen.getByRole('link', { name: 'Entrar com a senha nova' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
  })

  it('senha fraca é barrada antes de chamar a API', async () => {
    const m = mockApi({ 'POST /api/auth/password/reset': [204] })
    renderApp(`/redefinir-senha#${TOKEN}`)
    await userEvent.type(await screen.findByLabelText('Nova senha'), 'semnumero')
    await userEvent.click(screen.getByRole('button', { name: 'Salvar senha nova' }))
    expect(await screen.findByText(/Senha fraca/)).toBeInTheDocument()
    expect(m.count('POST', '/api/auth/password/reset')).toBe(0)
  })

  it('link vencido ou usado: mensagem com o caminho para pedir outro', async () => {
    mockApi({ 'POST /api/auth/password/reset': [400, { status: 400, message: 'Invalid or expired link' }] })
    renderApp(`/redefinir-senha#${TOKEN}`)
    await userEvent.type(await screen.findByLabelText('Nova senha'), 'Pirilampo9182')
    await userEvent.click(screen.getByRole('button', { name: 'Salvar senha nova' }))
    expect(await screen.findByText(/Link inválido, já usado ou vencido/)).toBeInTheDocument()
  })

  it('sem token no link: avisa e oferece pedir outro', async () => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION })
    renderApp('/redefinir-senha')
    expect(await screen.findByText(/Link incompleto/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('link', { name: 'peça outro' }))
    expect(await screen.findByRole('heading', { name: 'Esqueci a senha' })).toBeInTheDocument()
  })
})
