import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useAuth } from '../auth/AuthContext'
import { pendingInvite } from '../lib/pendingInvite'
import { Alert, Field, Submit } from '../components/fields'
import { useSubmit } from '../components/useSubmit'
import { AuthCard } from './AuthCard'

/**
 * /confirmar-email#<token>: ativa a conta criada no cadastro. O token vem no fragmento da URL (o navegador não o envia
 * ao servidor nem o põe no Referer), fica só na memória desta tela e sai da barra de endereço logo ao abrir. Pede a
 * senha do cadastro: o link sozinho não ativa a conta de quem não a criou.
 */
export function ConfirmEmailPage() {
  const { confirmEmail } = useAuth()
  const { hash } = useLocation()
  const navigate = useNavigate()
  const [token] = useState(() => hash.slice(1))
  const [password, setPassword] = useState('')
  const { busy, error, onSubmit } = useSubmit(async () => {
    await confirmEmail(token, password)
    navigate(pendingInvite() ? '/convite' : '/', { replace: true })   // veio de um convite nesta aba: segue para ele
  }, 'Não foi possível confirmar o cadastro.')

  useEffect(() => {
    if (hash) navigate('/confirmar-email', { replace: true })
  }, [hash, navigate])

  const footer = <Link className="font-medium text-indigo-600" to="/entrar">Voltar para entrar</Link>
  if (!token) {
    return (
      <AuthCard title="Confirmar cadastro" footer={footer}>
        <Alert>Link incompleto. Abra o link exatamente como chegou no e-mail, ou <Link className="underline" to="/cadastro">cadastre-se de novo</Link>.</Alert>
      </AuthCard>
    )
  }
  return (
    <AuthCard title="Confirmar cadastro" footer={footer}>
      <form className="space-y-4" onSubmit={onSubmit}>
        <p className="text-sm text-slate-600">Para ativar a conta e criar o seu estabelecimento, entre com a senha que você escolheu no cadastro.</p>
        <Field label="Senha" type="password" autoComplete="current-password" required maxLength={200} value={password} onChange={(e) => setPassword(e.target.value)} />
        {error && <Alert>{error}</Alert>}
        <Submit busy={busy}>Confirmar e entrar</Submit>
      </form>
    </AuthCard>
  )
}
