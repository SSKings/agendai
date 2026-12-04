import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Me } from './api/types'
import { ME, mockApi, session } from './test/mockApi'
import { renderApp } from './test/render'

const T = '/api/tenants/t1'
const logged = (routes: Record<string, unknown>, me: Me = ME) => ({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': me, ...routes })
const AS_PRO: Me = { ...ME, tenants: [{ ...ME.tenants[0], role: 'PROFESSIONAL' }] }
const PROFILE = { name: 'Barbearia da Ana', slug: 'barbearia-da-ana', timeZone: 'America/Sao_Paulo', contactPhone: null, address: null }

describe('exportar os dados (3.5g2a)', () => {
  let created: Blob[]
  let click: ReturnType<typeof vi.spyOn>

  // jsdom não tem createObjectURL: define só para estes testes e remove no fim
  beforeEach(() => {
    created = []
    URL.createObjectURL = vi.fn((b: Blob) => (created.push(b), 'blob:x'))
    URL.revokeObjectURL = vi.fn()
    click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  })
  afterEach(() => {
    click.mockRestore()
    delete (URL as { createObjectURL?: unknown }).createObjectURL
    delete (URL as { revokeObjectURL?: unknown }).revokeObjectURL
  })

  it('conta: baixa o JSON da própria conta; enquanto busca, o botão espera', async () => {
    const data = { exportedAt: '2026-11-30T15:00:00Z', account: { id: 'u1' }, businesses: [], devices: [] }
    let release: (v: unknown) => void = () => {}
    mockApi(logged({ 'GET /api/me/export': () => new Promise((r) => { release = r }) }))
    renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Exportar meus dados' }))
    expect(await screen.findByRole('button', { name: 'Aguarde…' })).toBeDisabled()
    release(data)
    await waitFor(() => expect(click).toHaveBeenCalledOnce())
    expect(JSON.parse(await created[0].text())).toEqual(data)
    expect((click.mock.instances[0] as unknown as HTMLAnchorElement).download).toBe('agendai-minha-conta.json')
    expect(await screen.findByRole('button', { name: 'Exportar meus dados' })).toBeEnabled()
  })

  it('conta: erro aparece traduzido', async () => {
    mockApi(logged({ 'GET /api/me/export': [429, { status: 429, message: 'Too many requests' }] }))
    renderApp('/conta')
    await userEvent.click(await screen.findByRole('button', { name: 'Exportar meus dados' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Muitas tentativas seguidas.')
    expect(click).not.toHaveBeenCalled()
  })

  it('estabelecimento: o dono baixa tudo, com o link no nome do arquivo; o profissional não vê o botão', async () => {
    const data = { exportedAt: '2026-11-30T15:00:00Z', business: PROFILE, bookings: [] }
    mockApi(logged({ [`GET ${T}/profile`]: PROFILE, [`GET ${T}/export`]: data }))
    const { unmount } = renderApp('/e/t1/estabelecimento')
    await userEvent.click(await screen.findByRole('button', { name: 'Exportar tudo' }))
    await waitFor(() => expect(click).toHaveBeenCalledOnce())
    expect(JSON.parse(await created[0].text())).toEqual(data)
    expect((click.mock.instances[0] as unknown as HTMLAnchorElement).download).toBe('agendai-barbearia-da-ana.json')
    unmount()
    mockApi(logged({ [`GET ${T}/profile`]: PROFILE }, AS_PRO))
    renderApp('/e/t1/estabelecimento')
    await screen.findByLabelText('Nome')
    expect(screen.queryByRole('button', { name: 'Exportar tudo' })).toBeNull()
  })
})
