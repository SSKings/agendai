import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { mockApi } from './test/mockApi'
import { renderApp } from './test/render'

const P = '/api/public/barbearia-da-ana'
const TOKEN = 'a'.repeat(64)
const BUSINESS = { name: 'Barbearia da Ana', timeZone: 'America/Sao_Paulo', bookingWindowDays: 60, cancelUntilHours: 24 }

describe('descadastro dos lembretes', () => {
  it('abrir a página não descadastra; o botão sim, e dá para desfazer (o token só no corpo)', async () => {
    const m = mockApi({
      [`GET ${P}`]: BUSINESS,
      [`POST ${P}/reminders/opt-out`]: { businessName: 'Barbearia da Ana', optedOut: true },
      [`POST ${P}/reminders/opt-in`]: { businessName: 'Barbearia da Ana', optedOut: false },
    })
    renderApp(`/agendar/barbearia-da-ana/lembretes#${TOKEN}`)
    expect(await screen.findByText(/um lembrete 24 horas e outro 2 horas antes/)).toBeInTheDocument()
    expect(m.count('POST', `${P}/reminders/opt-out`)).toBe(0)
    expect(m.count('POST', '/api/auth/refresh')).toBe(0)
    await userEvent.click(screen.getByRole('button', { name: 'Não quero mais lembretes' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Pronto: você não recebe mais lembretes de Barbearia da Ana.')
    expect(m.last('POST', `${P}/reminders/opt-out`)!.body).toEqual({ token: TOKEN })
    await userEvent.click(screen.getByRole('button', { name: 'Desfazer' }))
    expect(await screen.findByRole('status')).toHaveTextContent('Os lembretes de Barbearia da Ana voltaram.')
    expect(m.last('POST', `${P}/reminders/opt-in`)!.body).toEqual({ token: TOKEN })
    expect(screen.queryByRole('button', { name: 'Desfazer' })).toBeNull()
  })

  it('link inválido ou vencido: a mensagem traduzida, e o botão continua lá', async () => {
    mockApi({
      [`GET ${P}`]: BUSINESS,
      [`POST ${P}/reminders/opt-out`]: [404, { status: 404, message: 'Link not found' }],
    })
    renderApp(`/agendar/barbearia-da-ana/lembretes#${TOKEN}`)
    await userEvent.click(await screen.findByRole('button', { name: 'Não quero mais lembretes' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Link inválido ou vencido. Use o link do lembrete mais recente.')
    expect(screen.getByRole('button', { name: 'Não quero mais lembretes' })).toBeEnabled()
  })

  it('sem conexão: o aviso do cliente, e dá para tentar de novo', async () => {
    mockApi({ [`GET ${P}`]: BUSINESS, [`POST ${P}/reminders/opt-out`]: () => { throw new TypeError('rede') } })
    renderApp(`/agendar/barbearia-da-ana/lembretes#${TOKEN}`)
    await userEvent.click(await screen.findByRole('button', { name: 'Não quero mais lembretes' }))
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Não quero mais lembretes' })).toBeEnabled()
  })

  it('sem o token (link cortado): avisa e não descadastra nada', async () => {
    const m = mockApi({ [`GET ${P}`]: BUSINESS })
    renderApp('/agendar/barbearia-da-ana/lembretes')
    expect(await screen.findByRole('alert')).toHaveTextContent('Link incompleto.')
    expect(screen.queryByRole('button')).toBeNull()
    expect(m.count('POST', `${P}/reminders/opt-out`)).toBe(0)
  })

  it('estabelecimento não encontrado: a mensagem do carregamento', async () => {
    mockApi({ [`GET ${P}`]: [404, { status: 404, message: 'Business not found' }] })
    renderApp(`/agendar/barbearia-da-ana/lembretes#${TOKEN}`)
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.queryByRole('button')).toBeNull()
  })
})
