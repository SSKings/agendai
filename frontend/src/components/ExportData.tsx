import { useState } from 'react'
import { saveJson } from '../lib/download'
import { messageOf } from '../lib/errors'
import { Alert, Button } from './fields'

/** Botão que busca uma exportação e baixa o JSON (com o erro embaixo, se falhar). */
export function ExportData({ label, filename, load }: { label: string; filename: string; load: () => Promise<unknown> }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const run = async () => {
    setBusy(true)
    setError(null)
    try {
      saveJson(filename, await load())
    } catch (err) {
      setError(messageOf(err, 'Não foi possível exportar os dados.'))
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className="space-y-2">
      <Button disabled={busy} onClick={() => void run()}>{busy ? 'Aguarde…' : label}</Button>
      {error && <Alert>{error}</Alert>}
    </div>
  )
}
