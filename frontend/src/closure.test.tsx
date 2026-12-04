import { fireEvent, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { Me } from './api/types'
import { ME, mockApi, session } from './test/mockApi'
import { renderApp } from './test/render'

const T = '/api/tenants/t1'
const PROFILE = { name: 'Barbearia da Ana', slug: 'barbearia-da-ana', timeZone: 'America/Sao_Paulo', contactPhone: null, address: null }
const CLOSING = '2026-12-30T12:00:00Z'
const closing = (me: Me, at: string | null): Me => ({ ...me, tenants: [{ ...me.tenants[0], closingAt: at }, ...me.tenants.slice(1)] })
const AS_PRO: Me = { ...ME, tenants: [{ ...ME.tenants[0], role: 'PROFESSIONAL' }] }

describe('encerrar o estabelecimento (3.5g2b)', () => {
  it('dono pede com a senha (erro traduzido), vê o aviso com a data e desiste', async () => {
    let me: Me = ME
    let attempt = 0
    const m = mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': () => me,
      [`GET ${T}/profile`]: PROFILE,
      [`POST ${T}/closure`]: () => (++attempt === 1
        ? [409, { status: 409, message: 'Business has upcoming bookings' }]
        : ((me = closing(ME, CLOSING)), { closingAt: CLOSING })),
      [`DELETE ${T}/closure`]: () => ((me = ME), [204]),
    })
    renderApp('/e/t1/estabelecimento')
    await userEvent.click(await screen.findByRole('button', { name: 'Encerrar…' }))
    await userEvent.click(screen.getByRole('button', { name: 'Voltar' }))
    await userEvent.click(screen.getByRole('button', { name: 'Encerrar…' }))
    fireEvent.change(screen.getByLabelText('Sua senha'), { target: { value: 'Vagalume4821' } })
    await userEvent.click(screen.getByRole('button', { name: 'Encerrar o estabelecimento' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Há agendamentos por acontecer')
    await userEvent.click(screen.getByRole('button', { name: 'Encerrar o estabelecimento' }))
    expect(await screen.findByRole('note')).toHaveTextContent('será apagado em 30 de dezembro de 2026')
    expect(m.last('POST', `${T}/closure`)!.body).toEqual({ currentPassword: 'Vagalume4821' })
    expect(screen.getByText(/tudo será apagado em 30 de dezembro de 2026/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Desistir do encerramento' }))
    await waitFor(() => expect(screen.queryByRole('note')).toBeNull())
    expect(screen.getByRole('button', { name: 'Encerrar…' })).toBeInTheDocument()
    expect(m.count('DELETE', `${T}/closure`)).toBe(1)
  })

  it('erro ao desistir aparece; o profissional vê o aviso, mas não o encerramento', async () => {
    mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': closing(ME, CLOSING),
      [`GET ${T}/profile`]: PROFILE,
      [`DELETE ${T}/closure`]: [500, undefined],
    })
    const { unmount } = renderApp('/e/t1/estabelecimento')
    await userEvent.click(await screen.findByRole('button', { name: 'Desistir do encerramento' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Algo deu errado.')
    unmount()
    mockApi({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': closing(AS_PRO, CLOSING), [`GET ${T}/profile`]: PROFILE })
    renderApp('/e/t1/estabelecimento')
    expect(await screen.findByRole('note')).toHaveTextContent('Encerramento pedido')
    expect(screen.queryByRole('heading', { name: 'Encerrar o estabelecimento' })).toBeNull()
  })
})
