import { useState } from 'react'
import { Link } from 'react-router-dom'
import { auth } from '../api/agendai'
import { useAuth } from '../auth/AuthContext'
import type { Role } from '../api/types'
import { Alert, Field, Submit } from '../components/fields'
import { useSubmit } from '../components/useSubmit'

const ROLE: Record<Role, string> = { OWNER: 'Dono', PROFESSIONAL: 'Profissional' }

export function HomePage() {
  const { me } = useAuth()
  return (
    <section>
      <h1 className="text-2xl font-semibold text-slate-900">Olá, {me?.name.split(' ')[0]}!</h1>
      {me?.tenants.length === 0 ? <CreateBusiness /> : <p className="mt-1 text-slate-600">Seus estabelecimentos:</p>}
      <ul className="mt-4 grid gap-3 sm:grid-cols-2">
        {me?.tenants.map((t) => (
          <li key={t.id} className="rounded-xl bg-white p-4 shadow-sm ring-1 ring-slate-200">
            <Link to={`/e/${t.id}/agenda`} className="font-semibold text-slate-900 hover:text-indigo-600">{t.name}</Link>
            <Link to={`/agendar/${t.slug}`} className="text-sm text-slate-500 hover:text-indigo-600">Página pública: /agendar/{t.slug}</Link>
            <p className="mt-2 inline-block rounded-full bg-indigo-50 px-2 py-0.5 text-xs font-medium text-indigo-700">{ROLE[t.role]}</p>
          </li>
        ))}
      </ul>
    </section>
  )
}

/**
 * Conta sem estabelecimento (criada para um convite, 3.5g3, ou confirmada pelo "esqueci a senha", que descarta o negócio
 * pendente): cria o seu — ou abre o link do convite que recebeu.
 */
function CreateBusiness() {
  const { reload } = useAuth()
  const [name, setName] = useState('')
  const { busy, error, onSubmit } = useSubmit(async () => {
    await auth.createBusiness(name.trim())
    await reload()
  }, 'Não foi possível criar o estabelecimento.')
  return (
    <form className="mt-4 max-w-md space-y-4 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200" onSubmit={onSubmit}>
      <h2 className="font-semibold text-slate-900">Crie o seu estabelecimento</h2>
      <p className="text-sm text-slate-600">Vai trabalhar na equipe de outro negócio? Abra o link do convite que você recebeu.</p>
      <Field label="Nome do negócio" autoComplete="organization" required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
      {error && <Alert>{error}</Alert>}
      <Submit busy={busy}>Criar</Submit>
    </form>
  )
}
