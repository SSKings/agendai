import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'
import { auth } from '../api/agendai'
import { onSessionEnded, refreshSession, setAccessToken } from '../api/client'
import type { Me, RegisterInput } from '../api/types'
import { forgetInvite } from '../lib/pendingInvite'

export type Status = 'loading' | 'in' | 'out'

interface AuthState {
  status: Status
  me: Me | null
  login: (email: string, password: string) => Promise<void>
  /** Cadastro: a conta só vale depois de confirmada pelo link do e-mail (nenhuma sessão aqui). */
  register: (input: RegisterInput) => Promise<void>
  /** Confirma o cadastro (link do e-mail + senha do cadastro) e entra. */
  confirmEmail: (token: string, password: string) => Promise<void>
  logout: () => Promise<void>
  changePassword: (current: string, next: string) => Promise<void>
  /** Exclui a conta (com a senha) e sai. */
  deleteAccount: (password: string) => Promise<void>
  /** Busca /api/me de novo (ex.: entrou num estabelecimento pelo convite). */
  reload: () => Promise<void>
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<Status>('loading')
  const [me, setMe] = useState<Me | null>(null)

  const clear = useCallback(() => {
    setAccessToken(null)
    setMe(null)
    setStatus('out')
  }, [])

  const enter = useCallback(async (token: string) => {
    setAccessToken(token)
    setMe(await auth.me())
    setStatus('in')
  }, [])

  useEffect(() => onSessionEnded(clear), [clear])

  // Página aberta ou recarregada: o token sumiu da memória; o cookie de refresh (se houver) traz a sessão de volta.
  useEffect(() => {
    refreshSession()
      .then((s) => (s ? enter(s.accessToken) : clear()))
      .catch(clear)
  }, [enter, clear])

  const value: AuthState = {
    status,
    me,
    login: async (email, password) => enter((await auth.login(email.trim(), password)).accessToken),
    register: async (input) => auth.register(input),
    confirmEmail: async (token, password) => enter((await auth.confirmEmail(token, password)).accessToken),
    logout: async () => {
      forgetInvite()   // um convite aberto nesta aba não fica para a próxima pessoa que entrar nela
      try {
        await auth.logout()
      } catch {
        /* sessão já encerrada no servidor */
      }
      clear()
    },
    // a API revoga todas as sessões e devolve uma nova só para este aparelho
    changePassword: async (current, next) => setAccessToken((await auth.changePassword(current, next)).accessToken),
    reload: async () => setMe(await auth.me()),
    deleteAccount: async (password) => {
      await auth.deleteAccount(password)
      forgetInvite()
      clear()
    },
  }

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth fora do AuthProvider')
  return ctx
}
