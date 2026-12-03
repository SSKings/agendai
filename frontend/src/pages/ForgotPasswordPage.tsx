import { useState } from 'react'
import { Link } from 'react-router-dom'
import { auth } from '../api/agendai'
import { Alert, Field, Submit } from '../components/fields'
import { useSubmit } from '../components/useSubmit'
import { AuthCard } from './AuthCard'

/**
 * "Esqueci a senha": pede o link por e-mail. A resposta é a mesma com ou sem conta para o endereço (a tela nunca diz
 * se o e-mail tem cadastro). Também serve para desbloquear a conta depois de muitas tentativas erradas.
 */
export function ForgotPasswordPage() {
  const [email, setEmail] = useState('')
  const [sent, setSent] = useState(false)
  const { busy, error, onSubmit } = useSubmit(async () => {
    await auth.forgotPassword(email.trim())
    setSent(true)
  }, 'Não foi possível pedir o link.')

  return (
    <AuthCard title="Esqueci a senha" footer={<Link className="font-medium text-indigo-600" to="/entrar">Voltar para entrar</Link>}>
      {sent ? (
        <Alert kind="success">
          Se houver uma conta com esse e-mail, enviamos um link para criar uma senha nova. Ele vale por 30 minutos.
          Não chegou? Confira o spam ou peça de novo em alguns minutos.
        </Alert>
      ) : (
        <form className="space-y-4" onSubmit={onSubmit}>
          <p className="text-sm text-slate-600">
            Informe o e-mail da sua conta. Enviaremos um link para criar uma senha nova (ele também desbloqueia a conta).
          </p>
          <Field label="E-mail" type="email" autoComplete="email" required maxLength={150} value={email} onChange={(e) => setEmail(e.target.value)} />
          {error && <Alert>{error}</Alert>}
          <Submit busy={busy}>Enviar link</Submit>
        </form>
      )}
    </AuthCard>
  )
}
