# Agendaí — regras de trabalho

Leia antes de qualquer tarefa: [README.md](README.md), [docs/roadmap.md](docs/roadmap.md) e o documento da área que
você vai mexer (produto, arquitetura, segurança, testes, ADRs).

## Prioridades (nesta ordem)

1. **Testes:** nada entra sem teste. TDD — escreva o teste, veja-o falhar pelo motivo certo, depois implemente.
   Meta de **100% de cobertura** de linhas e ramos (o CI exige); mutação (PIT) ≥ 95% no domínio e na segurança.
2. **Segurança:** todo controle tem um teste que falha sem ele. Dúvida entre conveniência e segurança → segurança.
3. **Escalabilidade:** nada de estado local que importe entre requisições (use PostgreSQL ou Redis); jobs com trava
   distribuída; consultas paginadas.
4. **Desempenho:** respeite os SLOs de docs/arquitetura.md; consulta nova vem com índice e, se crítica, com teste de
   carga.

## Como trabalhar

- Fale com o usuário em **português do Brasil**.
- **Nunca** trabalhe na `main` nem troque a branch do checkout do usuário: crie um `git worktree` em
  `~/Projetos-wt/agendai-<tarefa>` a partir de `origin/main` (nunca em `/tmp`).
- **Commit, push e PR só quando o usuário pedir.** Mensagens de commit em português, explicando o porquê.
- Correção de bug começa por um teste que reproduz o bug.
- Ao terminar uma funcionalidade, antes de propor o PR, rode os agentes revisores (em `.claude/agents/`):
  `guardiao-testes`, `revisor-seguranca`, `revisor-desempenho` e, se mexeu em fronteiras de módulos ou em decisões,
  `revisor-arquitetura`. Corrija o que for real e registre o resultado na descrição do PR.
- Mudou a API → atualize o contrato (`docs/openapi.json`) e regere os tipos do front.
- Nunca edite uma migração já mergeada: crie a próxima.
- Mudou comportamento, decisão ou controle → atualize a documentação correspondente no mesmo PR.
- Nunca commite segredos (`.env*`, certificados, tokens). Dados pessoais de verdade nunca entram em teste.

## Código seguro (o que o CodeQL barra — vale também para os testes)

Estes padrões viram alerta de segurança no PR. Os testes `SecureCodingRulesTest` (backend) e `secureCoding.test.ts`
(front) pegam os que dá para pegar antes, no `verify`/`coverage`; o resto é revisão.

- **SQL só parametrizado** (`?`, `:nome`, `setParameter`), **inclusive em teste**. Nada de `"... WHERE x = '" + v + "'"`
  nem `"SELECT " + funcao + "(...)"`: precisando variar o SQL, um literal fixo por caso (`switch`). Concatenar só
  literal com literal ou com constante de compilação (`MAIÚSCULAS`). (`java/concatenated-sql-query`)
- **Comparar tipos iguais**: contador `int` contra limite `long` num laço é alerta — converta o limite
  (`(int) Math.min(...)`) ou use `long` nos dois. (`java/comparison-with-wider-type`)
- **Aleatório só de `SecureRandom`** (Java) e `crypto.getRandomValues` (front); nunca `Random`, `Math.random`,
  `ThreadLocalRandom`. (`*/insecure-randomness`)
- **Nada sensível em log**: nem senha, token, código, e-mail, telefone ou corpo de mensagem — só ids e números.
  (`java/sensitive-log`)
- **Front:** nada no `localStorage`; `sessionStorage` só onde está registrado (convite pendente); sem `eval`,
  `new Function` nem `dangerouslySetInnerHTML`. (`js/clear-text-storage-of-sensitive-data`)
- **Configuração:** nenhuma senha vazia ou de exemplo em arquivo versionado. (`*/empty-password-in-configuration-file`)
- Depois de cada push, olhe os alertas do PR antes de dar o trabalho por pronto:
  `gh api "repos/SSKings/agendai/code-scanning/alerts?pr=<n>&state=open"`. Alerta novo se corrige no mesmo PR — e,
  se o padrão der para detectar, vira regra nos testes acima.

## Comandos

```bash
cd backend && ./mvnw verify                     # testes + cobertura (100%)
cd backend && ./mvnw pitest:mutationCoverage    # mutação
cd frontend && npm run coverage && npx tsc -b && npm run lint && npm run build
```

(Os comandos passam a valer a partir da fase 0.)
