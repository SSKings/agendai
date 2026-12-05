import { useCallback, useEffect, useState } from 'react'
import { auth } from '../api/agendai'
import type { DeviceSession } from '../api/types'
import { useAuth } from '../auth/AuthContext'
import { messageOf } from '../lib/errors'
import { ExportData } from '../components/ExportData'
import { Alert, Button, Field, Submit } from '../components/fields'
import { useSubmit } from '../components/useSubmit'
import { PASSWORD_HINT, PASSWORD_RULE } from '../lib/messages'

export function AccountPage() {
  const { me, changePassword } = useAuth()
  const [current, setCurrent] = useState('')
  const [next, setNext] = useState('')
  const [done, setDone] = useState(false)
  const { busy, error, setError, onSubmit } = useSubmit(async () => {
    setDone(false)
    if (!PASSWORD_RULE.test(next)) {
      setError(`Senha fraca. ${PASSWORD_HINT}`)
      return
    }
    await changePassword(current, next)
    setCurrent('')
    setNext('')
    setDone(true)
  }, 'Não foi possível trocar a senha.')

  return (
    <section className="max-w-md">
      <h1 className="text-2xl font-semibold text-slate-900">Sua conta</h1>
      <p className="mt-1 text-slate-600">{me?.email}</p>
      <form className="mt-6 space-y-4 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200" onSubmit={onSubmit}>
        <h2 className="font-semibold text-slate-900">Trocar senha</h2>
        <Field label="Senha atual" type="password" autoComplete="current-password" required maxLength={200} value={current} onChange={(e) => setCurrent(e.target.value)} />
        <Field label="Nova senha" type="password" autoComplete="new-password" required maxLength={72} hint={PASSWORD_HINT} value={next} onChange={(e) => setNext(e.target.value)} />
        {error && <Alert>{error}</Alert>}
        {done && <Alert kind="success">Senha trocada. As sessões em outros aparelhos foram encerradas.</Alert>}
        <Submit busy={busy}>Trocar senha</Submit>
      </form>
      <NameForm />
      <EmailForm />
      <div className="mt-6 space-y-2 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200">
        <h2 className="font-semibold text-slate-900">Seus dados</h2>
        <p className="text-sm text-slate-600">
          Um arquivo com o que o Agendaí guarda da sua conta. Os dados de cada estabelecimento saem pela tela dele.
        </p>
        <ExportData label="Exportar meus dados" filename="agendai-minha-conta.json" load={auth.exportAccount} />
      </div>
      <DeviceSessions />
      <DeleteAccount />
    </section>
  )
}

/** Onde a conta está logada (3.5h1): encerrar um aparelho ou todos os outros. Encerrar este é como sair. */
function DeviceSessions() {
  const { logout } = useAuth()
  const [list, setList] = useState<DeviceSession[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(() => auth.sessions().then(setList, (e) => setError(messageOf(e, 'Não foi possível carregar as sessões.'))), [])
  useEffect(() => { void load() }, [load])
  const act = async (run: () => Promise<unknown>) => {
    setError(null)
    try {
      await run()
    } catch (e) {
      setError(messageOf(e, 'Não foi possível encerrar a sessão.'))
      return
    }
    await load()   // a falha ao recarregar tem a mensagem própria (load)
  }
  return (
    <div className="mt-6 space-y-3 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200">
      <h2 className="font-semibold text-slate-900">Aparelhos conectados</h2>
      {error && <Alert>{error}</Alert>}
      {list === null && !error && <p className="text-sm text-slate-500">Carregando…</p>}
      {list && (
        <ul className="divide-y divide-slate-100">
          {list.map((s) => (
            <li key={s.id} className="flex items-center justify-between gap-3 py-2">
              <span className="text-sm text-slate-700">
                {s.device}{s.current && <strong className="ml-1 text-indigo-700">(este aparelho)</strong>}
                <span className="block text-xs text-slate-500">Último uso: {DATE_TIME.format(new Date(s.lastUsedAt))}</span>
              </span>
              <Button onClick={() => void (s.current ? logout() : act(() => auth.endSession(s.id)))}>
                {s.current ? 'Sair' : 'Encerrar'}
              </Button>
            </li>
          ))}
        </ul>
      )}
      {list && list.length > 1 && <Button onClick={() => void act(auth.endOtherSessions)}>Encerrar todas as outras</Button>}
    </div>
  )
}

const DATE_TIME = new Intl.DateTimeFormat('pt-BR', { dateStyle: 'short', timeStyle: 'short', timeZone: 'America/Sao_Paulo' })

/** Excluir a conta (3.5g2c): pede a senha numa segunda etapa; deu certo → a sessão acaba e o Gate leva ao login. */
function DeleteAccount() {
  const { deleteAccount } = useAuth()
  const [open, setOpen] = useState(false)
  const [password, setPassword] = useState('')
  const { busy, error, onSubmit } = useSubmit(() => deleteAccount(password), 'Não foi possível excluir a conta.')
  return (
    <div className="mt-6 space-y-3 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-red-200">
      <h2 className="font-semibold text-slate-900">Excluir a conta</h2>
      <p className="text-sm text-slate-600">
        Apaga a sua conta e tira você de todas as equipes. Se você for o único dono de um estabelecimento, passe a
        propriedade a outra pessoa ou peça o encerramento dele antes. Exporte os seus dados primeiro: não tem volta.
      </p>
      {!open ? (
        <Button onClick={() => setOpen(true)}>Excluir a conta…</Button>
      ) : (
        <form onSubmit={onSubmit} className="space-y-3">
          <Field label="Sua senha (para excluir)" type="password" autoComplete="current-password" required maxLength={200}
            value={password} onChange={(e) => setPassword(e.target.value)} />
          {error && <Alert>{error}</Alert>}
          <div className="flex gap-2">
            <div className="w-56"><Submit busy={busy}>Excluir a conta de vez</Submit></div>
            <Button onClick={() => setOpen(false)}>Voltar</Button>
          </div>
        </form>
      )}
    </div>
  )
}

function NameForm() {
  const { me, reload } = useAuth()
  const [name, setName] = useState(me!.name)   // a página só abre logada (Gate): me existe
  const [done, setDone] = useState(false)
  const { busy, error, onSubmit } = useSubmit(async () => {
    setDone(false)
    await auth.changeName(name.trim())
    await reload()
    setDone(true)
  }, 'Não foi possível trocar o nome.')
  return (
    <form className="mt-6 space-y-4 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200" onSubmit={onSubmit}>
      <h2 className="font-semibold text-slate-900">Seu nome</h2>
      <Field label="Nome" autoComplete="name" required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
      {error && <Alert>{error}</Alert>}
      {done && <Alert kind="success">Nome atualizado.</Alert>}
      <Submit busy={busy}>Salvar nome</Submit>
    </form>
  )
}

function EmailForm() {
  const [newEmail, setNewEmail] = useState('')
  const [password, setPassword] = useState('')
  const [sent, setSent] = useState<string | null>(null)
  const { busy, error, onSubmit } = useSubmit(async () => {
    setSent(null)
    await auth.changeEmail(newEmail.trim(), password)
    setSent(newEmail.trim())
    setNewEmail('')
    setPassword('')
  }, 'Não foi possível pedir a troca do e-mail.')
  return (
    <form className="mt-6 space-y-4 rounded-2xl bg-white p-6 shadow-sm ring-1 ring-slate-200" onSubmit={onSubmit}>
      <h2 className="font-semibold text-slate-900">Trocar e-mail</h2>
      <Field label="E-mail novo" type="email" autoComplete="email" required maxLength={150} value={newEmail} onChange={(e) => setNewEmail(e.target.value)} />
      <Field label="Senha atual (para confirmar)" type="password" autoComplete="current-password" required maxLength={200} value={password} onChange={(e) => setPassword(e.target.value)} />
      {error && <Alert>{error}</Alert>}
      {sent && <Alert kind="success">Enviamos um link para {sent}. A troca só vale depois de você abrir o link (vale 24 horas).</Alert>}
      <Submit busy={busy}>Pedir troca</Submit>
    </form>
  )
}
