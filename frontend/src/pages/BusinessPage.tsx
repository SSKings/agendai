import { useCallback, useState } from 'react'
import { profiles } from '../api/policy'
import type { TenantProfile } from '../api/types'
import { useAuth } from '../auth/AuthContext'
import { ExportData } from '../components/ExportData'
import { Alert, Button, Field, Submit } from '../components/fields'
import { useLoad } from '../components/useLoad'
import { useSubmit } from '../components/useSubmit'
import { useTenant } from './TenantLayout'
import { BRASILIA_DATE } from '../lib/dates'

/** Cadastro do estabelecimento (3.5e2): nome, link da página pública, fuso e contato. Só o dono altera. */
export function BusinessPage() {
  const tenant = useTenant()
  const load = useCallback(() => profiles.get(tenant.id), [tenant.id])
  const { data, error } = useLoad(load, 'Não foi possível carregar o estabelecimento.')
  if (error) return <Alert>{error}</Alert>
  const owner = tenant.role === 'OWNER'
  return data && (
    <div className="space-y-4">
      <BusinessForm tenantId={tenant.id} initial={data} owner={owner} />
      {owner && (
        <div className="max-w-md space-y-2 rounded-xl bg-white p-4 ring-1 ring-slate-200">
          <h2 className="text-lg font-semibold text-slate-900">Dados do estabelecimento</h2>
          <p className="text-sm text-slate-600">
            Um arquivo com o cadastro, a política, os serviços, a equipe com o expediente, os clientes e os agendamentos.
          </p>
          <ExportData label="Exportar tudo" filename={`agendai-${data.slug}.json`} load={() => profiles.exportAll(tenant.id)} />
        </div>
      )}
      {owner && <Closure tenantId={tenant.id} closingAt={tenant.closingAt ?? null} />}
    </div>
  )
}

function BusinessForm({ tenantId, initial, owner }: { tenantId: string; initial: TenantProfile; owner: boolean }) {
  const { reload } = useAuth()
  const [p, setP] = useState(() => editable(initial))
  const [saved, setSaved] = useState(false)
  const set = (k: 'name' | 'slug' | 'timeZone' | 'contactPhone' | 'address') => (e: React.ChangeEvent<HTMLInputElement>) => {
    setSaved(false)
    setP({ ...p, [k]: e.target.value })
  }
  const { busy, error, onSubmit } = useSubmit(async () => {
    const next = await profiles.update(tenantId, {
      name: p.name.trim(), slug: p.slug.trim(), timeZone: p.timeZone.trim(),
      contactPhone: p.contactPhone.trim() || undefined, address: p.address.trim() || undefined,
    })
    setP(editable(next))
    await reload()
    setSaved(true)
  }, 'Não foi possível salvar o estabelecimento.')
  return (
    <form onSubmit={onSubmit} className="max-w-md space-y-4 rounded-xl bg-white p-4 ring-1 ring-slate-200">
      <h2 className="text-lg font-semibold text-slate-900">Estabelecimento</h2>
      <Field label="Nome" required maxLength={100} disabled={!owner} value={p.name} onChange={set('name')} />
      <Field label="Link da página pública" required maxLength={60} disabled={!owner} value={p.slug} onChange={set('slug')}
        hint="Letras minúsculas, números e hífen. Ao trocar, o link antigo continua funcionando (até 3 trocas)." />
      <label className="block text-sm font-medium text-slate-700">
        Fuso horário
        <select className="mt-1 block w-full rounded-lg border border-slate-300 px-3 py-2" disabled={!owner} value={p.timeZone}
          onChange={(e) => { setSaved(false); setP({ ...p, timeZone: e.target.value }) }}>
          {ZONES.map((z) => <option key={z} value={z}>{z.replace('America/', '').replaceAll('_', ' ')}</option>)}
        </select>
      </label>
      {p.timeZone !== initial.timeZone && (
        <p className="rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-800">
          Mudar o fuso desloca o expediente e os horários livres (que são em hora local). Os agendamentos já feitos ficam
          no mesmo instante e passam a aparecer em outra hora — confira a agenda depois de salvar.
        </p>
      )}
      <Field label="Telefone (opcional)" type="tel" maxLength={25} disabled={!owner} value={p.contactPhone} onChange={set('contactPhone')} />
      <Field label="Endereço (opcional)" maxLength={200} disabled={!owner} value={p.address} onChange={set('address')} />
      {error && <Alert>{error}</Alert>}
      {saved && <Alert kind="success">Estabelecimento salvo.</Alert>}
      {owner && <div className="w-40"><Submit busy={busy}>Salvar</Submit></div>}
    </form>
  )
}

/** Os mesmos da API (TenantService.ZONES): os fusos do Brasil. */
const ZONES = ['America/Noronha', 'America/Belem', 'America/Fortaleza', 'America/Recife', 'America/Araguaina', 'America/Maceio',
  'America/Bahia', 'America/Sao_Paulo', 'America/Campo_Grande', 'America/Cuiaba', 'America/Santarem', 'America/Porto_Velho',
  'America/Boa_Vista', 'America/Manaus', 'America/Eirunepe', 'America/Rio_Branco']

/** Os opcionais ausentes viram campo vazio no formulário. */
function editable(t: TenantProfile) {
  return { ...t, contactPhone: t.contactPhone ?? '', address: t.address ?? '' }
}

/**
 * Encerrar o estabelecimento (3.5g2b): pede a senha; a página sai do ar já e tudo é apagado depois de 30 dias — até lá,
 * qualquer dono desiste. Exporte antes.
 */
function Closure({ tenantId, closingAt }: { tenantId: string; closingAt: string | null }) {
  const { reload } = useAuth()
  const [password, setPassword] = useState('')
  const [open, setOpen] = useState(false)
  const close = useSubmit(async () => {
    await profiles.close(tenantId, password)
    setPassword('')
    setOpen(false)
    await reload()
  }, 'Não foi possível pedir o encerramento.')
  const reopen = useSubmit(async () => {
    await profiles.reopen(tenantId)
    await reload()
  }, 'Não foi possível desistir do encerramento.')
  return (
    <div className="max-w-md space-y-3 rounded-xl bg-white p-4 ring-1 ring-red-200">
      <h2 className="text-lg font-semibold text-slate-900">Encerrar o estabelecimento</h2>
      {closingAt ? (
        <form onSubmit={reopen.onSubmit} className="space-y-3">
          <p className="text-sm text-slate-600">
            Encerramento pedido: tudo será apagado em {BRASILIA_DATE.format(new Date(closingAt))}. Exporte os dados antes.
          </p>
          {reopen.error && <Alert>{reopen.error}</Alert>}
          <div className="w-56"><Submit busy={reopen.busy}>Desistir do encerramento</Submit></div>
        </form>
      ) : !open ? (
        <>
          <p className="text-sm text-slate-600">
            A página de agendamento sai do ar na hora; depois de 30 dias, equipe, serviços, agenda, clientes e agendamentos
            são apagados de vez. Até lá, dá para desistir. Cancele antes os agendamentos por acontecer.
          </p>
          <Button onClick={() => setOpen(true)}>Encerrar…</Button>
        </>
      ) : (
        <form onSubmit={close.onSubmit} className="space-y-3">
          <Field label="Sua senha" type="password" autoComplete="current-password" required maxLength={200} value={password}
            onChange={(e) => setPassword(e.target.value)} />
          {close.error && <Alert>{close.error}</Alert>}
          <div className="flex gap-2">
            <div className="w-56"><Submit busy={close.busy}>Encerrar o estabelecimento</Submit></div>
            <Button onClick={() => setOpen(false)}>Voltar</Button>
          </div>
        </form>
      )}
    </div>
  )
}
