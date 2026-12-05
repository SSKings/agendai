import { api } from './client'
import type { AccountExport, AuthResponse, Me, RegisterInput, Tenant, DeviceSession } from './types'

export const auth = {
  register: (input: RegisterInput) => api.post<void>('/api/auth/register', input),
  confirmEmail: (token: string, password: string) => api.post<AuthResponse>('/api/auth/email/confirm', { token, password }),
  login: (email: string, password: string) => api.post<AuthResponse>('/api/auth/login', { email, password }),
  logout: () => api.post<void>('/api/auth/logout'),
  /** Sessões por aparelho (3.5h1): listar, encerrar uma, encerrar as outras. */
  sessions: () => api.get<DeviceSession[]>('/api/me/sessions'),
  endSession: (id: string) => api.del(`/api/me/sessions/${encodeURIComponent(id)}`),
  endOtherSessions: () => api.del('/api/me/sessions'),
  me: () => api.get<Me>('/api/me'),
  changeName: (name: string) => api.put<AuthResponse['user']>('/api/me/name', { name }),
  changeEmail: (newEmail: string, currentPassword: string) => api.post<void>('/api/me/email', { newEmail, currentPassword }),
  confirmEmailChange: (token: string) => api.post<void>('/api/auth/email/change/confirm', { token }),
  createBusiness: (businessName: string) => api.post<Tenant>('/api/tenants', { businessName }),
  changePassword: (currentPassword: string, newPassword: string) =>
    api.put<AuthResponse>('/api/me/password', { currentPassword, newPassword }),
  /** Exclui a conta (3.5g2c), com a senha; a API apaga o cookie da sessão. */
  deleteAccount: (currentPassword: string) => api.post<void>('/api/me/deletion', { currentPassword }),
  /** Os dados da própria conta (LGPD). */
  exportAccount: () => api.get<AccountExport>('/api/me/export'),
  forgotPassword: (email: string) => api.post<void>('/api/auth/password/forgot', { email }),
  resetPassword: (token: string, newPassword: string) => api.post<void>('/api/auth/password/reset', { token, newPassword }),
}
