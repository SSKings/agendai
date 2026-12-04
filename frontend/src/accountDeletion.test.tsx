import { fireEvent, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { getAccessToken } from './api/client'
import { ME, mockApi, session } from './test/mockApi'
import { renderApp } from './test/render'

describe('excluir a conta (3.5g2c)', () => {
  it('pede a senha numa segunda etapa; erro traduzido; deu certo → sai e vai para Entrar', async () => {
    let attempt = 0
    const m = mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': ME,
      'POST /api/me/deletion': () => (++attempt === 1
        ? [409, { status: 409, message: 'Account is the only owner of a business' }]
        : [204]),
    })
    sessionStorage.setItem('agendai.invite', 'abc')
    renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Excluir a conta…' }))
    await userEvent.click(screen.getByRole('button', { name: 'Voltar' }))
    await userEvent.click(screen.getByRole('button', { name: 'Excluir a conta…' }))
    fireEvent.change(screen.getByLabelText('Sua senha (para excluir)'), { target: { value: 'Vagalume4821' } })
    await userEvent.click(screen.getByRole('button', { name: 'Excluir a conta de vez' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Você é o único dono de um estabelecimento')
    await userEvent.click(screen.getByRole('button', { name: 'Excluir a conta de vez' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
    expect(m.last('POST', '/api/me/deletion')!.body).toEqual({ currentPassword: 'Vagalume4821' })
    expect(getAccessToken()).toBeNull()
    expect(sessionStorage.getItem('agendai.invite')).toBeNull()
  })
})
