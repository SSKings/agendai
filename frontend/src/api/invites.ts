import { api } from './client'
import type { AcceptedInvite, InviteView } from './types'

const url = (t: string, professionalId: string) =>
  `/api/tenants/${encodeURIComponent(t)}/professionals/${encodeURIComponent(professionalId)}/invite`

export const invites = {
  create: (t: string, professionalId: string) => api.post<InviteView>(url(t, professionalId)),
  revoke: (t: string, professionalId: string) => api.del(url(t, professionalId)),
  /** Tira da equipe a conta vinculada ao profissional (ele saiu do estabelecimento). */
  removeAccount: (t: string, professionalId: string) =>
    api.del(`/api/tenants/${encodeURIComponent(t)}/professionals/${encodeURIComponent(professionalId)}/account`),
  /** A conta vinculada ao profissional passa a ser dona também (segundo dono; transferir a propriedade). */
  makeOwner: (t: string, professionalId: string) =>
    api.post<void>(`/api/tenants/${encodeURIComponent(t)}/professionals/${encodeURIComponent(professionalId)}/owner`),
  /** Quem está logado sai do estabelecimento (o único dono não sai). */
  leave: (t: string) => api.del(`/api/tenants/${encodeURIComponent(t)}/membership`),
  /** O dono continua na equipe como profissional (se houver outro dono). */
  stepDown: (t: string) => api.post<void>(`/api/tenants/${encodeURIComponent(t)}/membership/step-down`),
  // o código vai no corpo, nunca na URL (log de acesso, histórico)
  accept: (code: string) => api.post<AcceptedInvite>('/api/invites/accept', { code }),
}
