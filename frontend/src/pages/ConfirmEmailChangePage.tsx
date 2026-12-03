import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { auth } from '../api/agendai'
import { Alert, Button } from '../components/fields'
import { messageOf } from '../lib/errors'
import { AuthCard } from './AuthCard'

/**
 * /confirmar-novo-email#<token>: confirma o e-mail novo da conta. O token vem no fragmento da URL (nunca vai ao
 * servidor no endereço), sai da barra de endereço ao abrir e segue só no corpo do POST. Não precisa estar logado.
 */
export function ConfirmEmailChangePage() {
  const { hash } = useLocation()
  const navigate = useNavigate()
  const [token] = useState(() => hash.slice(1))
  const [state, setState] = useState<{ done: boolean; error: string | null }>({ done: false, error: null })

  useEffect(() => {
    if (hash) navigate('/confirmar-novo-email', { replace: true })
  }, [hash, navigate])

  // por um clique, não ao abrir: um leitor de links que executa a página não confirma a troca sozinho
  const confirm = () =>
    auth.confirmEmailChange(token)
      .then(() => setState({ done: true, error: null }))
      .catch((err) => setState({ done: false, error: messageOf(err, 'Não foi possível confirmar o e-mail novo.') }))

  const footer = <Link className="font-medium text-indigo-600" to="/entrar">Entrar</Link>
  return (
    <AuthCard title="Confirmar e-mail novo" footer={footer}>
      {!token && <Alert>Link incompleto. Abra o link exatamente como chegou no e-mail.</Alert>}
      {state.error && <Alert>{state.error}</Alert>}
      {state.done && <Alert kind="success">Pronto! Daqui em diante, entre com o e-mail novo.</Alert>}
      {token && !state.done && !state.error && <Button onClick={() => void confirm()}>Usar este e-mail na minha conta</Button>}
    </AuthCard>
  )
}
