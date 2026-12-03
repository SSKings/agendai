import { api } from './client'
import type { AuthResponse, Me, RegisterInput, Tenant } from './types'

export const auth = {
  register: (input: RegisterInput) => api.post<void>('/api/auth/register', input),
  confirmEmail: (token: string, password: string) => api.post<AuthResponse>('/api/auth/email/confirm', { token, password }),
  login: (email: string, password: string) => api.post<AuthResponse>('/api/auth/login', { email, password }),
  logout: () => api.post<void>('/api/auth/logout'),
  me: () => api.get<Me>('/api/me'),
  createBusiness: (businessName: string) => api.post<Tenant>('/api/tenants', { businessName }),
  changePassword: (currentPassword: string, newPassword: string) =>
    api.put<AuthResponse>('/api/me/password', { currentPassword, newPassword }),
  forgotPassword: (email: string) => api.post<void>('/api/auth/password/forgot', { email }),
  resetPassword: (token: string, newPassword: string) => api.post<void>('/api/auth/password/reset', { token, newPassword }),
}
