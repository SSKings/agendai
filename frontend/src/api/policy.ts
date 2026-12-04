import { api } from './client'
import type { BusinessExport, Policy, TenantProfile, TenantProfileInput } from './types'

const url = (t: string) => `/api/tenants/${encodeURIComponent(t)}/policy`

export const policies = {
  get: (t: string) => api.get<Policy>(url(t)),
  update: (t: string, p: Policy) => api.put<Policy>(url(t), p),
}

const profileUrl = (t: string) => `/api/tenants/${encodeURIComponent(t)}/profile`

export const profiles = {
  get: (t: string) => api.get<TenantProfile>(profileUrl(t)),
  update: (t: string, p: TenantProfileInput) => api.put<TenantProfile>(profileUrl(t), p),
  /** Pede o encerramento (senha de quem pede); devolve quando o estabelecimento será apagado. */
  close: (t: string, currentPassword: string) =>
    api.post<{ closingAt: string }>(`/api/tenants/${encodeURIComponent(t)}/closure`, { currentPassword }),
  /** Desiste do encerramento. */
  reopen: (t: string) => api.del(`/api/tenants/${encodeURIComponent(t)}/closure`),
  /** Tudo do estabelecimento, para o dono levar (LGPD; antes de encerrar). */
  exportAll: (t: string) => api.get<BusinessExport>(`/api/tenants/${encodeURIComponent(t)}/export`),
}
