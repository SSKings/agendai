import { fireEvent, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { Me } from './api/types'
import { ME, NO_SESSION, mockApi, session } from './test/mockApi'
import { renderApp } from './test/render'

const T = '/api/tenants/t1'
const logged = (routes: Record<string, unknown>, me: Me = ME) => ({ 'POST /api/auth/refresh': session('tok'), 'GET /api/me': me, ...routes })
const AS_PRO: Me = { ...ME, tenants: [{ ...ME.tenants[0], role: 'PROFESSIONAL' }] }
const PROFILE = { name: 'Barbearia da Ana', slug: 'barbearia-da-ana', timeZone: 'America/Sao_Paulo', contactPhone: null, address: null }

describe('cadastro do estabelecimento (painel)', () => {
  it('dono edita nome, link, fuso e contato; campos vazios vão como ausentes; erro aparece traduzido', async () => {
    // a API devolve o telefone só com dígitos
    let first = true
    const m = mockApi(logged({
      [`GET ${T}/profile`]: PROFILE,
      [`PUT ${T}/profile`]: (b: unknown) => (first
        ? ((first = false), [409, { status: 409, message: 'Link already in use' }])
        : { ...(b as object), contactPhone: '9233334444' }),
    }))
    renderApp('/e/t1/servicos')
    await userEvent.click(await screen.findByRole('link', { name: 'Estabelecimento' }))
    const name = await screen.findByLabelText('Nome')
    expect(name).toHaveValue('Barbearia da Ana')
    fireEvent.change(name, { target: { value: ' Ateliê da Ana ' } })
    fireEvent.change(screen.getByLabelText(/Link da página pública/), { target: { value: 'atelie-da-ana' } })
    expect(screen.queryByText(/Mudar o fuso desloca/)).toBeNull()
    fireEvent.change(screen.getByLabelText(/Fuso horário/), { target: { value: 'America/Manaus' } })
    expect(screen.getByText(/Mudar o fuso desloca/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Salvar' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Esse link já é usado por outro estabelecimento.')
    expect(m.last('PUT', `${T}/profile`)!.body).toEqual({ name: 'Ateliê da Ana', slug: 'atelie-da-ana', timeZone: 'America/Manaus' })
    fireEvent.change(screen.getByLabelText('Telefone (opcional)'), { target: { value: '(92) 3333-4444' } })
    fireEvent.change(screen.getByLabelText('Endereço (opcional)'), { target: { value: ' Rua B, 2 ' } })
    await userEvent.click(screen.getByRole('button', { name: 'Salvar' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Estabelecimento salvo.')
    expect(m.last('PUT', `${T}/profile`)!.body).toEqual({
      name: 'Ateliê da Ana', slug: 'atelie-da-ana', timeZone: 'America/Manaus', contactPhone: '(92) 3333-4444', address: 'Rua B, 2',
    })
    expect(screen.getByLabelText('Telefone (opcional)')).toHaveValue('9233334444')
  })

  it('com contato cadastrado: preenche os campos; profissional só vê; erro ao carregar aparece', async () => {
    mockApi(logged({ [`GET ${T}/profile`]: { ...PROFILE, contactPhone: '1133334444', address: 'Rua A, 1' } }, AS_PRO))
    const { unmount } = renderApp('/e/t1/estabelecimento')
    expect(await screen.findByLabelText('Endereço (opcional)')).toHaveValue('Rua A, 1')
    expect(screen.getByLabelText('Nome')).toBeDisabled()
    expect(screen.queryByRole('button', { name: 'Salvar' })).toBeNull()
    unmount()
    mockApi(logged({ [`GET ${T}/profile`]: [500, undefined] }))
    renderApp('/e/t1/estabelecimento')
    expect(await screen.findByRole('alert')).toHaveTextContent('Algo deu errado.')
  })
})

describe('contato na página pública', () => {
  const P = '/api/public/barbearia-da-ana'
  const business = (contact: object) => ({ name: 'Barbearia da Ana', timeZone: 'America/Sao_Paulo', bookingWindowDays: 60, cancelUntilHours: 24, ...contact })

  it.each([
    [{ contactPhone: '1133334444', address: 'Rua A, 1' }, 'Rua A, 1 · Telefone: 1133334444'],
    [{ contactPhone: '1133334444', address: null }, 'Telefone: 1133334444'],
    [{ contactPhone: null, address: 'Rua A, 1' }, 'Rua A, 1'],
  ])('mostra o que o dono cadastrou (%o)', async (contact, text) => {
    mockApi({ 'POST /api/auth/refresh': NO_SESSION, [`GET ${P}`]: business(contact), [`GET ${P}/services`]: [] })
    renderApp('/agendar/barbearia-da-ana')
    expect(await screen.findByText(text)).toBeInTheDocument()
  })
})
