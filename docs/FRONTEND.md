# 🖥️ GoalFather — Plano do Frontend

> Estratégia **mock-first** com **OpenAPI como contrato** entre frontend e backend.
> Permite construir a UI completa antes do backend Kotlin estar pronto, e trocar mocks por endpoints reais sem alterar o código da aplicação.

---

## 1. Princípios

1. **Contrato antes de código.** O `openapi.yaml` é a fonte de verdade. Tanto os mocks quanto o cliente HTTP são derivados dele. Divergência entre frontend e backend vira erro de compilação, não bug em runtime.
2. **Mocks no nível da rede, não da aplicação.** O código da app sempre faz `fetch('/api/...')`. Quem responde — MSW em dev, Spring em prod — é decisão de ambiente, não de código.
3. **Estado de servidor ≠ estado de UI.** Tudo que vem da API passa por TanStack Query (cache, invalidação, refetch). `useState` é só para estado local de tela.
4. **TypeScript estrito.** O custo de tipos pagos uma vez compensa o ganho ao swap mock → real (tipos gerados detectam quebra de contrato).
5. **O protótipo é referência, não base.** `prototype/goalfather-web.jsx` define regras e UX; o `frontend/` é reescrita limpa, com separação de responsabilidades.

---

## 2. Stack

| Camada | Tecnologia | Por quê |
|---|---|---|
| Build / dev server | **Vite** | Setup rápido, HMR instantâneo, padrão React moderno |
| Linguagem | **TypeScript (strict)** | Tipos gerados do OpenAPI dão segurança no swap mock→real |
| UI | **React 18** | Familiar (já é o do protótipo) |
| Estilo | **Tailwind CSS** | O protótipo já usa classes utilitárias — migração natural |
| Estado de servidor | **TanStack Query v5** | Cache, refetch, mutations, invalidação — padrão de facto |
| Estado de UI | `useState` / `useReducer` | Sem Redux/Zustand até precisar de verdade |
| Cliente HTTP | **`fetch` + wrapper tipado** | Sem axios; tipos vêm do OpenAPI |
| Roteamento | **React Router v6** | Telas: dashboard, escalação, partida, mercado, tabela |
| Mocks | **MSW (Mock Service Worker)** | Intercepta no Service Worker → mesmo `fetch` da app |
| Contrato | **OpenAPI 3.1** em `contract/openapi.yaml` | Compartilhado com backend (`ContractDriftTest`) |
| Tipos gerados | **`openapi-typescript`** | Gera `.d.ts` do `openapi.yaml` |
| WebSocket | **`native WebSocket` + mock server local** | Stream de `MatchEvent` ao vivo |
| Testes | **Vitest** + **React Testing Library** + **Playwright** (E2E) | Vitest = Jest compatível, Playwright = fluxo de partida |
| Lint / format | **ESLint** (+ `jsx-a11y`) + **Prettier** | Padrão; a11y estática no lint, axe no E2E |

> **Decisões deliberadas:**
> - **Sem Next.js / SSR.** GoalFather é SPA single-player; SSR só agrega complexidade.
> - **Sem Redux.** TanStack Query cobre 95% do estado; o resto é local.
> - **Sem axios.** Wrapper sobre `fetch` é ~30 linhas e usa tipos gerados.

---

## 3. Estrutura de pastas

```
goalfather/
├── frontend/
│   ├── package.json
│   ├── vite.config.ts
│   ├── tsconfig.json
│   ├── tailwind.config.js
│   ├── index.html
│   ├── public/
│   │   └── mockServiceWorker.js     # gerado pelo MSW
│   └── src/
│       ├── main.tsx                  # entrypoint (monta MSW em dev)
│       ├── App.tsx                   # providers, toaster e RouterProvider
│       ├── router.tsx                # data router: rotas e fronteira de erro (issue #109)
│       ├── routeGuards.tsx           # guardas de autenticação/clube e layout sem cabeçalho
│       ├── api/
│       │   ├── client.ts             # fetch wrapper + tipos gerados; 401 inesperado → emite sessionEvents (issue #28)
│       │   ├── sessionEvents.ts       # pub/sub "sessão expirou": AuthProvider escuta e desloga (issue #28)
│       │   ├── generated.d.ts        # gerado por openapi-typescript
│       │   └── queries/              # hooks TanStack Query por recurso
│       │       ├── useClub.ts
│       │       ├── useMatch.ts
│       │       ├── useMarket.ts
│       │       ├── useStandings.ts       # uma tabela por liga do mundo (issue #131)
│       │       ├── useWorldCountries.ts  # países → ligas do onboarding (issue #131)
│       │       ├── useSeasonHistory.ts # histórico + carreira do técnico (issue #60)
│       │       ├── useCup.ts          # chave da copa mata-mata; 404 vira `null` (issue #61)
│       │       ├── useBoard.ts        # painel da diretoria: meta + confiança (issue #62)
│       │       ├── useOffers.ts       # propostas entre técnicos: lista com polling + comandos (issue #63)
│       │       └── useRoundStream.ts  # WebSocket do encaixe (`/ws/slot/{key}`, #125): ciclo de vida, placares derivados e desfecho (issue #112)
│       ├── mocks/
│       │   ├── browser.ts            # setupWorker do MSW
│       │   ├── handlers.ts           # handlers HTTP
│       │   ├── ws.ts                 # mock de WebSocket para partida ao vivo
│       │   ├── seed.ts               # estado inicial: clubes, tabelas por liga, calendário, auth
│       │   ├── world.ts              # mundo pequeno com a forma do pack E2E: Série A/B (6+6) e Premier League (4) (issue #131)
│       │   ├── engine.ts             # simulação local de partida (porta JS da engine Kotlin)
│       │   ├── cup.ts                # sorteio/avanço da copa, ida e volta + calendário (espelha CupRules.kt, issues #61/#131)
│       │   ├── board.ts              # meta, confiança e veredito da diretoria (espelha BoardRules.kt, issue #62)
│       │   └── offers.ts             # regras das propostas entre técnicos (espelha TransferOfferRules.kt, issue #63)
│       ├── pages/
│       │   ├── DashboardPage.tsx     # cabeçalho + abas em sub-rotas /dashboard/<aba> com <Outlet> (issue #107)
│       │   ├── dashboard/            # abas da Dashboard: OverviewTab (stats, diretoria, propostas), SquadTab (elenco + venda),
│       │   │                         #   FinancesTab (ingresso, estádio), DepartmentTab (treino, médico); routes.tsx e tabs.ts
│       │   ├── LineupPage.tsx
│       │   ├── MatchPage.tsx         # consome WS
│       │   ├── RoundPage.tsx         # rodada ao vivo: prontidão, grade e feed; stream em useRoundStream (issue #112)
│       │   ├── MarketPage.tsx
│       │   ├── StandingsPage.tsx     # uma liga por vez, seletor agrupado por país; padrão = liga do técnico (issue #131)
│       │   ├── SelectClubPage.tsx    # onboarding país → liga → clube, passo na URL (issue #131)
│       │   ├── HistoryPage.tsx       # temporadas encerradas + perfil do técnico (issue #60)
│       │   ├── CupPage.tsx           # chave (bracket) da copa mata-mata (issue #61)
│       │   ├── FiredPage.tsx         # game over: demissão + resumo da carreira + recomeçar (issue #62)
│       │   └── ClubPage.tsx          # elenco de outro clube + proposta, multa e pré-contrato (issues #63, #140, #141)
│       ├── components/               # apresentação pura, sem fetch
│       │   ├── PlayerCard.tsx
│       │   ├── FormationGrid.tsx     # campinho da escalação + reservas; troca por clique/teclado (issue #110)
│       │   ├── MatchEventFeed.tsx
│       │   ├── PageTitle.tsx         # <title> por rota, içado ao <head> pelo React 19 (issue #114)
│       │   ├── BoardPanel.tsx        # painel da diretoria na Dashboard (issue #62)
│       │   ├── OffersPanel.tsx       # propostas recebidas/enviadas na Dashboard (issue #63)
│       │   ├── TrainingPanel.tsx, TicketPricePanel.tsx, StadiumExpandPanel.tsx, MedicalDepartmentPanel.tsx
│       │   │                         # painéis das abas da Dashboard: dados e callbacks por props (issue #107)
│       │   ├── SquadList.tsx         # elenco da Dashboard; SellPlayerModal.tsx confirma a venda, SaleFeedback.tsx (issue #107)
│       │   ├── ui/                   # primitivas visuais: Button, Card, Badge, Stat, Modal (issue #104); ErrorState, LoadingState, EmptyState (issue #105)
│       │   ├── layout/               # AppLayout + menus: barra em ≥ lg, botão de menu abaixo (issue #106)
│       │   ├── round/                # peças da RoundPage: RoundSummary (resumo pós-rodada no topo), MatchGrid, RoundProgress
│       │   │                         #   e os cards do resumo — treino, tabela+caixa, campeão, diretoria, aposentadorias (issue #112)
│       │   └── ...
│       ├── domain/                   # tipos e helpers cross-tela
│       │   ├── types.ts              # re-exporta tipos do OpenAPI
│       │   └── formatters.ts
│       └── styles/
│           └── index.css
└── contract/
    └── openapi.yaml                  # fonte de verdade (compartilhada com backend)
```

---

## 4. O contrato OpenAPI

`contract/openapi.yaml` define endpoints, schemas e tipos de evento. **Mesmo arquivo** é consumido pelo frontend (gera tipos TS) e pelo backend (o `ContractDriftTest` falha se método + path de alguma operação `/api/**` não tiver handler Spring, ou vice-versa).

Endpoints da Fase 3 (ver [`ARQUITETURA.md §7`](ARQUITETURA.md#7-adapters)) traduzidos para schemas:

```yaml
# contract/openapi.yaml (esboço)
openapi: 3.1.0
info: { title: GoalFather API, version: 0.1.0 }
paths:
  /api/clubs/{id}:
    get:
      operationId: getClub
      responses:
        '200': { content: { application/json: { schema: { $ref: '#/components/schemas/Club' } } } }
  /api/clubs/{id}/lineup:
    post:
      operationId: saveLineup
      requestBody: { content: { application/json: { schema: { $ref: '#/components/schemas/LineupRequest' } } } }
      responses: { '204': { description: ok } }
  /api/clubs/{id}/matches:
    post:
      operationId: playMatch
      parameters: [{ name: round, in: query, required: true, schema: { type: integer } }]
      responses:
        '200': { content: { application/json: { schema: { $ref: '#/components/schemas/MatchSummary' } } } }
  /api/market:           { get:  { operationId: listMarket,   responses: { '200': { ... } } } }
  /api/market/buy:       { post: { operationId: buyPlayer,    responses: { '200': { ... } } } }
  /api/market/sell:      { post: { operationId: sellPlayer,   responses: { '200': { ... } } } }
  /api/league/standings: { get:  { operationId: getStandings, responses: { '200': { ... } } } }
components:
  schemas:
    Player: { type: object, required: [id, name, position, overall, ...], properties: { ... } }
    Club:   { type: object, required: [id, name, cash, squad], properties: { ... } }
    MatchEvent:
      oneOf:                                # mapeia o sealed interface do Kotlin
        - $ref: '#/components/schemas/KickOffEvent'
        - $ref: '#/components/schemas/GoalEvent'
        - $ref: '#/components/schemas/MissEvent'
        - $ref: '#/components/schemas/CardEvent'
        - $ref: '#/components/schemas/InjuryEvent'
        - $ref: '#/components/schemas/SaveEvent'
        - $ref: '#/components/schemas/FullTimeEvent'
      discriminator: { propertyName: type }
    # ... demais schemas
```

> **Mapeamento `sealed interface` ↔ OpenAPI `oneOf` + `discriminator`:** o Kotlin emite `{"type": "Goal", "minute": 23, ...}` via kotlinx.serialization com `@JsonClassDiscriminator("type")`. O frontend desambigua com `switch (event.type)` exaustivo (TS sabe inferir).

### Geração de tipos

```bash
npx openapi-typescript ../contract/openapi.yaml -o src/api/generated.d.ts
```

Rodar como script `npm run gen:api` e em pre-commit. Mudou o YAML → tipos novos → TS quebra onde quem consome não acompanhou. Esse é o ponto.

---

## 5. Mocks com MSW

`src/mocks/handlers.ts` implementa cada endpoint do contrato. Em dev, `main.tsx` ativa o worker; em produção, ele simplesmente não é registrado.

```ts
// src/mocks/handlers.ts (esboço)
import { http, HttpResponse } from 'msw'
import { state } from './seed'
import { simulateMatch } from './engine'

export const handlers = [
  http.get('/api/clubs/:id', ({ params }) =>
    HttpResponse.json(state.clubs[Number(params.id)])
  ),

  http.post('/api/clubs/:id/lineup', async ({ params, request }) => {
    const body = await request.json() as { players: number[]; formation: string }
    state.clubs[Number(params.id)].lineup = body
    return new HttpResponse(null, { status: 204 })
  }),

  http.post('/api/clubs/:id/matches', ({ params, request }) => {
    const round = Number(new URL(request.url).searchParams.get('round'))
    return HttpResponse.json(simulateMatch(Number(params.id), round))
  }),

  // ... market, standings, etc.
]
```

```ts
// src/main.tsx
async function enableMocks() {
  if (import.meta.env.DEV && import.meta.env.VITE_USE_MOCKS !== 'false') {
    const { worker } = await import('./mocks/browser')
    await worker.start({ onUnhandledRequest: 'bypass' })
  }
}
enableMocks().then(() => ReactDOM.createRoot(...).render(<App />))
```

**Para apontar para o backend real:** `VITE_USE_MOCKS=false npm run dev` (ou variável de ambiente em prod). Zero alteração no código da app.

### Engine de mock

`src/mocks/engine.ts` é uma porta JS *simplificada* da engine Kotlin (mesma matemática de força + RNG). Vive só nos mocks — quando o backend chegar, é descartada. **Não duplicar regras na pasta `src/` da app.**

Isso vale também para a **tática** (issue #56): `POSTURE_MODS` e `FORMATION_MODS` espelham `Posture`/`Formation` do Kotlin e ficam confinados a `src/mocks/engine.ts`. A pasta `src/domain/` só guarda o que é apresentação — `POSTURE_LABEL` e `POSTURE_HINT` em `formations.ts`, rótulo e texto de ajuda. Nenhum componente calcula chance de gol.

E vale de novo para o **treino semanal (issue #58)**: `TRAINING_FOCUS_EFFECTS` (recuperação de stamina, risco de lesão e atributo de cada foco), `TRAINING_UPGRADE_CHANCE` (chance de +1 por faixa etária) e `trainSquad()` espelham `TrainingFocus`/`TrainingRules.kt` e ficam em `src/mocks/engine.ts`. Em `src/domain/training.ts` moram só rótulo e texto de ajuda (`TRAINING_FOCUS_LABEL`, `TRAINING_FOCUS_HINT`, `TRAINED_ATTRIBUTE_LABEL`). O card da Dashboard **escolhe**, não calcula; a página da rodada só desenha o `TrainingReport` que chegou pronto no `RoundFinished`.

A **bilheteria (issues #4 e #59)** mudou de casa por causa dessa mesma regra: a ocupação, o preço justo e a receita viviam soltas em `src/mocks/handlers.ts` enquanto eram uma conta de duas linhas. Com a curva de demanda da issue #59 elas viraram regra de simulação de verdade e foram para `src/mocks/engine.ts` (`attendanceRate`, `fairTicketPriceCents`, `ticketPriceDemandFactor`, `ticketRevenueOf`), espelhando `domain/rules/FinanceRules.kt` e testadas em `src/mocks/ticketing.test.ts` com os mesmos invariantes do `FinanceRulesTest.kt`. Em `handlers.ts` ficaram só os números do cenário mockado (capacidade e folha da IA). O painel da Dashboard **escolhe** o preço; público e receita chegam prontos no `RoundFinance` do `RoundFinished`.

A **copa mata-mata (issues #61 e #131)** segue a mesma linha. O sorteio com entrantes por força (os mais fortes entram nas fases tardias — formato do pack do E2E em `E2E_CUP_FORMAT`, com os clubes do Brasil derivados do seed por `nationalCupClubs`), a ida e volta decidida pelo agregado, os pênaltis só no jogo único ou no agregado empatado (`decidesOnPenalties`), o prêmio por fase (`cupPhasePrize`) e o calendário que intercala uma perna de copa por encaixe com as rodadas de liga (`seasonCalendar`) espelham `CupRules.kt`/`SeasonCalendar.kt` em `src/mocks/cup.ts`; a disputa de pênaltis (`penaltyShootout`) espelha `PenaltyRules.kt` em `src/mocks/engine.ts`. A app não decide nada disso: a `CupPage` desenha o que chega em `GET /api/league/cup` — quem passou vem em `winnerId` (agregado e pênaltis incluídos), o agregado em `aggregate`, o prêmio e os entrantes em `phases[]` — e a `RoundPage` lê do `stage` de cada partida (`oneOf` `League`/`Cup`, `switch` exaustivo em `domain/cup.ts`; por partida desde a issue #125) se o jogo é de liga ou de copa. Em `src/domain/cup.ts` moram só os rótulos da perna (ida/volta) — o nome da fase chega pronto em `stageName`. A fase de copa usa o MESMO fluxo de prontidão, botão e WebSocket da rodada de liga — não existe "modo copa" na app.

A **diretoria (issue #62)** também. A meta de cada clube (força do elenco contra a própria divisão), o andar da confiança por rodada de liga, o limiar de demissão e o veredito de fim de temporada espelham `BoardRules.kt` em `src/mocks/board.ts`, testados em `src/mocks/board.test.ts` com os invariantes do `BoardRulesTest.kt`. A app não calcula nada disso: o `BoardPanel` desenha o `BoardStatus` de `GET /api/clubs/{id}/board` — humor (`mood`) e limiar (`firingConfidence`) vêm prontos —, a `RoundPage` mostra o `boardReviews` do `SeasonFinished` (`switch` exaustivo sobre `BoardVerdict` em `src/domain/board.ts`, que só guarda rótulos) e a demissão chega como `AuthUser.dismissal`: o guarda `RequireClub` manda quem está sem clube **por demissão** para `/fired`, a tela de game over, que leva à seleção de clube. Reivindicar um clube apaga a demissão no servidor.

O **calendário semanal (issue #125)** também. A "rodada" virou um ENCAIXE (`Matchday`: semana ISO + `MIDWEEK`/`WEEKEND`, com `key`, `date` e semana prontos no contrato): `Round.matchday` identifica o encaixe e cada `RoundMatch` traz o próprio `stage` e a competição (`competitionId`/`competitionName`), porque liga e copa podem dividir o encaixe. O WebSocket mudou para `/ws/slot/{key}` (o frontend migrou junto — não há rota antiga mantida), a prontidão e o `playRound` falam `matchday` e o prazo das propostas virou `slotsLeft`. Em que semana cai cada jogo, qual é o próximo encaixe e o próximo jogo do clube são regras do agendador do backend; a app só formata o que chega (`src/domain/calendar.ts`: `formatMatchday`, `roundTitle`, `matchCompetitionLabel`) e o `CalendarPanel` da aba Visão geral desenha `GET /api/league/calendar?clubId=`. O mock NÃO replica o agendador: mantém a sequência de datas que já tinha (`seasonCalendar`) e só dá a cada uma um encaixe plausível (`src/mocks/calendar.ts` — liga no domingo, copa na quarta, espalhadas pelo ano). Lesão conta jogos do clube também no mock (`applyRoundFitness(..., clubPlayed)`).

As **propostas entre técnicos (issue #63)** seguem o mesmo desenho. As regras que bloqueiam uma transferência (valor mínimo, caixa, elenco cheio, elenco mínimo do vendedor) e o prazo em encaixes jogados (`slotsLeft`, issue #125) espelham `TransferOfferRules.kt` em `src/mocks/offers.ts` (testado em `src/mocks/offers.test.ts`); os handlers só guardam estado e mantêm a posse em `clubOwners`, a fonte persistida do mock. A app não valida nada disso: o `OffersPanel` desenha a lista de `GET /api/clubs/{id}/offers`, e cada comando devolve um `TransferOfferResult` cujo erro vira mensagem em `offerErrorMessage` (`switch` exaustivo). A notificação da v1 é polling (`OFFERS_POLL_MS`) na mesma query que alimenta o badge do menu. O E2E (`e2e/offers.spec.ts`) cria o segundo técnico pela API de dentro da página, então roda igual contra o MSW e contra o backend real. Desde a **issue #140** a proposta vale para clubes da IA: o mock espelha a decisão (`aiAskingPriceOf`, `aiSellerDecisionOf`, `releaseClauseOf` em `src/mocks/engine.ts`) e a roda na virada do encaixe; a `ClubPage` oferece "Pagar a multa" com a cláusula que vem no `Contract.releaseClause` do elenco, e o `OffersPanel` mostra a contraproposta (`Countered`) com "Aceitar contraproposta" e "Recusar". No E2E da multa, o seed do mock (elencos de 11) cai na recusa por elenco mínimo, e o backend real contrata.

O **pré-contrato (issue #141)** chega pronto no `Contract` do elenco: `canSignPreContract` liga o badge e o botão "Pré-contrato" da `ClubPage` (modal de termos da #138, hook `useSignPreContract`), e `preContract` mostra com quem e a partir de quando, além de desabilitar Renovar e Vender. O mock espelha `PreContractRules.kt` em `src/mocks/preContracts.ts` e move o jogador na virada do encaixe. O E2E (`e2e/pre-contract.spec.ts`) cobre a recusa de quem está longe dos 180 dias; assinar e mudar de clube pediria meses de encaixes, e fica no `PreContractIntegrationTest`.

A **transferência internacional (issue #142)** aparece em dois lugares: o `ForeignLimitNotice` avisa, ao contratar (`MarketPage`, `ClubPage`), que o elenco passaria do `foreignPlayerLimit` (só aviso, o texto sai de `src/domain/foreigners.ts`), e o `SolidarityPanel` da aba Finanças lista o extrato de `GET /api/clubs/{id}/solidarity-payments`. O mock espelha as regras em `src/mocks/internationalTransfers.ts`.

O mesmo confinamento vale para a **issue #57**: `SCORING_WEIGHT` (peso de cada posição no sorteio de quem finaliza) e `matchStats()` (projeção do stream em finalizações/defesas/cartões) espelham `Position.scoringWeight` e `domain/event/MatchStats.kt`, e vivem só em `src/mocks/engine.ts`. O componente `MatchStatsSummary` **não conta nada**: recebe o `MatchStats` que veio pronto no evento `FullTime` e só desenha. Como o elenco agora pesa por posição, a engine de mock recebe `SquadMember[]` (`{ id, pos }`) em vez de uma lista de ids.

### Navegação pelo mundo (issue #133)

Telas novas: `/world` (país → competições), `/competitions/:id/:tab?` (abas por formato) e `/calendar` (calendário do clube), mais a faixa do relógio no cabeçalho (`components/layout/GameClock.tsx`: data do jogo e próximo compromisso, de `GET /api/league/calendar`). Menu: entra **Mundo**; **Tabela** e **Copa** ficam (atalhos para a liga e a copa do técnico). O **Calendário** abre pelo link "Ver calendário" do relógio: com nove links a barra estourava 1024px (`navigation.spec`).

- **Contrato:** `GET /api/competitions` (`CompetitionSummary[]`), `/{id}` (`CompetitionDetail`, com `tiebreakers`), `/{id}/standings` (`Standings`), `/{id}/matches` (`CompetitionMatchday[]`), `/{id}/scorers` (`CompetitionScorer[]`), `/{id}/bracket` (`Cup`) e `GET /api/clubs/{id}/schedule?weeks=` (`ClubSchedule` → `ScheduleWeek[]` com `fifaWindow`). Hooks em `src/api/queries/useCompetitions.ts` (família `['competitions']`) e `useClubSchedule.ts` (sob `['calendar']`); o `useRoundStream` invalida as duas a cada encaixe. O 404 de "recurso ausente" (tabela de mata-mata, chave de liga) vira `null`; o `COMPETITION_NOT_FOUND` continua erro.
- **Abas por formato** (`src/domain/competitions.ts`, `competitionTabs`, `switch` exaustivo sobre `CompetitionFormatType`): `ROUND_ROBIN` → Tabela, Jogos, Artilharia; `KNOCKOUT` → **Chave**, Jogos, Artilharia (a Copa do Brasil abre na Chave); `GROUPS_THEN_KNOCKOUT` → **Grupos e chave**, Jogos, Artilharia; `SWISS_LEAGUE` → Tabela, Chave, Jogos, Artilharia. A primeira é a padrão. A aba vem do segmento da URL (`tabela`, `chave`, `grupos`, `jogos`, `artilharia`); aba de outro formato cai na padrão.
- **Ponto de encaixe da Libertadores (#132):** `GroupsAndBracketTab` em `src/pages/competition/tabs.tsx`. Hoje ela só delega à `BracketTab` (chave de `/bracket`, quando houver); a visão de grupos e chave entra ali, sem mexer no roteamento nem no `CompetitionPage`.
- **Nada de regra no front:** a tabela chega ordenada e com `zone` (o `LeagueTable` foi extraído da `StandingsPage` para `components/LeagueTable.tsx` e é o mesmo nas duas telas), a chave com `winnerId` (`components/CupBracket.tsx`, extraído da `CupPage`), as semanas com `fifaWindow`. A tela só escolhe abas, rótulos (`TIEBREAKER_LABEL`, `COMPETITION_FORMAT_LABEL`) e qual encaixe abrir na aba Jogos (o primeiro ainda em aberto).
- **Mock:** `src/mocks/worldNavigation.ts` (registrado no fim de `handlers.ts`). Lê o estado do mock com a mesma regra de visibilidade do backend; o handler do encaixe passou a guardar as rodadas jogadas em `state.playedRounds`, para a aba Jogos e o calendário mostrarem os placares. As datas FIFA do mock são as interinas do backend.
- **Artilharia (corte do MVP):** gols da temporada do jogador em todas as competições — a tela diz isso no rodapé.
- **Testes:** `domain/competitions.test.ts`, `mocks/worldNavigation.test.ts`, `pages/CompetitionPage.test.tsx` (mundo + competição), `pages/CalendarPage.test.tsx` (calendário + relógio) e `e2e/world.spec.ts` (nos dois alvos). O axe (`e2e/a11y.spec.ts`) cobre `/world`, as quatro abas e `/calendar`; o teste de rolagem horizontal (`e2e/navigation.spec.ts`) cobre as rotas novas. Como o cabeçalho agora mostra a data do jogo, o `cup.spec` procura a data do encaixe só dentro do `main`.

---

## 6. WebSocket de partida ao vivo

Endpoint real: `ws://host/ws/matches/{id}?token=<jwt>` → stream de `MatchEvent` (JSON por mensagem).

> **Autenticação (issue #27):** o browser não envia `Authorization` no handshake de WebSocket, então o JWT viaja no query param `?token=`. O helper `src/api/wsUrl.ts` anexa o token salvo; o backend valida no `JwtHandshakeInterceptor` e rejeita o handshake (401) sem token válido.

**Mock local:** servidor WS embarcado no Vite via plugin (ex.: `vite-plugin-mock-server` ou um middleware customizado em `vite.config.ts`). Ao receber conexão, dispara `setInterval` que emite eventos respeitando o mesmo formato `{type, minute, ...}` do OpenAPI.

```ts
// src/pages/MatchPage.tsx (esboço)
useEffect(() => {
  const ws = new WebSocket(`${WS_BASE}/ws/matches/${matchId}`)
  ws.onmessage = (e) => {
    const event = JSON.parse(e.data) as MatchEvent     // tipo do OpenAPI
    setEvents((prev) => [...prev, event])
    if (event.type === 'FullTime') ws.close()
  }
  return () => ws.close()
}, [matchId])
```

Quando o backend Kotlin tiver `/ws/matches/{id}` (Spring WebSocket + `Flow` → `WebSocketSession`), basta trocar `WS_BASE`. Formato JSON é o mesmo porque ambos vêm do contrato.

### Velocidade e "Pular para o fim" (issue #115)

- `wsUrl(path, { speed })` anexa `?speed=` (tipo `StreamSpeed`, gerado do contrato). Omitido → o servidor usa `NORMAL`. O mock (`MS_PER_MINUTE` em `src/mocks/handlers.ts`) segue a mesma tabela: 160/80/20/0 ms por minuto simulado.
- `useStreamSpeed()` (`src/lib/useStreamSpeed.ts`) guarda a preferência em `localStorage` (`gf:streamSpeed`, com try/catch). É estado de UI, não de servidor — por isso não passa por TanStack Query. Rodada e partida compartilham a chave.
- `SpeedControl` (`src/components/SpeedControl.tsx`) é apresentação pura: seletor + botão "Pular para o fim". Trocar a velocidade no meio da transmissão vale para a próxima conexão (a atual já tem o ritmo fixado no handshake).
- **Pular para o fim** não usa mensagem cliente → servidor: abre uma conexão `INSTANT` (o stream é determinístico e reprocessa desde o início), zera os eventos acumulados e aposenta a antiga com `handOff` (`src/api/streamHandoff.ts`), que silencia os handlers dela e só a fecha quando a nova termina — no backend real, quem chega ao fim primeiro é quem recebe o `RoundFinished` completo. Na `MatchPage` (drill-down, que não grava nada) basta fechar e reconectar.
- Os E2E de copa e de a11y jogam em `INSTANT`. Os que esperam a rodada ou a partida inteira (`round.spec` no fluxo canônico, `match.spec` no feed do drill-down) usam `FAST`, ~2s de stream em vez de ~7s (issue #156). `startRound` fica em `SLOW` porque quem o chama abre o drill-down com a transmissão ainda no ar, e o teste termina antes do apito. `round.spec` também cobre o pulo e a persistência da escolha.

### Encaixe não liberado (issue #151)

O servidor só simula encaixe liberado pelo `playRound`. Valores de protocolo que não cabem no schema das mensagens (close code `4409`, motivo `Encaixe nao liberado`) ficam em `src/api/wsProtocol.ts`, usados pela app, pelos mocks e pelos testes.

- **Rodada (`/ws/slot/{key}`):** encaixe ainda `Scheduled` → um único `RoundNotStarted` e close `1000`. O `useRoundStream` vai para o status próprio `notStarted` (a `RoundPage` o trata como ocioso), solta a data jogada, mostra `NOT_STARTED_MESSAGE` como aviso (âmbar, `role="status"`) e rebusca prontidão e encaixe. Uma flag por socket impede que erro ou close posteriores troquem esse desfecho. O WS abre na chave que o `playRound` devolveu, não na do cache.
- **Drill-down (`/ws/matches/{id}`):** encaixe `Scheduled` → close `4409` sem mensagens; a `MatchPage` mostra `MATCH_NOT_STARTED_MESSAGE`. Antes do `play` não há mais "prévia" da partida — os E2E que abrem `/round/match/:id` jogam a rodada antes (`startRound` em `e2e/helpers.ts`).
- Os handlers MSW fazem o mesmo gate; `round.spec` abre o WS da rodada direto com um técnico pendente e `match.spec` abre a partida antes do `play`, nos dois alvos (mock e `e2e:real`).

---

## 7. Fluxo de dados (uma tela típica)

```
DashboardPage
   │
   ├── useClub(clubId)              ← hook TanStack Query
   │      │
   │      └── apiClient.getClub(id) ← fetch tipado
   │             │
   │             ├── (dev)  → MSW handler → seed local
   │             └── (prod) → Spring REST controller
   │
   └── render(<ClubSummary club={data} />)
```

Componentes de apresentação (`components/`) **nunca** chamam `fetch` — recebem dados por props. Só `pages/` e hooks de `api/queries/` tocam dados.

**Estados de tela (issue #105).** Toda página com query segue o mesmo desenho, com `<PageTitle>` também nos retornos antecipados:

```tsx
const { data, isPending, isLoadingError, error, refetch } = useStandings()

if (isPending)      return <><PageTitle>Tabela</PageTitle><LoadingState label="Carregando tabela…" shape="table" /></>
if (isLoadingError) return <><PageTitle>Tabela</PageTitle><ErrorState error={error} onRetry={refetch} /></>
if (data.length === 0) // <EmptyState message="…" /> dentro da página
```

- `isPending`, não `isLoading`: uma query pausada sem rede tem `isLoading` falso e nenhum dado, e cairia no estado vazio. `isPending` mantém o skeleton até a rede voltar. Query com `enabled: false` fica pendente para sempre, então trate o caso antes (ver `ClubPage`).
- `isLoadingError`, não `error`: só a falha sem dado em cache troca a tela por `ErrorState`. Se um refetch em background falhar, os dados anteriores continuam visíveis, a mesma política do toast em `main.tsx` (issue #23). Depois dessas duas checagens, o TypeScript já sabe que `data` existe.
- Consultas secundárias que têm fallback (painéis da Dashboard, perfil em `HistoryPage`, lookup de nomes em `MatchPage`) não bloqueiam a página nem mostram `ErrorState`.
- Erro de mutation exibido inline usa `errorMessage()`, nunca `String(error)`.

---

## 8. Roadmap do frontend (alinhado às fases do backend)

| Fase | Frontend | Backend correspondente |
|---|---|---|
| **F0 — Contrato** | Escrever `contract/openapi.yaml` cobrindo os 9 endpoints. Setup Vite + TS + Tailwind + Query + MSW. | — |
| **F1 — Mocks completos** | Implementar todas as telas (dashboard, escalação, partida, mercado, tabela) contra MSW. Engine de mock em JS. | Em paralelo: Fase 1 do backend (domínio puro + engine) |
| **F2 — Swap por endpoint** | Conforme controllers Kotlin ficam prontos, desligar o handler MSW correspondente. App não percebe. | Fase 2/3 do backend |
| **F3 — WebSocket real** | Trocar mock WS pelo endpoint Spring. | Fase 3 do backend |
| **F4 — Polimento** | Animações de partida, persistência local (localStorage para preferências de UI), PWA opcional. | Fase 4 do backend |
| **F5 — Multiplayer** | Login, seleção de clube, lobby de liga. | Fase 5 do backend |

Critério de "swap pronto" de um endpoint: o teste E2E (Playwright) da tela passa com `VITE_USE_MOCKS=false` apontando para `localhost:8080`.

---

## 9. Testes

| Tipo | Ferramenta | Localização | Comando |
|---|---|---|---|
| Unidade | Vitest | `src/**/*.test.ts` | `npm test` |
| Componente | RTL + Vitest + jsdom | `src/pages/*.test.tsx` | `npm test` |
| Integração HTTP | MSW node (`setupServer`) | reusa `src/mocks/handlers` | `npm test` |
| E2E | Playwright | `e2e/*.spec.ts` | `npm run e2e` |

**Setup compartilhado:**
- `src/test/setup.ts` — wire de `@testing-library/jest-dom/vitest` + ciclo de vida do `setupServer` MSW.
- `src/test/render.tsx` — `renderWithProviders` envolvendo componente em `QueryClientProvider` + `AuthProvider` + data router (`createMemoryRouter`, como o `createBrowserRouter` do app, exigido por `useBlocker`).
- `playwright.config.ts` — `webServer` sobe `npm run dev` automaticamente; `baseURL = http://localhost:5173`.

**Suíte E2E em dois modos** (critério "endpoint pronto" do roadmap):
- `npm run e2e` → MSW ligado. Rápido, determinístico, roda no CI sem backend.
- `npm run e2e:real` → `VITE_USE_MOCKS=false`. Exige o backend em `localhost:8080` no profile `e2e`: `SPRING_PROFILES_ACTIVE=dev,e2e ./gradlew bootRun`. Mesmas specs. Roda no CI desde a issue #102, no job `frontend-e2e-real` do `ci.yml`. Para reproduzir o job localmente:
  ```bash
  (cd backend && ./gradlew bootJar)
  SPRING_PROFILES_ACTIVE=dev,e2e java -jar backend/build/libs/goalfather.jar > backend.log 2>&1 &
  until curl -fsS localhost:8080/actuator/health | grep -q UP; do sleep 2; done
  (cd frontend && npm run e2e:real)
  ```

**Onde rodar a suíte completa (issue #156):** no CI, não na máquina local. As duas suítes juntas sobem o Gradle, a JVM, o Vite e o Chromium ao mesmo tempo. No dia a dia:
- **Local:** `npm test` e só o spec que mudou: `npx playwright test e2e/market.spec.ts`, `--last-failed` (só o que falhou na última execução) ou `--only-changed` (specs alterados em relação ao git). Com `--workers=1` (ou `nice -n 19 npm run e2e`), a máquina continua usável.
- **Suíte completa:** o push num PR já roda tudo. Sem PR, dispare o CI na branch: `gh workflow run ci.yml --ref <branch>` e depois `gh run watch`.
- **Tempos no CI:** o modo mock roda com 4 workers. O modo real roda com 1 (liga única). Os jobs E2E rodam na imagem `mcr.microsoft.com/playwright`, que já traz o Chromium e as libs: o `playwright install --with-deps` chegava a 8min no `apt-get`. A tag da imagem precisa bater com o `@playwright/test` do `package-lock.json`. No E2E, o MSW roda sem a latência artificial de 120ms por chamada (`VITE_MOCK_LATENCY_MS=0`, ver `src/mocks/latency.ts`). No `npm run dev`, a latência continua.

**Mundo do pack no modo real (issue #131):** o backend do profile `e2e` monta o mundo a partir do pack reduzido `data/world/e2e/v1` (Série A e Série B com 6 clubes cada, Copa do Brasil com esses 12, Premier League com 4), e o mundo dos mocks (`src/mocks/world.ts`) tem a mesma forma, com os mesmos nomes de clubes e ligas. Elencos, atributos, salários e preços são GERADOS pelo backend e não batem com os do mock, por isso as specs leem nomes e valores da tela em vez de fixá-los. Duas diferenças de dado que as specs toleram:
- o calendário real intercala rodadas de liga entre as fases da copa numa ordem que o mock não reproduz (`cup.spec` joga os encaixes até chegar à fase que quer afirmar);
- o elenco real nasce perto do limite de 25 jogadores, então o `market.spec` trata "Elenco cheio" como fim das compras.
- os livres do pool real saem sem taxa (issue #139), então o teste "comprar acima do caixa" do `market.spec` se pula no modo real: só os 4 livres do mock têm preço.

Duas armadilhas de ambiente: a porta do Vite precisa estar em `app.cors.allowed-origins` do backend (padrão `localhost:5173`; um `E2E_PORT` diferente faz todo cadastro falhar com 403). E, se o Node resolver `localhost` para IPv6 e o Spring escutar só em IPv4, aponte o proxy com `E2E_BACKEND_URL=http://127.0.0.1:8080`.

**Isolamento no modo real (issue #101):** as specs foram escritas para o MSW, onde cada teste começa com estado limpo. Contra o backend real todas dividem uma liga só. Antes disso, a suíte falhava até no `main`: clubes esgotavam (12 na seed, um por teste), o calendário andava e o gate de prontidão travava. Hoje:
- `authenticate` (em `e2e/helpers.ts`) chama `POST /test-support/reset` antes de cadastrar o técnico. O backend apaga todas as tabelas, regrava a seed e esvazia os caches.
- O reset só existe no profile `e2e` (H2 em memória: o save de `backend/data/` não é tocado). Fora dele, a rota responde 404, e o helper falha com uma mensagem dizendo como subir o backend.
- `workers: 1` e sem `fullyParallel` no modo real: dois testes simultâneos resetariam a liga um do outro. A suíte leva ~1,2 min.
- Sem retry no modo real, nem no CI (o mock mantém 2): um teste que só passasse na segunda tentativa esconderia justamente a dependência de ordem e estado que o reset eliminou.
- A rodada de um teste continua no servidor depois que ele acaba (a coroutine sobrevive ao cliente) e chegou a gravar por cima da liga recém-resetada do teste seguinte, na PR da onda 3. Duas travas fecham isso no backend:
  - o `finish` só termina encaixe `InProgress`: depois do reset, o mesmo encaixe volta `Scheduled`, e o stream órfão não vence o claim;
  - o reset espera as finalizações em curso (claim + efeitos) e barra as novas até recriar a liga, pelo `RoundFinalizationGate`.

**Acessibilidade (issue #113, alvo WCAG 2.1 AA):** duas barreiras contra regressão.
- **Lint:** `eslint-plugin-jsx-a11y` (`flatConfigs.recommended`) roda no `npm run lint`. Pega o que é visível no JSX: botão/link sem nome, `onClick` em `div` sem teclado, `img` sem `alt`, `label` sem controle. O plugin (6.10.x) ainda declara peer `eslint ≤ 9`, então o `package.json` tem um `overrides` que o deixa usar o ESLint 10 do projeto. As regras funcionam normalmente; remova o override quando sair uma versão com suporte oficial.
- **E2E:** `e2e/a11y.spec.ts` roda o `@axe-core/playwright` (tags `wcag2a`, `wcag2aa`, `wcag21a`, `wcag21aa`) nas 4 abas do Clube, Escalação, Rodada, Mercado, Tabela, Copa, Histórico e Login, mais a Rodada depois de jogada (feed cheio e sumário). Falha em violações `serious`/`critical` e lista regra e seletores na mensagem. Pega o que só existe renderizado: contraste, `lang`, nome acessível calculado. Roda só contra o MSW; o markup não muda no `e2e:real`.
- **Convenções:** texto secundário usa `text-text-muted` (slate-400), nunca `text-slate-500`/`600` sobre o fundo escuro. Botão só com símbolo (`×`) leva `aria-label`. `<th>` leva `scope="col"`. Gols ao vivo são anunciados por uma região `sr-only` `aria-live="polite"` (`GoalAnnouncer`), não pelo feed inteiro, que narraria cada lance.

**Bug visual em teste manual? Confira num perfil limpo (issue #119).** Extensões do navegador podem mudar o estilo calculado da página. Na #119, o `::backdrop` do `Modal` aparecia oliva e opaco num Chrome 157 com extensões. Mas o mesmo Chrome com perfil limpo, e o Chromium do Playwright, calculavam `oklab(0 0 0 / 0.6)`, o valor certo. Para reproduzir com um perfil limpo, rode o spec com o Chrome do sistema: `launchOptions.executablePath: '/usr/bin/google-chrome'` numa config temporária do Playwright. O `e2e/modal.spec.ts` ficou como guarda de regressão do backdrop.

**Decisão registrada:** WS handlers do MSW são no-op em `setupServer` (`msw/node`). Para validar o stream de partida ao vivo, usa-se Playwright (browser real) com MSW interceptando o `new WebSocket()`.

**Outras decisões:**
- TS strict permanece habilitado nos arquivos de teste — `tsconfig.app.json` os exclui só para evitar contagem no `build`.
- Sem libs extra de assertions (jest-dom já dá `toBeInTheDocument`, `toBeEnabled`, etc.).
- E2E rastreia com `trace: 'retain-on-failure'` + screenshot. Reports em `playwright-report/` (gitignored).

---

## 10. Primeiros passos práticos

1. Criar `contract/openapi.yaml` esboçando os 9 endpoints + schemas (sem precisar implementar nada).
2. `npm create vite@latest frontend -- --template react-ts`
3. Instalar: `@tanstack/react-query`, `msw`, `openapi-typescript`, `tailwindcss`, `react-router-dom`.
4. Configurar Tailwind + ESLint + Prettier + tsconfig strict.
5. Gerar `src/api/generated.d.ts` a partir do contrato.
6. Escrever `client.ts` (wrapper sobre `fetch` que usa os operationIds tipados).
7. Implementar handlers MSW para 2 endpoints simples (`getClub`, `getStandings`) e renderizar dashboard básico.
8. A partir daí, iterar tela por tela.

---

## 11. Segurança: armazenamento do token (risco aceito)

> Origem: review da PR #26 (item **L3 / low**) — issue #31.

O JWT é guardado em `localStorage` sob a chave `gf:token` (ver `src/api/token.ts`).
`localStorage` é **legível por qualquer JavaScript** que rode na origem, então um
**XSS** consegue exfiltrar o token e se passar pelo usuário até ele expirar.

**Decisão: risco aceito.** É o tradeoff padrão de SPA single-page e foi adotado
conscientemente para esta fase do projeto, pelos seguintes motivos:

- GoalFather é hoje um jogo single-player de estudo, sem dados sensíveis nem
  exposição pública em produção.
- A alternativa "correta" (cookie `HttpOnly`) traz custo real: o WebSocket de
  partida (issue #27) já depende de ler o token em JS para anexá-lo no query
  param (`?token=`), porque o browser não envia `Authorization` no handshake de
  WS. Um cookie `HttpOnly` não resolveria esse caso sem mecanismo adicional.
- O vetor de XSS é mitigado na raiz: React escapa conteúdo por padrão, não
  usamos `dangerouslySetInnerHTML`, e dependências entram pelo contrato/tipos —
  não há renderização de HTML arbitrário de terceiros.

**Mitigações já em vigor:**

- Ponto único de acesso ao token (`src/api/token.ts`); nada mais toca o
  `localStorage` para credenciais.
- `401` inesperado limpa a sessão e desloga (issues #28/#29), reduzindo a janela
  de um token vazado.
- Sem `dangerouslySetInnerHTML` e sem injeção de HTML de fontes não confiáveis.

**Alternativas para reavaliar se o app for a produção pública (futuro):**

| Alternativa | Ganho | Custo |
|---|---|---|
| Cookie `HttpOnly` + `SameSite` + CSRF token | Token inacessível a JS → XSS não exfiltra | Backend passa a setar/validar cookie; precisa de proteção CSRF; WS precisa de outro caminho de auth |
| Token em memória + *refresh token* rotativo | Access token nunca persiste; janela de roubo curta | Exige endpoint de refresh, fluxo de silent-renew e re-login ao recarregar a aba |

Enquanto nenhuma dessas for adotada, **este risco permanece formalmente aceito**.

---

## 12. O que NÃO fazer

- Não inventar campos no frontend que não existem no `openapi.yaml`. Se faltar, atualize o contrato primeiro.
- Não chamar `fetch` direto de componentes. Sempre via hooks em `api/queries/`.
- Não duplicar a engine de simulação em `src/` — mocks vivem em `src/mocks/`, e serão descartados.
- Não usar `any`. Se TS não souber, é porque o contrato está incompleto.
- Não criar wrapper "anti-corrupção" sobre os tipos gerados. Use-os direto — esse é o ponto.

---

*Documento de planejamento do frontend — GoalFather · v1.0*
