import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { auth } from '../api/agendai'
import { Alert, Field, Submit } from '../components/fields'
import { useSubmit } from '../components/useSubmit'
import { PASSWORD_HINT, PASSWORD_RULE } from '../lib/messages'
import { AuthCard } from './AuthCard'

/**
 * /redefinir-senha#<token>: o token vem no fragmento da URL (o navegador não o envia ao servidor nem o põe no Referer),
 * fica só na memória desta tela e sai da barra de endereço logo ao abrir. Fora do AuthProvider: não tenta renovar
 * sessão (redefinir encerra todas, inclusive a deste navegador).
 */
export function ResetPasswordPage() {
  const { hash } = useLocation()
  const navigate = useNavigate()
  const [token] = useState(() => hash.slice(1))
  const [password, setPassword] = useState('')
  const [done, setDone] = useState(false)
  const { busy, error, setError, onSubmit } = useSubmit(async () => {
    if (!PASSWORD_RULE.test(password)) {
      setError(`Senha fraca. ${PASSWORD_HINT}`)
      return
    }
    await auth.resetPassword(token, password)
    setPassword('')
    setDone(true)
  }, 'Não foi possível redefinir a senha.')

  useEffect(() => {
    if (hash) navigate('/redefinir-senha', { replace: true })
  }, [hash, navigate])

  const footer = <Link className="font-medium text-indigo-600" to="/entrar">Voltar para entrar</Link>
  if (!token) {
    return (
      <AuthCard title="Redefinir senha" footer={footer}>
        <Alert>Link incompleto. Abra o link exatamente como chegou no e-mail, ou <Link className="underline" to="/esqueci-senha">peça outro</Link>.</Alert>
      </AuthCard>
    )
  }
  if (done) {
    return (
      <AuthCard title="Senha redefinida" footer={footer}>
        <Alert kind="success">Pronto! Sua senha foi trocada e as sessões abertas em todos os aparelhos foram encerradas.</Alert>
        <Link to="/entrar" className="mt-4 block rounded-lg bg-indigo-600 px-4 py-2 text-center font-semibold text-white">Entrar com a senha nova</Link>
      </AuthCard>
    )
  }
  return (
    <AuthCard title="Redefinir senha" footer={footer}>
      <form className="space-y-4" onSubmit={onSubmit}>
        <Field label="Nova senha" type="password" autoComplete="new-password" required maxLength={72} hint={PASSWORD_HINT} value={password} onChange={(e) => setPassword(e.target.value)} />
        {error && <Alert>{error}</Alert>}
        <Submit busy={busy}>Salvar senha nova</Submit>
      </form>
    </AuthCard>
  )
}
