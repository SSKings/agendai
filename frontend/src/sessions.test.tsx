import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { ME, mockApi, session } from './test/mockApi'
import { renderApp } from './test/render'

const THIS = { id: 's1', device: 'Firefox no Linux', createdAt: '2026-12-01T12:00:00Z', lastUsedAt: '2026-12-04T15:30:00Z', current: true }
const PHONE = { id: 's2', device: 'Safari no iOS', createdAt: '2026-12-02T12:00:00Z', lastUsedAt: '2026-12-03T09:00:00Z', current: false }
const TABLET = { ...PHONE, id: 's3', device: 'Chrome no Android' }

describe('aparelhos conectados (3.5h1)', () => {
  it('lista, encerra um, encerra os outros; o atual sai como "Sair"', async () => {
    let list = [THIS, PHONE, TABLET]
    const m = mockApi({
      'POST /api/auth/refresh': session('tok'),
      'GET /api/me': ME,
      'GET /api/me/sessions': () => list,
      'DELETE /api/me/sessions/s2': () => ((list = [THIS, TABLET]), [204]),
      'DELETE /api/me/sessions': () => ((list = [THIS]), [204]),
      'POST /api/auth/logout': [204],
    })
    renderApp('/conta')
    const items = await screen.findAllByRole('listitem')
    expect(items).toHaveLength(3)
    expect(within(items[0]).getByText('(este aparelho)')).toBeInTheDocument()
    expect(within(items[0]).getByText('Último uso: 04/12/2026, 12:30')).toBeInTheDocument()
    await userEvent.click(within(items[1]).getByRole('button', { name: 'Encerrar' }))
    await waitFor(() => expect(screen.getAllByRole('listitem')).toHaveLength(2))
    expect(m.count('DELETE', '/api/me/sessions/s2')).toBe(1)
    await userEvent.click(screen.getByRole('button', { name: 'Encerrar todas as outras' }))
    await waitFor(() => expect(screen.getAllByRole('listitem')).toHaveLength(1))
    expect(screen.queryByRole('button', { name: 'Encerrar todas as outras' })).toBeNull()
    await userEvent.click(within(screen.getByRole('listitem')).getByRole('button', { name: 'Sair' }))
    expect(await screen.findByRole('heading', { name: 'Entrar' })).toBeInTheDocument()
    expect(m.count('POST', '/api/auth/logout')).toBe(1)
  })

  it('erros ao carregar e ao encerrar aparecem', async () => {
    mockApi({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': ME, 'GET /api/me/sessions': [500, undefined] })
    const { unmount } = renderApp('/conta')
    expect(await screen.findByRole('alert')).toHaveTextContent('Algo deu errado.')
    unmount()
    mockApi({
      'POST /api/auth/refresh': session('tok'), 'GET /api/me': ME, 'GET /api/me/sessions': [THIS, PHONE],
      'DELETE /api/me/sessions/s2': [404, { status: 404, message: 'Session not found' }],
    })
    const second = renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Encerrar' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Sessão não encontrada')
    second.unmount()

    let calls = 0
    mockApi({
      'POST /api/auth/refresh': session('tok'), 'GET /api/me': ME,
      'GET /api/me/sessions': () => (++calls === 1 ? [THIS, PHONE] : [500, undefined]),
      'DELETE /api/me/sessions': [500, undefined],
      'DELETE /api/me/sessions/s2': [204],
    })
    renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Encerrar todas as outras' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Algo deu errado.')
    await userEvent.click(screen.getByRole('button', { name: 'Encerrar' }))
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('Algo deu errado.'))
    expect(calls).toBe(2)   // encerrou; a falha foi ao recarregar a lista
  })
})
