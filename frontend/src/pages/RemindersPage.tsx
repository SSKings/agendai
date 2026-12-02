import { useCallback, useState } from 'react'
import { useLocation, useParams } from 'react-router-dom'
import { publicPage } from '../api/publicPage'
import { Alert, Button } from '../components/fields'
import { useLoad } from '../components/useLoad'
import { messageOf } from '../lib/errors'

/**
 * Descadastro dos lembretes (/agendar/{link}/lembretes#token), pelo link que vem em cada lembrete. Nada acontece ao
 * abrir a página — só no botão (programas que abrem os links do e-mail para checar não descadastram ninguém). O token
 * vem do fragmento (não vai ao servidor no endereço) e segue só no corpo. Vale para os lembretes deste
 * estabelecimento; os avisos do próprio agendamento (confirmação, cancelamento) continuam chegando.
 */
export function RemindersPage() {
  const { slug = '' } = useParams()
  const token = useLocation().hash.slice(1)
  const load = useCallback(() => publicPage.business(slug), [slug])
  const { data: business, error } = useLoad(load, 'Não foi possível abrir a página.')
  const [optedOut, setOptedOut] = useState<boolean | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const set = async (off: boolean) => {
    setActionError(null)
    setBusy(true)
    try {
      const r = await (off ? publicPage.remindersOff(slug, token) : publicPage.remindersOn(slug, token))
      setOptedOut(r.optedOut)
    } catch (err) {
      setActionError(messageOf(err, 'Não foi possível concluir.'))
    } finally {
      setBusy(false)
    }
  }

  if (!token) return <Shell><Alert>Link incompleto. Abra o link exatamente como chegou no e-mail.</Alert></Shell>
  if (error) return <Shell><Alert>{error}</Alert></Shell>
  if (!business) return <Shell><p className="text-slate-500">Carregando…</p></Shell>
  return (
    <Shell title={business.name}>
      <section aria-labelledby="lembretes" className="space-y-3 rounded-xl bg-white p-4 ring-1 ring-slate-200">
        <h2 id="lembretes" className="font-semibold text-slate-900">Lembretes por e-mail</h2>
        {optedOut === null && (
          <>
            <p className="text-sm text-slate-600">
              Você recebe um lembrete 24 horas e outro 2 horas antes de cada atendimento em {business.name}. Os avisos de
              confirmação e de cancelamento continuam chegando de qualquer jeito.
            </p>
            <Button disabled={busy} onClick={() => void set(true)}>Não quero mais lembretes</Button>
          </>
        )}
        {optedOut === true && (
          <>
            <Alert kind="success">Pronto: você não recebe mais lembretes de {business.name}.</Alert>
            <Button disabled={busy} onClick={() => void set(false)}>Desfazer</Button>
          </>
        )}
        {optedOut === false && <Alert kind="success">Os lembretes de {business.name} voltaram.</Alert>}
        {actionError && <Alert>{actionError}</Alert>}
      </section>
    </Shell>
  )
}

function Shell({ title, children }: { title?: string; children: React.ReactNode }) {
  return (
    <main className="mx-auto min-h-screen max-w-2xl space-y-4 bg-slate-50 px-4 py-8">
      <p className="text-sm font-bold text-indigo-600">Agendaí</p>
      {title && <h1 className="text-2xl font-semibold text-slate-900">{title}</h1>}
      {children}
    </main>
  )
}
