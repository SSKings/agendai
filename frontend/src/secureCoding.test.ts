// Os padrões que o CodeQL do CI barra no front, pegos aqui, no `npm run coverage`, antes de virar alerta no PR.
// Regras em CLAUDE.md ("Código seguro"). Varre o código da aplicação (os testes podem limpar o armazenamento etc.).
import { describe, expect, it } from 'vitest'

const SOURCES: Record<string, string> = import.meta.glob(
  ['./**/*.{ts,tsx}', '!./**/*.test.{ts,tsx}', '!./test/**', '!./**/*.d.ts'],
  { query: '?raw', import: 'default', eager: true },
)

/** O código sem comentários (de linha e de bloco), para não pegar uma regra explicada em comentário. */
function code(text: string): string {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1')
}

function offenders(pattern: RegExp, allowed: string[] = []): string[] {
  return Object.entries(SOURCES)
    .filter(([path, text]) => !allowed.includes(path) && pattern.test(code(text)))
    .map(([path]) => path)
}

describe('código seguro (o que o CodeQL barra)', () => {
  it('nada no localStorage: token e dado pessoal não ficam no navegador (js/clear-text-storage-of-sensitive-data)', () => {
    expect(offenders(/\blocalStorage\b/)).toEqual([])
  })

  it('sessionStorage só para o código de convite pendente (decisão registrada em pendingInvite.ts)', () => {
    expect(offenders(/\bsessionStorage\b/, ['./lib/pendingInvite.ts'])).toEqual([])
  })

  it('sem Math.random (js/insecure-randomness): aleatório que importa vem de crypto.getRandomValues', () => {
    expect(offenders(/\bMath\.random\s*\(/)).toEqual([])
  })

  it('sem eval, new Function nem dangerouslySetInnerHTML (XSS)', () => {
    expect(offenders(/\beval\s*\(|new\s+Function\s*\(|dangerouslySetInnerHTML/)).toEqual([])
  })

  it('a varredura enxerga o código (não passa por estar olhando a pasta errada) e ignora comentários', () => {
    expect(Object.keys(SOURCES).length).toBeGreaterThan(10)
    expect(Object.keys(SOURCES).some((p) => p.includes('.test.'))).toBe(false)
    expect(offenders(/\bsessionStorage\b/)).toEqual(['./lib/pendingInvite.ts'])
    expect(code('a // localStorage\n/* Math.random() */ b')).not.toMatch(/localStorage|Math\.random/)
    expect(code('fetch("https://x") // y')).toContain('https://x')
  })
})
