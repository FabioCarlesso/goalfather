// Handlers MSW — implementam o contrato OpenAPI no nível de rede.
// Cada handler casa com um operationId em ../../../contract/openapi.yaml.
// Quando o backend Spring tiver o controller correspondente pronto, basta
// remover/comentar o handler aqui e o app passa a falar com o backend real.

import { ADULT_AGE, careerOnLeaving, solidarityShares } from './internationalTransfers'
import type { SolidarityPayment } from '../domain/types'
import { http, HttpResponse, delay, ws } from 'msw'
import {
  state,
  applyRoundToStandings,
  careerOf,
  isLastSlotOfSeason,
  roundTrainingReports,
  seasonSlots,
  slotRound,
  startNewSeason,
  auth,
  clubOwners,
  userIdFromAuthHeader,
  availableClubInfo,
  materializeClub,
  persistMockAuth,
  TOKEN_PREFIX,
  readinessStatus,
  markRoundReady,
  resetRoundReadiness,
  squadOf,
  evaluateBoards,
  applyBoardTurnover,
  leagueOf,
  leagueAssignments,
  type MockUser,
  type StoredClub,
} from './seed'
import { WORLD_LEAGUES, seasonLabelOf } from './world'
import { mockLibertadores } from './libertadores'
import {
  simulateMatch,
  averageOverall,
  applyRoundFitness,
  applyMedicalTreatment,
  startingEleven,
  effectiveLineupOf,
  applyMatchDiscipline,
  isForeignAt,
  isSuspendedIn,
  NATIONAL_FOREIGN_PLAYER_LIMIT,
  type LineupRules,
  MulberryRng,
  trainSquad,
  gateOf,
  isTicketPriceAllowed,
  DEFAULT_TICKET_PRICE_CENTS,
  MIN_TICKET_PRICE_CENTS,
  MAX_TICKET_PRICE_CENTS,
  SALARY_EVERY_N_ROUNDS,
  MEDICAL_DEPARTMENT_COST_CENTS,
  STADIUM_SEAT_COST_CENTS,
  MIN_STADIUM_EXPANSION_SEATS,
  salePayoutOf,
  marketListingPriceOf,
  contractFor,
  isInFinalSeason,
  marketValueOf,
  aiAskingPriceOf,
  aiSellerDecisionOf,
  releaseClauseOf,
  releasedPlayer,
  playerResponseOf,
  renewalCooldownOf,
  squadReputationOf,
  type ClubStature,
  type Refusal,
  type SquadMember,
  type TeamTactics,
} from './engine'
import { decidesOnPenalties, recordCupRound } from './cup'
import { matchdaySerial } from './calendar'
import { mockClubCallUps, mockNationalTeams } from './nationalTeams'
import { boardStatusOf, forNewManager } from './board'
import { worldNavigationHandlers } from './worldNavigation'
import { advanceOffer, closedOfferResult, isOpen, offerBlocker, OFFER_DEADLINE_SLOTS } from './offers'
import { registrationBlocker, windowBlocker, windowStatus } from './transferWindows'
import { canSignPreContract, duePreContracts, preContractBlocker, preContractStart } from './preContracts'
import type {
  TransferResult,
  TransferWindowStatus,
  Calendar,
  Club,
  ErrorResponse,
  MarketEntry,
  MarketPage,
  MatchEvent,
  RoundEvent,
  RoundFinance,
  RoundMatch,
  PenaltyScore,
  TrainingReport,
  AuthResponse,
  AuthUser,
  AvailableClub,
  WorldCountry,
  TransferOffer,
  TransferOfferResult,
  StreamSpeed,
  Player,
  ContractOffer,
  PlayerRefused,
  PreContractRequest,
  PreContractResult,
  RenewalResult,
} from '../domain/types'
import { isStreamSpeed } from '../domain/streamSpeed'
import { WS_CLOSE_NOT_STARTED, WS_REASON_NOT_STARTED } from '../api/wsProtocol'
import type { components } from '../api/generated'
import { MOCK_LATENCY_MS } from './latency'

type BuyPlayerRequest      = components['schemas']['BuyPlayerRequest']
type SellPlayerRequest     = components['schemas']['SellPlayerRequest']
type LineupRequest         = components['schemas']['LineupRequest']
type ExpandStadiumRequest  = components['schemas']['ExpandStadiumRequest']
type TrainingFocusRequest  = components['schemas']['TrainingFocusRequest']
type TicketPriceRequest    = components['schemas']['TicketPriceRequest']
type CreateOfferRequest    = components['schemas']['CreateOfferRequest']

// ─── WebSocket de partida e rodada ────────────────────────────────────────
// MSW intercepta o construtor global de WebSocket. Quando MatchPage/RoundPage
// abrir `ws://host/ws/(matches|slot)/...`, estes handlers respondem.
const wsProtocol = typeof window !== 'undefined' && window.location.protocol === 'https:'
  ? 'wss:' : 'ws:'
const wsHost = typeof window !== 'undefined' ? window.location.host : 'localhost:5173'
const matchStream = ws.link(`${wsProtocol}//${wsHost}/ws/matches/:id`)
// Encaixe do calendário semanal (issue #125): `/ws/slot/{key}`.
const roundStream = ws.link(`${wsProtocol}//${wsHost}/ws/slot/:key`)

// Ritmo da transmissão (issue #115), espelhando o `StreamSpeed` do backend:
// ms de pausa por minuto simulado. `NORMAL` = 90 minutos em ~7s reais.
// Pacing é do adapter (aqui, o handler), não regra de jogo — por isso não
// mora em engine.ts. Ausente ou inválido → NORMAL, como no servidor.
const MS_PER_MINUTE: Record<StreamSpeed, number> = { SLOW: 160, NORMAL: 80, FAST: 20, INSTANT: 0 }
const msPerMinuteOf = (url: URL): number => {
  const speed = url.searchParams.get('speed')?.toUpperCase()
  return isStreamSpeed(speed) ? MS_PER_MINUTE[speed] : MS_PER_MINUTE.NORMAL
}

/**
 * Tática com que um clube entra em campo (issue #56) — espelha
 * `Club.startingLineup()` do backend: sai da escalação salva, e quem nunca
 * escalou (todos os clubes da IA neste mock) entra EQUILIBRADO em 4-4-2.
 */
const DEFAULT_TACTICS: TeamTactics = { posture: 'BALANCED', formation: '4-4-2' }

/**
 * Elenco que a engine enxerga (id + posição — issue #57): o elenco VIVO do
 * clube, que compras, vendas e propostas alteram. Todo clube do mundo tem
 * elenco desde a issue #131.
 */
const squadInPlay = (clubId: number): SquadMember[] => squadOf(state.clubs[clubId]?.squad ?? [])

/** Força do clube para a engine: overall médio do elenco vivo, com a fadiga. */
const strengthOf = (clubId: number): number => averageOverall(state.clubs[clubId]?.squad ?? [])

const tacticsOf = (clubId: number): TeamTactics => {
  const lineup = state.clubs[clubId]?.lineup
  return {
    posture: lineup?.posture ?? DEFAULT_TACTICS.posture,
    formation: lineup?.formation ?? DEFAULT_TACTICS.formation,
  }
}

/**
 * Clube guardado → `Club` do contrato: acrescenta a escalação efetiva
 * (issue #87) na hora de responder, como o `Club.toDto()` do backend. Toda
 * resposta com clube passa por aqui.
 */
const toClubResponse = (club: StoredClub): Club => ({
  ...club,
  // `foreign` relativo ao clube (issue #130), como `Player.toDto(club)`.
  // `marketValue` com a força da liga do clube (issue #135), como `squadMarketValue`;
  // o "último ano de contrato" (issue #136) pela data do jogo, como o backend.
  squad: club.squad.map((p) => ({
    ...p,
    foreign: isForeignAt(p, club.country.code),
    marketValue: marketValueOf(p, leagueOf(club.id).strength),
    // A multa que VALE no clube (issue #140): a do contrato ou a padrão da IA.
    ...(p.contract
      ? {
          contract: {
            ...p.contract,
            finalSeason: isInFinalSeason(p.contract, state.currentRound.matchday.date),
            canSignPreContract: !p.contract.preContract && canSignPreContract(p.contract, state.currentRound.matchday.date),
            ...withClause(releaseClauseOf(p, club.ownerId == null, leagueOf(club.id).strength)),
          },
        }
      : {}),
  })),
  foreignPlayerLimit: NATIONAL_FOREIGN_PLAYER_LIMIT,
  // Efetiva = a do próximo jogo de LIGA, como no backend.
  ...effectiveLineupOf(club.squad, club.lineup, lineupRulesOf(club, leagueOf(club.id).id)),
})

/** `releaseClause` só quando há multa: o campo é opcional no contrato. */
const withClause = (clause: number | undefined): { releaseClause?: number } =>
  clause === undefined ? {} : { releaseClause: clause }

/** Regras do apito inicial num jogo de [competitionId] (issue #130). */
const lineupRulesOf = (club: StoredClub, competitionId: string): LineupRules<Player> => ({
  suspended: (p) => isSuspendedIn(p, competitionId),
  foreign: (p) => isForeignAt(p, club.country.code),
  foreignLimit: NATIONAL_FOREIGN_PLAYER_LIMIT,
})

// Latência simulada para parecer com rede real (zerada no E2E — ver latency.ts).
const SIMULATED_LATENCY_MS = MOCK_LATENCY_MS

const notFound = (msg: string): ErrorResponse => ({
  code: 'NOT_FOUND',
  message: msg,
})

type AuthBody = components['schemas']['RegisterRequest']

const toAuthUser = (u: MockUser): AuthUser => ({
  id: u.id,
  username: u.username,
  clubId: u.clubId,
  dismissal: u.dismissal ?? null,
})

// ─── Propostas entre técnicos (issue #63) ─────────────────────────────────
// As regras moram em ./offers (espelho de TransferOfferRules.kt); aqui só o
// estado e o HTTP. Clubes da IA também são materializados sob demanda, como
// no getClub — o vendedor da proposta precisa de elenco real.

const forbidden = (): ErrorResponse => ({
  code: 'FORBIDDEN',
  message: 'Você não é dono do clube desta operação',
})

const offerNotFound = (id: number): ErrorResponse => ({
  code: 'OFFER_NOT_FOUND',
  message: `Proposta ${id} não encontrada`,
})

/**
 * Clube por id com o dono de `clubOwners`, a posse PERSISTIDA do mock: depois
 * de um reload o `state.clubs` volta ao seed sem dono, mas o técnico continua
 * sendo dele.
 */
const loadClub = (id: number): StoredClub | undefined => {
  const club = state.clubs[id]
  return club && { ...club, ownerId: clubOwners[id] ?? null }
}

/**
 * Setup da engine para uma partida do calendário: nomes, força e elenco vivos
 * de cada lado e a tática salva (a IA, que nunca escala, entra EQUILIBRADA em
 * 4-4-2). O mesmo para o stream do encaixe e o drill-down, então os dois
 * contam a mesma partida.
 */
const matchSetupOf = (match: RoundMatch) => ({
  matchId:      match.matchId,
  homeName:     match.homeClubName,
  awayName:     match.awayClubName,
  homeStrength: strengthOf(match.homeClubId),
  awayStrength: strengthOf(match.awayClubId),
  homeSquad:    squadInPlay(match.homeClubId),
  awaySquad:    squadInPlay(match.awayClubId),
  homeTactics:  tacticsOf(match.homeClubId),
  awayTactics:  tacticsOf(match.awayClubId),
  decidesOnPenalties: (homeGoals: number, awayGoals: number) =>
    decidesOnPenalties(match.stage, homeGoals, awayGoals),
  homeClubId:   match.homeClubId,
  awayClubId:   match.awayClubId,
})

/** Países do onboarding (issue #131): só ligas com clube, contagens pela liga CORRENTE. */
function worldCountries(): WorldCountry[] {
  const byCountry = new Map<string, WorldCountry>()
  for (const league of WORLD_LEAGUES) {
    const clubIds = Object.keys(leagueAssignments).map(Number).filter((id) => leagueAssignments[id] === league.id)
    if (clubIds.length === 0) continue
    const entry = byCountry.get(league.country.code) ?? { country: league.country, leagues: [] }
    entry.leagues.push({
      id: league.id,
      name: league.name,
      tier: league.tier,
      clubCount: clubIds.length,
      availableClubCount: clubIds.filter((id) => clubOwners[id] == null).length,
      seasonLabel: seasonLabelOf(league, state.currentRound.season),
    })
    byCountry.set(league.country.code, entry)
  }
  return [...byCountry.values()]
    .map((c) => ({ ...c, leagues: [...c.leagues].sort((a, b) => a.tier - b.tier) }))
    .sort((a, b) => a.country.name.localeCompare(b.country.name, 'pt-BR'))
}

const requesterOf = (request: Request): number | null =>
  userIdFromAuthHeader(request.headers.get('Authorization'))

const replaceOffer = (offer: TransferOffer): void => {
  state.offers = state.offers.map((o) => (o.id === offer.id ? offer : o))
}

/**
 * Recusa e retirada: só a proposta muda. `side` diz qual clube o usuário
 * precisa possuir — espelha `TransferOfferService.resolve`.
 */
async function resolveOffer(
  params: Record<string, unknown>,
  request: Request,
  side: (offer: TransferOffer) => number,
  status: TransferOffer['status'],
  // A retirada vale também diante da contraproposta (issue #140); a recusa,
  // só da pendente — espelha `fromPending`/`whileOpen` do domínio.
  allowed: (offer: TransferOffer) => boolean = (o) => o.status.type === 'Pending',
) {
  await delay(SIMULATED_LATENCY_MS)
  const offer = state.offers.find((o) => o.id === Number(params.id))
  if (!offer) return HttpResponse.json(offerNotFound(Number(params.id)), { status: 404 })
  if (loadClub(side(offer))?.ownerId !== requesterOf(request)) {
    return HttpResponse.json(forbidden(), { status: 403 })
  }
  if (!allowed(offer)) return HttpResponse.json(closedOfferResult(offer) satisfies TransferOfferResult)
  const next: TransferOffer = { ...offer, status }
  replaceOffer(next)
  return HttpResponse.json({ type: 'Success', offer: next } satisfies TransferOfferResult)
}

/**
 * Fecha o acordo [offer] pelo valor [amount] — espelha `TransferOfferService.closeDeal`:
 * revalida as regras, move jogador e dinheiro e expira as rivais. É o caminho
 * de toda transferência por proposta: aceite do vendedor, contraproposta
 * aceita, multa paga e decisão da IA na virada (issue #140).
 */
function closeDeal(offer: TransferOffer, amount: number): TransferOfferResult {
  const seller = loadClub(offer.sellerClubId)
  const buyer = loadClub(offer.buyerClubId)
  if (!seller || !buyer) return { type: 'PlayerNotAvailable', playerId: offer.playerId }
  const blocker = offerBlocker(buyer, seller, offer.playerId, amount)
  // Jogador que já saiu do vendedor: a proposta expira na hora (revisão do PR #94).
  if (blocker?.type === 'PlayerNotAvailable') {
    const expired: TransferOffer = { ...offer, status: { type: 'Expired', reason: 'PLAYER_TRANSFERRED' } }
    replaceOffer(expired)
    return closedOfferResult(expired)
  }
  if (blocker) return blocker
  const windowBlock = registrationBlocker(buyer.country, seller.country.code, today(), offer.playerId, registrationsOf(offer.playerId))
  if (windowBlock) return windowBlock

  // Assina os termos que o jogador aceitou na proposta (issue #138).
  const selling = seller.squad.find((p) => p.id === offer.playerId)!
  const player = offer.contract ? signedWith(selling, buyer, offer.contract) : selling
  // Solidariedade (issue #142): a parte do próprio vendedor fica com ele.
  const solidarity = solidarityPaymentsOf(selling, seller, buyer, amount)
  const handedOver = solidarity.reduce((sum, p) => sum + p.amount, 0)
  state.clubs[seller.id] = {
    ...seller,
    cash: seller.cash + amount - handedOver,
    squad: seller.squad.filter((p) => p.id !== player.id),
  }
  state.clubs[buyer.id] = { ...buyer, cash: buyer.cash - amount, squad: [...buyer.squad, player] }
  for (const payment of solidarity) {
    const receiver = state.clubs[payment.receiverClubId]!
    state.clubs[receiver.id] = { ...receiver, cash: receiver.cash + payment.amount }
  }
  state.solidarityPayments = [...solidarity.toReversed(), ...state.solidarityPayments]
  recordRegistration(player.id)
  recordMove(selling, seller.id, buyer.id)

  const accepted: TransferOffer = { ...offer, amount, status: { type: 'Accepted' } }
  state.offers = state.offers.map((o) => {
    if (o.id === offer.id) return accepted
    if (o.playerId === offer.playerId && isOpen(o)) {
      return { ...o, status: { type: 'Expired', reason: 'PLAYER_TRANSFERRED' } }
    }
    return o
  })
  return { type: 'Success', offer: accepted }
}

const roundInProgress = (): TransferOfferResult | null =>
  state.currentRound.status === 'InProgress'
    ? { type: 'RoundInProgress', matchday: state.currentRound.matchday.key }
    : null

/**
 * O clube da IA responde às propostas pendentes na virada do encaixe (issue
 * #140) — espelha `TransferOfferService.decide`. Aceite que esbarra numa
 * regra (comprador sem caixa, janela fechada) vira recusa.
 */
function decideAiOffers(): void {
  for (const offer of state.offers.filter((o) => o.status.type === 'Pending')) {
    const seller = state.clubs[offer.sellerClubId]
    if (!seller || seller.ownerId != null) continue
    const player = seller.squad.find((p) => p.id === offer.playerId)
    if (!player) {
      replaceOffer({ ...offer, status: { type: 'Expired', reason: 'PLAYER_TRANSFERRED' } })
      continue
    }
    const strength = leagueOf(seller.id).strength
    const asking = aiAskingPriceOf(seller, player, marketValueOf(player, strength))
    const decision = aiSellerDecisionOf(asking, offer.amount, releaseClauseOf(player, true, strength))
    switch (decision.type) {
      case 'Accept': {
        const result = closeDeal(offer, offer.amount)
        if (result.type !== 'Success' && result.type !== 'OfferExpired') {
          replaceOffer({ ...offer, status: { type: 'Rejected' } })
        }
        break
      }
      case 'Counter':
        replaceOffer({ ...offer, status: { type: 'Countered', amount: decision.amount }, slotsLeft: OFFER_DEADLINE_SLOTS })
        break
      case 'Reject':
        replaceOffer({ ...offer, status: { type: 'Rejected' } })
        break
    }
  }
}

// --- #137 Janelas de transferência ---
/** A data do relógio do mock: o dia do encaixe corrente, como no backend. */
const today = (): string => state.currentRound.matchday.date

/** Anota que [playerId] entrou num clube hoje — conta para o limite de registros. */
function recordRegistration(playerId: number): void {
  state.registrations[playerId] = [...(state.registrations[playerId] ?? []), today()]
}

/** Anota a troca de clube na carreira (issue #142). `null` = livre, de um lado ou do outro. */
function recordMove(player: Player, from: number | null, to: number | null): void {
  const past = state.careers[player.id] ?? []
  const left = from === null ? past : careerOnLeaving(past, from, player.age)
  state.careers[player.id] = to === null ? left : [...left, { clubId: to, fromAge: player.age }]
}

/** Espelha `TransferOfferService.solidarityPayments`: só os repasses que saem do vendedor. */
function solidarityPaymentsOf(player: Player, seller: StoredClub, buyer: StoredClub, fee: number): SolidarityPayment[] {
  if (seller.country.code === buyer.country.code) return []
  return solidarityShares(state.careers[player.id] ?? [], player.age, seller.id, fee).flatMap((share) => {
    const receiver = state.clubs[share.clubId]
    if (!receiver || receiver.id === seller.id) return []
    return [{
      receiverClubId: receiver.id, receiverClubName: receiver.name,
      playerId: player.id, playerName: player.name,
      sellerClubId: seller.id, sellerClubName: seller.name,
      buyerClubId: buyer.id, buyerClubName: buyer.name,
      amount: share.amount, paidOn: today(),
    }]
  })
}

const registrationsOf = (playerId: number): string[] => state.registrations[playerId] ?? []

// --- #138 Termos pessoais ---
/** O que o jogador enxerga do clube na negociação (espelha `Club.stature`). */
const statureOf = (club: StoredClub): ClubStature => ({
  clubId: club.id,
  reputation: squadReputationOf(club.squad),
  leagueStrength: leagueOf(club.id).strength,
})

const refused = (playerId: number, refusal: Refusal, cooldownUntil?: string): PlayerRefused => ({
  type: 'PlayerRefused',
  playerId,
  ...refusal,
  ...(cooldownUntil ? { cooldownUntil } : {}),
})

/** O jogador com o contrato aceito assinado com [club] a partir de hoje, na temporada corrente. */
const signedWith = (player: Player, club: StoredClub, offer: ContractOffer): Player => ({
  ...player,
  salary: offer.salary,
  contract: {
    ...contractFor(today(), state.currentRound.season, offer.years, club.country.code),
    ...(offer.releaseClause ? { releaseClause: offer.releaseClause } : {}),
  },
})

/**
 * Quem chegou à data do pré-contrato muda de clube, sem taxa (issue #141) —
 * espelha `PreContractService.complete`.
 */
function completePreContracts(): void {
  for (const from of Object.values(state.clubs)) {
    for (const player of duePreContracts(from.squad, today())) {
      const to = loadClub(player.contract!.preContract!.clubId)
      const terms = state.preContractTerms[player.id]
      if (!to || !terms) continue
      const current = state.clubs[from.id]!
      state.clubs[from.id] = { ...current, squad: current.squad.filter((p) => p.id !== player.id) }
      state.clubs[to.id] = { ...to, squad: [...to.squad, signedWith(player, to, terms)] }
      delete state.preContractTerms[player.id]
      recordRegistration(player.id)
      recordMove(player, from.id, to.id)
    }
  }
}

export const handlers = [

  // ─── register (issue #18) ─────────────────────────────────────────────
  http.post('/api/auth/register', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const { username, password } = (await request.json()) as AuthBody
    if (auth.users.some((u) => u.username === username)) {
      return HttpResponse.json(
        { code: 'USERNAME_TAKEN', message: `Username '${username}' já está em uso` } satisfies ErrorResponse,
        { status: 409 },
      )
    }
    const user = { id: auth.nextId++, username, password, clubId: null as number | null }
    auth.users.push(user)
    persistMockAuth()
    const body: AuthResponse = { token: TOKEN_PREFIX + user.id, user: toAuthUser(user) }
    return HttpResponse.json(body, { status: 201 })
  }),

  // ─── login ────────────────────────────────────────────────────────────
  http.post('/api/auth/login', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const { username, password } = (await request.json()) as AuthBody
    const user = auth.users.find((u) => u.username === username && u.password === password)
    if (!user) {
      return HttpResponse.json(
        { code: 'INVALID_CREDENTIALS', message: 'Usuário ou senha inválidos' } satisfies ErrorResponse,
        { status: 401 },
      )
    }
    const body: AuthResponse = { token: TOKEN_PREFIX + user.id, user: toAuthUser(user) }
    return HttpResponse.json(body)
  }),

  // ─── me (restaura sessão) ─────────────────────────────────────────────
  http.get('/api/auth/me', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const userId = userIdFromAuthHeader(request.headers.get('Authorization'))
    const user = userId != null ? auth.users.find((u) => u.id === userId) : undefined
    if (!user) {
      return HttpResponse.json(
        { code: 'UNAUTHORIZED', message: 'Autenticação necessária' } satisfies ErrorResponse,
        { status: 401 },
      )
    }
    return HttpResponse.json(toAuthUser(user))
  }),

  // ─── listWorldCountries (onboarding, issue #131) ──────────────────────
  http.get('/api/world/countries', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(worldCountries())
  }),

  // ─── listAvailableClubs (issues #19 e #131) ───────────────────────────
  // Registrado ANTES de `/api/clubs/:id` para `available` não cair no :id.
  // `competitionId` filtra pela liga corrente; liga inexistente → `[]`.
  // Ordem do contrato: força média decrescente, depois nome.
  http.get('/api/clubs/available', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const competitionId = new URL(request.url).searchParams.get('competitionId')
    const available: AvailableClub[] = Object.entries(clubOwners)
      .filter(([, owner]) => owner == null)
      .map(([id]) => availableClubInfo(Number(id)))
      .filter((club) => competitionId == null || club.competitionId === competitionId)
      .sort((a, b) => b.averageOverall - a.averageOverall || a.name.localeCompare(b.name, 'pt-BR'))
    return HttpResponse.json(available)
  }),

  // ─── claimClub (issue #19) ────────────────────────────────────────────
  http.post('/api/clubs/:id/claim', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const userId = userIdFromAuthHeader(request.headers.get('Authorization'))
    const user = userId != null ? auth.users.find((u) => u.id === userId) : undefined
    if (!user) {
      return HttpResponse.json(
        { code: 'UNAUTHORIZED', message: 'Autenticação necessária' } satisfies ErrorResponse,
        { status: 401 },
      )
    }
    const clubId = Number(params.id)
    if (!(clubId in clubOwners)) {
      return HttpResponse.json(notFound(`Clube ${clubId} não encontrado`), { status: 404 })
    }
    if (clubOwners[clubId] != null) {
      return HttpResponse.json(
        { code: 'CLUB_ALREADY_CLAIMED', message: `Clube ${clubId} já foi reivindicado` } satisfies ErrorResponse,
        { status: 409 },
      )
    }
    clubOwners[clubId] = user.id
    materializeClub(clubId)
    state.clubs[clubId] = { ...state.clubs[clubId]!, ownerId: user.id }
    // Técnico novo não herda a confiança da IA (issue #62).
    const board = state.boards[clubId]
    if (board) state.boards[clubId] = forNewManager(board)
    user.clubId = clubId
    // Clube novo, carreira nova: a demissão anterior deixa de valer (issue #62).
    user.dismissal = null
    persistMockAuth()
    return HttpResponse.json(toAuthUser(user))
  }),

  // ─── getClub ──────────────────────────────────────────────────────────
  http.get('/api/clubs/:id', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const id = Number(params.id)
    // Qualquer clube do mundo: o feed da partida busca o ADVERSÁRIO para
    // nomear os jogadores (issue #84). O dono vem da posse persistida.
    const club = loadClub(id)
    return club
      ? HttpResponse.json(toClubResponse(club))
      : HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
  }),

  // --- #137 Janelas de transferência ---
  http.get('/api/clubs/:id/transfer-window', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const club = loadClub(Number(params.id))
    return club
      ? HttpResponse.json(windowStatus(club.country.code, today()) satisfies TransferWindowStatus)
      : HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
  }),

  // --- #134 Seleções ---
  // ─── getClubCallUps / getNationalTeams (datas FIFA, issue #134) ───────
  http.get('/api/clubs/:id/call-ups', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const club = loadClub(Number(params.id))
    return club
      ? HttpResponse.json(mockClubCallUps(club.id, club.name, club.squad))
      : HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
  }),

  http.get('/api/national-teams', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(mockNationalTeams())
  }),

  // ─── getBoardStatus (diretoria, issue #62) ────────────────────────────
  http.get('/api/clubs/:id/board', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const status = boardStatusOf(clubId, state.boards[clubId], state.standings)
    return status
      ? HttpResponse.json(status)
      : HttpResponse.json(
          { code: 'BOARD_NOT_FOUND', message: `Clube ${clubId} sem meta da diretoria` } satisfies ErrorResponse,
          { status: 404 },
        )
  }),

  // ─── saveLineup ───────────────────────────────────────────────────────
  http.post('/api/clubs/:id/lineup', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const club = state.clubs[clubId]
    if (!club) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })

    const body = (await request.json()) as LineupRequest
    // Mesma regra do backend (issue #80): um jogador não ocupa duas vagas.
    const duplicated = [...new Set(body.playerIds.filter((id, i) => body.playerIds.indexOf(id) !== i))]
    if (duplicated.length > 0) {
      return HttpResponse.json(
        {
          code: 'DUPLICATE_PLAYERS',
          message: `Jogadores repetidos na escalação: [${duplicated.join(', ')}]`,
          details: { playerIds: duplicated.join(',') },
        } satisfies ErrorResponse,
        { status: 400 },
      )
    }
    // Limite de estrangeiros (issue #130), espelhando o SaveLineupService.
    const foreigners = body.playerIds.filter((id) => {
      const p = club.squad.find((q) => q.id === id)
      return p !== undefined && isForeignAt(p, club.country.code)
    })
    if (foreigners.length > NATIONAL_FOREIGN_PLAYER_LIMIT) {
      return HttpResponse.json(
        {
          code: 'TOO_MANY_FOREIGN_PLAYERS',
          message: `Escalação com ${foreigners.length} estrangeiros; o limite é ${NATIONAL_FOREIGN_PLAYER_LIMIT}`,
          details: { playerIds: foreigners.join(','), limit: String(NATIONAL_FOREIGN_PLAYER_LIMIT) },
        } satisfies ErrorResponse,
        { status: 400 },
      )
    }
    state.clubs[clubId] = { ...club, lineup: body }
    return new HttpResponse(null, { status: 204 })
  }),

  // ─── expandStadium ────────────────────────────────────────────────────
  http.post('/api/clubs/:id/stadium/expand', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const club = state.clubs[clubId]
    if (!club) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })

    const body = (await request.json()) as ExpandStadiumRequest
    // Mesmo piso do backend (issue #79): sem ele, negativo virava caixa grátis.
    if (body.additionalSeats < MIN_STADIUM_EXPANSION_SEATS) {
      return HttpResponse.json(
        {
          code: 'INVALID_STADIUM_EXPANSION',
          message: `Ampliação mínima de ${MIN_STADIUM_EXPANSION_SEATS} assentos (pedido: ${body.additionalSeats})`,
        } satisfies ErrorResponse,
        { status: 400 },
      )
    }
    const totalCost = body.additionalSeats * STADIUM_SEAT_COST_CENTS

    if (club.cash < totalCost) {
      return HttpResponse.json(
        { code: 'INSUFFICIENT_FUNDS', message: 'Caixa insuficiente para ampliar' } satisfies ErrorResponse,
        { status: 402 },
      )
    }

    const updated: StoredClub = {
      ...club,
      cash: club.cash - totalCost,
      stadiumCapacity: club.stadiumCapacity + body.additionalSeats,
    }
    state.clubs[clubId] = updated
    return HttpResponse.json(toClubResponse(updated))
  }),

  // ─── treatSquad (departamento médico, issue #54) ──────────────────────
  http.post('/api/clubs/:id/medical', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const club = state.clubs[clubId]
    if (!club) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })

    if (club.cash < MEDICAL_DEPARTMENT_COST_CENTS) {
      return HttpResponse.json(
        {
          code: 'INSUFFICIENT_FUNDS',
          message: 'Caixa insuficiente para o departamento médico',
        } satisfies ErrorResponse,
        { status: 402 },
      )
    }

    const updated: StoredClub = {
      ...club,
      cash: club.cash - MEDICAL_DEPARTMENT_COST_CENTS,
      squad: applyMedicalTreatment(club.squad),
    }
    state.clubs[clubId] = updated
    return HttpResponse.json(toClubResponse(updated))
  }),

  // ─── setTrainingFocus (treino semanal, issue #58) ─────────────────────
  http.post('/api/clubs/:id/training', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const club = state.clubs[clubId]
    if (!club) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })

    // Só registra a decisão — o efeito entra na virada da rodada, como no
    // backend (`SetTrainingFocusService` grava, `PlayRoundService` aplica).
    const body = (await request.json()) as TrainingFocusRequest
    const updated: StoredClub = { ...club, trainingFocus: body.focus }
    state.clubs[clubId] = updated
    return HttpResponse.json(toClubResponse(updated))
  }),

  // ─── setTicketPrice (preço do ingresso, issue #59) ────────────────────
  // PUT, não POST: é a substituição idempotente de um ajuste do clube.
  http.put('/api/clubs/:id/ticket-price', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const clubId = Number(params.id)
    const club = state.clubs[clubId]
    if (!club) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })

    const body = (await request.json()) as TicketPriceRequest
    if (!isTicketPriceAllowed(body.ticketPriceCents)) {
      return HttpResponse.json(
        {
          code: 'TICKET_PRICE_OUT_OF_RANGE',
          message: `Preço ${body.ticketPriceCents} fora da faixa permitida ` +
            `(${MIN_TICKET_PRICE_CENTS}..${MAX_TICKET_PRICE_CENTS} centavos)`,
        } satisfies ErrorResponse,
        { status: 400 },
      )
    }

    // Só registra o preço — o efeito entra na bilheteria da próxima rodada em
    // casa, como no backend (`SetTicketPriceService` grava, `PlayRoundService`
    // aplica).
    const updated: StoredClub = { ...club, ticketPriceCents: body.ticketPriceCents }
    state.clubs[clubId] = updated
    return HttpResponse.json(toClubResponse(updated))
  }),

  // ─── listMarket ───────────────────────────────────────────────────────
  // Busca paginada no pool de livres (issue #139), como `search` do backend:
  // filtros opcionais, ordenação com desempate por nome e id, página a partir de 0.
  http.get('/api/market', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const url = new URL(request.url)
    const param = (name: string) => url.searchParams.get(name)
    const num = (name: string) => (param(name) === null ? undefined : Number(param(name)))
    const sort = param('sort') ?? 'price'
    const dir = param('dir') ?? 'asc'
    const page = num('page') ?? 0
    const size = num('size') ?? 20
    if (!['price', 'value', 'overall', 'age'].includes(sort) || !['asc', 'desc'].includes(dir) || page < 0 || size < 1 || size > 100) {
      return HttpResponse.json(
        { code: 'INVALID_MARKET_QUERY', message: 'parâmetros de busca inválidos' } satisfies ErrorResponse,
        { status: 400 },
      )
    }
    const normalize = (text: string) => text.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase()
    const needle = normalize((param('q') ?? '').trim())
    const [minAge, maxAge, minValue, maxValue, maxPrice] = ['minAge', 'maxAge', 'minValue', 'maxValue', 'maxPrice'].map(num)

    // Fora de elenco, o valor de referência do mercado (issue #135).
    const valued = state.market.map((e) => ({ ...e, player: { ...e.player, marketValue: marketValueOf(e.player) } }))
    const key = (e: MarketEntry): number =>
      sort === 'value' ? e.player.marketValue : sort === 'overall' ? e.player.overall : sort === 'age' ? e.player.age : e.price
    const sign = dir === 'asc' ? 1 : -1
    const matching = valued
      .filter((e) => !param('position') || e.player.position === param('position'))
      .filter((e) => !param('nationality') || e.player.nationality.code === param('nationality'))
      .filter((e) => (minAge === undefined || e.player.age >= minAge) && (maxAge === undefined || e.player.age <= maxAge))
      .filter((e) => (minValue === undefined || e.player.marketValue >= minValue) && (maxValue === undefined || e.player.marketValue <= maxValue))
      .filter((e) => maxPrice === undefined || e.price <= maxPrice)
      .filter((e) => normalize(e.player.name).includes(needle))
      .toSorted((a, b) => sign * (key(a) - key(b)) || a.player.name.localeCompare(b.player.name) || a.player.id - b.player.id)

    const body: MarketPage = {
      items: matching.slice(page * size, page * size + size),
      page,
      size,
      totalItems: matching.length,
      totalPages: Math.max(1, Math.ceil(matching.length / size)),
    }
    return HttpResponse.json(body)
  }),

  // ─── buyPlayer ────────────────────────────────────────────────────────
  http.post('/api/market/buy', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const body = (await request.json()) as BuyPlayerRequest
    const club = state.clubs[body.clubId]
    const entry = state.market.find((e) => e.player.id === body.playerId)

    if (!club || !entry) {
      const result: TransferResult = { type: 'PlayerNotAvailable', playerId: body.playerId }
      return HttpResponse.json(result)
    }
    // Menor estrangeiro livre só assina no próprio país (issue #142).
    if (entry.player.age < ADULT_AGE && isForeignAt(entry.player, club.country.code)) {
      return HttpResponse.json(
        { type: 'MinorInternationalTransfer', playerId: body.playerId, minAge: ADULT_AGE } satisfies TransferResult,
      )
    }
    // Janela e limite de registros (issue #137); do mercado não há país de origem.
    const windowBlock = registrationBlocker(club.country, null, today(), body.playerId, registrationsOf(body.playerId))
    if (windowBlock) return HttpResponse.json(windowBlock satisfies TransferResult)
    if (club.cash < entry.price) {
      const result: TransferResult = {
        type: 'InsufficientFunds',
        available: club.cash,
        required: entry.price,
      }
      return HttpResponse.json(result)
    }
    if (club.squad.length >= 25) {
      const result: TransferResult = { type: 'SquadFull', maxSize: 25 }
      return HttpResponse.json(result)
    }
    // Termos pessoais (issue #138): o livre não tem clube atual, então sem degrau.
    const refusal = playerResponseOf(entry.player, body.contract, statureOf(club), null)
    if (refusal) return HttpResponse.json(refused(body.playerId, refusal) satisfies TransferResult)

    // Livre do mercado → contratado com os termos que ele aceitou.
    const signed = signedWith(entry.player, club, body.contract)
    const updatedClub: StoredClub = {
      ...club,
      cash: club.cash - entry.price,
      squad: [...club.squad, signed],
    }
    state.clubs[body.clubId] = updatedClub
    state.market = state.market.filter((e) => e.player.id !== body.playerId)
    recordRegistration(body.playerId)
    recordMove(entry.player, null, body.clubId)

    const result: TransferResult = { type: 'Success', club: toClubResponse(updatedClub), player: signed }
    return HttpResponse.json(result)
  }),

  // ─── sellPlayer ───────────────────────────────────────────────────────
  http.post('/api/market/sell', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const body = (await request.json()) as SellPlayerRequest
    const club = state.clubs[body.clubId]
    if (!club) {
      return HttpResponse.json(
        { type: 'PlayerNotAvailable', playerId: body.playerId } satisfies TransferResult,
      )
    }
    const player = club.squad.find((p) => p.id === body.playerId)
    if (!player) {
      return HttpResponse.json(
        { type: 'PlayerNotAvailable', playerId: body.playerId } satisfies TransferResult,
      )
    }
    const preContract = player.contract?.preContract
    if (preContract) {
      return HttpResponse.json({ type: 'PreContractSigned', playerId: player.id, preContract } satisfies TransferResult)
    }
    // Venda rápida só na janela do vendedor (issue #137).
    const windowBlock = windowBlocker(club.country.code, null, today())
    if (windowBlock) return HttpResponse.json(windowBlock satisfies TransferResult)

    const updatedClub: StoredClub = {
      ...club,
      // Venda: 60% do valor NO CLUBE; anúncio: 125% do de referência (issue #135).
      cash: club.cash + salePayoutOf(marketValueOf(player, leagueOf(club.id).strength)),
      squad: club.squad.filter((p) => p.id !== body.playerId),
    }
    state.clubs[body.clubId] = updatedClub
    // Preço do valor de referência; anunciado, o jogador é livre (issue #136).
    const listed = releasedPlayer(player)
    recordMove(player, body.clubId, null)
    state.market = [...state.market, { player: listed, price: marketListingPriceOf(marketValueOf(player)) }]

    return HttpResponse.json(
      { type: 'Success', club: toClubResponse(updatedClub), player: listed } satisfies TransferResult,
    )
  }),

  // ─── renewContract (issue #138) ───────────────────────────────────────
  // Espelha `RenewContractService`: esfriamento, resposta do jogador (sem
  // degrau, piso no salário atual) e o contrato novo recomeçando hoje.
  http.post('/api/clubs/:id/players/:playerId/renewal', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const club = loadClub(Number(params.id))
    if (!club) return HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
    if (club.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })
    const offer = (await request.json()) as ContractOffer
    const playerId = Number(params.playerId)
    const player = club.squad.find((p) => p.id === playerId)
    if (!player) return HttpResponse.json({ type: 'PlayerNotAvailable', playerId } satisfies RenewalResult)

    // Já assinou com outro clube (issue #141): não renova mais.
    const preContract = player.contract?.preContract
    if (preContract) {
      return HttpResponse.json({ type: 'PreContractSigned', playerId, preContract } satisfies RenewalResult)
    }

    const talksKey = `${playerId}:${club.id}`
    const coolingUntil = state.contractTalks[talksKey]
    if (coolingUntil && today() < coolingUntil) {
      return HttpResponse.json({ type: 'TalksCoolingDown', playerId, until: coolingUntil } satisfies RenewalResult)
    }
    const stature = statureOf(club)
    const refusal = playerResponseOf(player, offer, stature, stature)
    if (refusal) {
      const until = renewalCooldownOf(offer, refusal, player.salary, today())
      if (until) state.contractTalks[talksKey] = until
      return HttpResponse.json(refused(playerId, refusal, until) satisfies RenewalResult)
    }
    const renewed = signedWith(player, club, offer)
    const updated: StoredClub = { ...club, squad: club.squad.map((p) => (p.id === playerId ? renewed : p)) }
    state.clubs[club.id] = updated
    const response = toClubResponse(updated).squad.find((p) => p.id === playerId)!
    return HttpResponse.json({ type: 'Renewed', player: response } satisfies RenewalResult)
  }),

  // ─── signPreContract (issue #141) ─────────────────────────────────────
  // Espelha `PreContractService.sign`: `:id` é o clube que oferece.
  http.post('/api/clubs/:id/pre-contracts', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const body = (await request.json()) as PreContractRequest
    const { playerId } = body
    const buyer = loadClub(Number(params.id))
    if (!buyer) return HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
    if (buyer.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })
    const current = loadClub(body.currentClubId)
    if (!current) return HttpResponse.json(notFound(`Clube ${body.currentClubId} não encontrado`), { status: 404 })

    const incoming = Object.values(state.clubs)
      .flatMap((c) => c.squad)
      .filter((p) => p.contract?.preContract?.clubId === buyer.id).length
    const blocker = preContractBlocker(buyer, current, playerId, incoming, today())
    if (blocker) return HttpResponse.json(blocker satisfies PreContractResult)
    const player = current.squad.find((p) => p.id === playerId)!
    const contract = player.contract!
    const effectiveFrom = preContractStart(contract.end, buyer.country.code, current.country.code)
    if (!effectiveFrom) return HttpResponse.json({ type: 'TransferWindowClosed' } satisfies PreContractResult)
    const refusal = playerResponseOf(player, body.contract, statureOf(buyer), statureOf(current))
    if (refusal) return HttpResponse.json(refused(playerId, refusal) satisfies PreContractResult)

    const committed: Player = {
      ...player,
      contract: { ...contract, preContract: { clubId: buyer.id, clubName: buyer.name, effectiveFrom } },
    }
    const updated: StoredClub = { ...current, squad: current.squad.map((p) => (p.id === playerId ? committed : p)) }
    state.clubs[current.id] = updated
    state.preContractTerms[playerId] = body.contract
    const response = toClubResponse(updated).squad.find((p) => p.id === playerId)!
    return HttpResponse.json({ type: 'Signed', player: response } satisfies PreContractResult)
  }),

  // ─── listClubOffers (issue #63) ───────────────────────────────────────
  http.get('/api/clubs/:id/offers', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const club = loadClub(Number(params.id))
    if (!club) return HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
    if (club.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })
    const mine = state.offers.filter((o) => o.buyerClubId === club.id || o.sellerClubId === club.id)
    return HttpResponse.json(mine.slice(0, 50))
  }),

  // ─── listSolidarityPayments (issue #142) ──────────────────────────────
  http.get('/api/clubs/:id/solidarity-payments', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const club = loadClub(Number(params.id))
    if (!club) return HttpResponse.json(notFound(`Clube ${params.id} não encontrado`), { status: 404 })
    if (club.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })
    const mine = state.solidarityPayments.filter((p) => p.receiverClubId === club.id || p.sellerClubId === club.id)
    return HttpResponse.json(mine.slice(0, 50))
  }),

  // ─── createOffer (issue #63) ──────────────────────────────────────────
  http.post('/api/offers', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const body = (await request.json()) as CreateOfferRequest
    const buyer = loadClub(body.buyerClubId)
    const seller = loadClub(body.sellerClubId)
    if (!buyer || !seller) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })
    if (buyer.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })

    const blocker = offerBlocker(buyer, seller, body.playerId, body.amount)
    if (blocker) return HttpResponse.json(blocker satisfies TransferOfferResult)
    // Janela do COMPRADOR, com o país do vendedor como origem (issue #137).
    const windowBlock = registrationBlocker(buyer.country, seller.country.code, today(), body.playerId, registrationsOf(body.playerId))
    if (windowBlock) return HttpResponse.json(windowBlock satisfies TransferOfferResult)
    // Uma pendente por comprador × jogador (revisão do PR #94).
    const duplicate = state.offers.find((o) =>
      o.buyerClubId === buyer.id && o.playerId === body.playerId && isOpen(o))
    if (duplicate) {
      return HttpResponse.json({ type: 'OfferAlreadyPending', offerId: duplicate.id } satisfies TransferOfferResult)
    }

    const player = seller.squad.find((p) => p.id === body.playerId)!
    // Termos pessoais (issue #138): o jogador responde já na criação.
    const refusal = playerResponseOf(player, body.contract, statureOf(buyer), statureOf(seller))
    if (refusal) return HttpResponse.json(refused(player.id, refusal) satisfies TransferOfferResult)
    // Multa paga (issue #140): o clube não decide, e o acordo fecha agora.
    const clause = releaseClauseOf(player, seller.ownerId == null, leagueOf(seller.id).strength)
    const paysClause = clause !== undefined && body.amount >= clause
    const busy = paysClause ? roundInProgress() : null
    if (busy) return HttpResponse.json(busy)
    const offer: TransferOffer = {
      id: state.nextOfferId++,
      buyerClubId: buyer.id,
      buyerClubName: buyer.name,
      sellerClubId: seller.id,
      sellerClubName: seller.name,
      playerId: player.id,
      playerName: player.name,
      amount: body.amount,
      slotsLeft: OFFER_DEADLINE_SLOTS,
      status: { type: 'Pending' },
      contract: body.contract,
    }
    state.offers = [offer, ...state.offers]
    if (paysClause) return HttpResponse.json(closeDeal(offer, offer.amount))
    return HttpResponse.json({ type: 'Success', offer } satisfies TransferOfferResult)
  }),

  // ─── acceptOffer (issue #63) ──────────────────────────────────────────
  // Espelha `TransferOfferService.accept`: revalida as regras, move jogador e
  // dinheiro e expira as rivais. O mock é single-thread — a corrida entre
  // aceites só existe (e só é testada) no backend.
  http.post('/api/offers/:id/accept', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const offer = state.offers.find((o) => o.id === Number(params.id))
    if (!offer) return HttpResponse.json(offerNotFound(Number(params.id)), { status: 404 })
    const seller = loadClub(offer.sellerClubId)
    const buyer = loadClub(offer.buyerClubId)
    if (!seller || !buyer) return HttpResponse.json(notFound('Clube não encontrado'), { status: 404 })
    if (seller.ownerId !== requesterOf(request)) return HttpResponse.json(forbidden(), { status: 403 })
    if (offer.status.type !== 'Pending') return HttpResponse.json(closedOfferResult(offer) satisfies TransferOfferResult)
    const busy = roundInProgress()
    if (busy) return HttpResponse.json(busy)
    return HttpResponse.json(closeDeal(offer, offer.amount))
  }),

  // ─── acceptCounterOffer (issue #140) ──────────────────────────────────
  // O comprador aceita o valor pedido pelo clube da IA.
  http.post('/api/offers/:id/accept-counter', async ({ params, request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const offer = state.offers.find((o) => o.id === Number(params.id))
    if (!offer) return HttpResponse.json(offerNotFound(Number(params.id)), { status: 404 })
    if (loadClub(offer.buyerClubId)?.ownerId !== requesterOf(request)) {
      return HttpResponse.json(forbidden(), { status: 403 })
    }
    if (offer.status.type !== 'Countered') return HttpResponse.json(closedOfferResult(offer) satisfies TransferOfferResult)
    const busy = roundInProgress()
    if (busy) return HttpResponse.json(busy)
    return HttpResponse.json(closeDeal(offer, offer.status.amount))
  }),

  // ─── rejectOffer / withdrawOffer (issue #63) ──────────────────────────
  http.post('/api/offers/:id/reject', ({ params, request }) =>
    resolveOffer(params, request, (o) => o.sellerClubId, { type: 'Rejected' })),

  http.post('/api/offers/:id/withdraw', ({ params, request }) =>
    resolveOffer(params, request, (o) => o.buyerClubId, { type: 'Withdrawn' }, isOpen)),

  // ─── getStandings ─────────────────────────────────────────────────────
  http.get('/api/league/standings', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(state.standings)
  }),

  // ─── getSeasonHistory / getClubCareer / getSeasonRecord ───────────────
  // A rota do clube vem ANTES de `/history/:season`: o MSW casa na ordem de
  // registro, e `:season` engoliria o literal `club`.
  http.get('/api/league/history', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(state.history)
  }),

  http.get('/api/league/history/club/:clubId', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const career = careerOf(Number(params.clubId), state.history)
    if (!career) {
      return HttpResponse.json(
        { code: 'CAREER_NOT_FOUND', message: `Clube ${params.clubId} sem temporada encerrada` } satisfies ErrorResponse,
        { status: 404 },
      )
    }
    return HttpResponse.json(career)
  }),

  http.get('/api/league/history/:season', async ({ params }) => {
    await delay(SIMULATED_LATENCY_MS)
    const season = Number(params.season)
    const record = state.history.find((r) => r.season === season)
    if (!record) {
      return HttpResponse.json(
        { code: 'SEASON_RECORD_NOT_FOUND', message: `Temporada ${season} não encerrada` } satisfies ErrorResponse,
        { status: 404 },
      )
    }
    return HttpResponse.json(record)
  }),

  // ─── streamMatch (WebSocket) ──────────────────────────────────────────
  // Mapeia para o endpoint Spring `/ws/matches/{id}` que emitirá o mesmo
  // schema MatchEvent via Flow → WebSocketSession (Fase 3 do backend).
  matchStream.addEventListener('connection', ({ client, params }) => {
    const matchId = Number(params.id)
    const msPerMinute = msPerMinuteOf(client.url)
    // Gate de prontidão (issue #151), como o `PlayMatchService`: partida do
    // encaixe corrente ainda `Scheduled` não é transmitida — senão o
    // drill-down seria uma prévia do resultado. Partida fora do encaixe
    // corrente segue o modo standalone do mock.
    const inCurrent = state.currentRound.matches.some((m) => m.matchId === matchId)
    if (inCurrent && state.currentRound.status === 'Scheduled') {
      client.close(WS_CLOSE_NOT_STARTED, WS_REASON_NOT_STARTED)
      return
    }
    // A partida do encaixe corrente é contada como no stream do encaixe (mesmo
    // setup, mesmo matchId → mesmos lances). Fora dele, o modo standalone
    // encena a 1ª partida do encaixe com o matchId pedido.
    const match = state.currentRound.matches.find((m) => m.matchId === matchId) ?? state.currentRound.matches[0]
    if (!match) {
      client.close(1011, 'Nenhuma partida no encaixe corrente')
      return
    }
    const setup = { ...matchSetupOf(match), matchId }

    let cancelled = false
    client.addEventListener('close', () => { cancelled = true })

    void (async () => {
      let lastMinute = 0
      for (const event of simulateMatch(setup)) {
        if (cancelled) return
        const wait = Math.max(0, (event.minute - lastMinute) * msPerMinute)
        if (wait > 0) await delay(wait)
        if (cancelled) return
        client.send(JSON.stringify(event satisfies MatchEvent))
        lastMinute = event.minute
      }
      // Gap antes do close para o cliente processar o FullTime — o MSW pode
      // engolir o último send se o close vier colado (mesmo cuidado do
      // roundStream). Passou a importar quando o FullTime virou portador do
      // sumário da partida (issue #57).
      await delay(50)
      if (cancelled) return
      client.close(1000, 'Partida encerrada')
    })()
  }),

  // ─── getCup (issue #61) ───────────────────────────────────────────────
  // Só a copa da temporada corrente existe no mock; temporada anterior ou
  // liga sem copa → 404, como no backend.
  // --- #132 Libertadores --- (retrato estático, ver ./libertadores)
  http.get('/api/libertadores', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const season = new URL(request.url).searchParams.get('season')
    const edition = mockLibertadores()
    if (season != null && Number(season) !== edition.season) {
      return HttpResponse.json(
        { code: 'LIBERTADORES_NOT_FOUND', message: `Temporada ${season} sem Libertadores` } satisfies ErrorResponse,
        { status: 404 },
      )
    }
    return HttpResponse.json(edition)
  }),

  http.get('/api/league/cup', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const season = new URL(request.url).searchParams.get('season')
    const cup = state.cup
    if (!cup || (season != null && Number(season) !== cup.season)) {
      return HttpResponse.json(
        { code: 'CUP_NOT_FOUND', message: season ? `Temporada ${season} sem copa` : 'Nenhuma copa disputada' } satisfies ErrorResponse,
        { status: 404 },
      )
    }
    return HttpResponse.json(cup)
  }),

  // ─── getCalendar (issue #125) ─────────────────────────────────────────
  // Encaixe corrente + próximo jogo do clube. Busca no encaixe corrente (se
  // ainda não acabou) e nas datas seguintes da temporada; da copa, só a fase
  // corrente é conhecida — a mesma regra do `SeasonPlan.nextMatchOf`.
  http.get('/api/league/calendar', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const round = state.currentRound
    const clubId = Number(new URL(request.url).searchParams.get('clubId') ?? NaN)
    const calendarResponse: Calendar = { current: round.matchday, season: round.season }
    if (Number.isNaN(clubId)) return HttpResponse.json(calendarResponse)

    const involves = (m: RoundMatch) => m.homeClubId === clubId || m.awayClubId === clubId
    const inPlay = round.status !== 'Finished'
    const here = inPlay ? round.matches.find(involves) : undefined
    if (here) return HttpResponse.json({ ...calendarResponse, nextMatch: { matchday: round.matchday, match: here } })

    const slots = seasonSlots(round.season)
    const from = slots.findIndex((s) => s.matchday.key === round.matchday.key)
    let cupKnown = !(inPlay && round.matches.some((m) => m.stage.type === 'Cup'))
    for (const slot of slots.slice(from + 1)) {
      const isCup = slot.stage.type === 'Cup'
      if (isCup && !cupKnown) continue
      const upcoming = slotRound(slot, round.season)
      const match = upcoming.matches.find(involves)
      if (match) return HttpResponse.json({ ...calendarResponse, nextMatch: { matchday: slot.matchday, match } })
      if (isCup) cupKnown = false
    }
    return HttpResponse.json(calendarResponse)
  }),

  // ─── getCurrentRound ──────────────────────────────────────────────────
  http.get('/api/league/round/current', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(state.currentRound)
  }),

  // ─── getRoundReadiness (issue #20) ────────────────────────────────────
  http.get('/api/league/round/readiness', async () => {
    await delay(SIMULATED_LATENCY_MS)
    return HttpResponse.json(readinessStatus(state.currentRound.matchday.key))
  }),

  // ─── markRoundReady (issue #20) ───────────────────────────────────────
  http.post('/api/league/round/ready', async ({ request }) => {
    await delay(SIMULATED_LATENCY_MS)
    const userId = userIdFromAuthHeader(request.headers.get('Authorization'))
    if (userId == null) {
      return HttpResponse.json(
        { code: 'UNAUTHORIZED', message: 'Autenticação necessária' } satisfies ErrorResponse,
        { status: 401 },
      )
    }
    markRoundReady(state.currentRound.matchday.key, userId)
    return HttpResponse.json(readinessStatus(state.currentRound.matchday.key))
  }),

  // ─── playRound ────────────────────────────────────────────────────────
  http.post('/api/league/round/play', async () => {
    await delay(SIMULATED_LATENCY_MS)
    if (state.currentRound.status === 'Finished') {
      const err: ErrorResponse = {
        code: 'ROUND_ALREADY_FINISHED',
        message: 'Rodada já encerrada — atualize para a próxima.',
      }
      return HttpResponse.json(err, { status: 409 })
    }
    // Gate de liga compartilhada (issues #20/#45): o mesmo `canStart` que o
    // mock devolve em `GET /round/readiness` — a regra mora em `readinessStatus`
    // (issue #98), não é repetida aqui.
    const status = readinessStatus(state.currentRound.matchday.key)
    if (!status.canStart) {
      const err: ErrorResponse = {
        code: 'ROUND_NOT_READY',
        message: `Aguardando técnicos: ${status.pendingUsernames.join(', ')}`,
        details: {
          ready: String(status.readyCount),
          total: String(status.totalCount),
          pending: status.pendingUsernames.join(','),
          secondsRemaining: status.secondsRemaining != null ? String(status.secondsRemaining) : '',
        },
      }
      return HttpResponse.json(err, { status: 409 })
    }
    state.currentRound = { ...state.currentRound, status: 'InProgress' }
    return HttpResponse.json({ matchday: state.currentRound.matchday.key })
  }),

  // ─── streamRound (WebSocket multiplexado) ─────────────────────────────
  // Espelha o endpoint Spring `/ws/slot/{key}` (issue #125), que emite o
  // `Flow<RoundEvent>` do encaixe coordenando N partidas simultâneas.
  roundStream.addEventListener('connection', ({ client, params }) => {
    const key = String(params.key)
    const msPerMinute = msPerMinuteOf(client.url)
    const round = state.currentRound
    if (round.matchday.key !== key) {
      client.close(1011, `Encaixe ${key} não está corrente`)
      return
    }
    // Gate de prontidão no stream (issue #151), como no backend: encaixe ainda
    // não liberado pelo `POST /round/play` não simula — um único
    // `RoundNotStarted` e close normal, sem tocar no estado.
    if (round.status === 'Scheduled') {
      const notStarted: RoundEvent = { type: 'RoundNotStarted' }
      client.send(JSON.stringify(notStarted))
      // Pequeno gap antes do close, como o backend: fechar na mesma volta
      // do event loop descartava a mensagem no cliente.
      void delay(50).then(() => client.close(1000, WS_REASON_NOT_STARTED))
      return
    }

    // Pré-computa todos os eventos de todas as partidas e ordena por minuto.
    // Cada partida usa o próprio matchId como seed do RNG, então a sequência
    // é determinística por rodada+partida.
    type Tagged = { matchId: number; event: MatchEvent }
    const allEvents: Tagged[] = []
    const finalScores = new Map<number, { home: number; away: number }>()
    // Disputas de pênaltis dos jogos de copa (issue #61), por partida.
    const shootouts = new Map<number, PenaltyScore>()
    // Liga e copa podem dividir o encaixe (issue #125): mata-mata é por partida.
    const hasCup = round.matches.some((m) => m.stage.type === 'Cup')
    const leagueClubs = new Set(
      round.matches.filter((m) => m.stage.type === 'League').flatMap((m) => [m.homeClubId, m.awayClubId]),
    )

    for (const match of round.matches) {
      if (!state.clubs[match.homeClubId] || !state.clubs[match.awayClubId]) continue
      for (const event of simulateMatch(matchSetupOf(match))) {
        allEvents.push({ matchId: match.matchId, event })
        if (event.type === 'FullTime') {
          finalScores.set(match.matchId, { home: event.homeGoals, away: event.awayGoals })
        } else if (event.type === 'PenaltyShootout') {
          shootouts.set(match.matchId, { home: event.homeScore, away: event.awayScore })
        }
      }
    }
    // Estável por minuto — eventos de minutos iguais saem juntos (sensação
    // de "vários estádios ao mesmo tempo").
    allEvents.sort((a, b) => a.event.minute - b.event.minute)

    let cancelled = false
    client.addEventListener('close', () => { cancelled = true })

    void (async () => {
      let lastMinute = 0
      for (const { matchId, event } of allEvents) {
        if (cancelled) return
        const wait = Math.max(0, (event.minute - lastMinute) * msPerMinute)
        if (wait > 0) await delay(wait)
        if (cancelled) return
        const update: RoundEvent = { type: 'MatchUpdate', matchId, event }
        client.send(JSON.stringify(update))
        lastMinute = event.minute
      }

      // Atualiza estado da rodada com placares finais e fecha a tabela.
      const finishedMatches: RoundMatch[] = round.matches.map((m) => {
        const score = finalScores.get(m.matchId)
        const penalties = shootouts.get(m.matchId)
        return score
          ? {
              ...m, status: 'Finished', homeGoals: score.home, awayGoals: score.away, minute: 90,
              ...(penalties ? { penalties } : {}),
            }
          : m
      })
      state.currentRound = { ...round, status: 'Finished', matches: finishedMatches }
      state.playedRounds.push(state.currentRound)

      // Data de copa (issue #61): resultados (com pênaltis) vão para a chave,
      // que avança e devolve o prêmio de quem passou em campo.
      let cupPrizes = new Map<number, number>()
      if (hasCup && state.cup) {
        const outcome = recordCupRound(state.cup, state.currentRound)
        state.cup = outcome.cup
        cupPrizes = outcome.prizes
      }
      // A mesma rodada é aplicada à tabela de cada divisão — só os jogos da
      // divisão em questão contam (issue #47).
      state.standings = state.standings.map((table) =>
        applyRoundToStandings(state.currentRound, table))
      // Rodada de LIGA mexe na confiança da diretoria (issue #62).
      // Só as divisões que jogaram: a que folga fica com a confiança parada.
      if (leagueClubs.size > 0) evaluateBoards(state.standings, leagueClubs)

      // Rodada consumida: zera a prontidão para a próxima começar limpa (issue #20).
      resetRoundReadiness(round.matchday.key)

      // Balanço financeiro da rodada (issue #4) — espelha computeFinances do
      // backend. Bilheteria só para mandantes; folha salarial a cada N rodadas
      // DE LIGA (data de copa não cobra — issue #61); prêmio da copa a quem avançou.
      // Por clube desde o encaixe misto (issue #125): paga quem joga, neste
      // encaixe, uma rodada de liga que é "mês" de salário.
      const payroll = new Set(
        round.matches
          .filter((m) => m.stage.type === 'League' && m.stage.matchday % SALARY_EVERY_N_ROUNDS === 0)
          .flatMap((m) => [m.homeClubId, m.awayClubId]),
      )
      const homeIds = new Set(round.matches.map((m) => m.homeClubId))
      const finances: RoundFinance[] = round.matches
        .flatMap((m) => [m.homeClubId, m.awayClubId])
        .map((clubId) => {
          const club = state.clubs[clubId]
          const capacity = club?.stadiumCapacity ?? 0
          const salaries = payroll.has(clubId) ? (club?.squad ?? []).reduce((s, p) => s + p.salary, 0) : 0
          // Preço do ingresso do clube (issue #59): quem definiu US$ 24 precisa
          // ver esses US$ 24 no extrato.
          const price = club?.ticketPriceCents ?? DEFAULT_TICKET_PRICE_CENTS
          const home = homeIds.has(clubId) ? gateOf(capacity, strengthOf(clubId), price) : null
          // Rombo da folha não coberto pelo caixa+bilheteria (issue #23).
          const revenue = home?.revenue ?? 0
          const cupPrize = cupPrizes.get(clubId) ?? 0
          return {
            clubId,
            ticketRevenue: revenue,
            salariesPaid: salaries,
            deficit: Math.max(0, salaries - revenue - cupPrize - (club?.cash ?? 0)),
            ticketPrice: price,
            attendance: home?.attendance ?? 0,
            cupPrize,
          }
        })

      // Estatísticas, forma física, disciplina, treino e caixa de TODO clube
      // a partir dos eventos da rodada — espelha o PlayRoundService do backend
      // (issues #2, #4, #54, #58 e #130). Ids de jogador são únicos no mundo,
      // então um mapa só serve a todos os elencos.
      const goals = new Map<number, number>()
      const yellow = new Map<number, number>()
      const red = new Map<number, number>()
      // Lesão carrega a duração sorteada pela engine; duas na mesma rodada,
      // vale o afastamento mais longo (issue #54).
      const injuries = new Map<number, number>()
      for (const { event } of allEvents) {
        if (event.type === 'Goal') {
          goals.set(event.scorerId, (goals.get(event.scorerId) ?? 0) + 1)
        } else if (event.type === 'Card') {
          const target = event.red ? red : yellow
          target.set(event.playerId, (target.get(event.playerId) ?? 0) + 1)
        } else if (event.type === 'Injury') {
          injuries.set(event.playerId, Math.max(injuries.get(event.playerId) ?? 0, event.roundsOut))
        }
      }
      const cards = new Map(
        [...new Set([...yellow.keys(), ...red.keys()])].map((id) => [
          id,
          { yellow: yellow.get(id) ?? 0, red: red.get(id) ?? 0 },
        ]),
      )
      // Extrato do treino da semana (issue #58), um por clube.
      const trainingReports: TrainingReport[] = []
      const serial = matchdaySerial(round.matchday)

      for (const club of Object.values(state.clubs)) {
        const finance = finances.find((f) => f.clubId === club.id)
        const cashDelta = finance ? finance.ticketRevenue + finance.cupPrize - finance.salariesPaid : 0
        // Titulares = escalação salva revalidada (lesionado fora, reserva apto
        // assume), exatamente como `Club.startingLineup()` do backend. Quem não
        // entrou em campo (eliminado ou de folga na copa) descansa o elenco todo.
        const match = round.matches.find((m) => m.homeClubId === club.id || m.awayClubId === club.id)
        // Sem os suspensos da competição do jogo e dentro do limite de
        // estrangeiros (issue #130).
        const starterIds = match
          ? startingEleven(club.squad, club.lineup?.playerIds, lineupRulesOf(club, match.competitionId))
          : new Set<number>()
        const rested = applyRoundFitness(
          club.squad,
          starterIds,
          new MulberryRng(serial * 1000 + club.id),
          injuries,
          // Lesão conta jogos do clube (issue #125).
          match !== undefined,
        )
        const withStats = rested.map((p) => ({
          ...p,
          goals: p.goals + (goals.get(p.id) ?? 0),
          yellowCards: p.yellowCards + (yellow.get(p.id) ?? 0),
          redCards: p.redCards + (red.get(p.id) ?? 0),
        }))
        // Suspensão por cartões (issue #130): só na competição do jogo.
        let disciplined = withStats
        if (match) {
          const after = applyMatchDiscipline(
            withStats, match.competitionId, match.competitionName, cards, state.pendingYellows,
          )
          disciplined = after.squad
          state.pendingYellows = after.pending
        }
        // Semana de treino no foco escolhido (issue #58), DEPOIS do desgaste:
        // o elenco cansa na rodada e é o foco que decide se a semana repõe
        // forma física ou desenvolve atributo. Seed própria, como no backend.
        const trained = trainSquad(disciplined, club.trainingFocus, new MulberryRng(serial * 7919 + club.id))
        trainingReports.push({ clubId: club.id, focus: club.trainingFocus, events: trained.events })
        state.clubs[club.id] = {
          ...club,
          cash: Math.max(0, club.cash + cashDelta),
          squad: trained.squad,
        }
      }

      // Tabelas finais desta temporada (capturadas antes de eventual reset).
      const finalStandings = state.standings
      // Fim da temporada = último encaixe do CALENDÁRIO (liga + copa, issues #61/#125).
      const seasonEnded = isLastSlotOfSeason()

      // Pequeno gap antes do RoundFinished para o cliente processar os
      // ultimos FullTime (MSW WS pode entregar fora de ordem se close vier
      // colado nos sends).
      await delay(50)
      if (cancelled) return

      if (seasonEnded) {
        // Fim de temporada (issue #11): emite SeasonFinished ANTES do
        // RoundFinished (mesma ordem do backend) e abre a próxima temporada
        // com promoção/rebaixamento aplicados (issue #47).
        const elite = finalStandings.find((t) => t.division === 1) ?? finalStandings[0]!
        // Campeão da copa capturado ANTES da virada, que sorteia a copa nova.
        const cupChampion = state.cup?.champion
        // Veredito da diretoria (issue #62) ANTES da virada, que fixa as metas
        // da temporada nova.
        const boardReviews = applyBoardTurnover(round.season, finalStandings)
        // A virada roda ANTES do evento: é ela que produz as aposentadorias
        // (issue #55), que viajam junto do campeão.
        const { retirements, youthPromotions } = startNewSeason(round.season + 1, finalStandings)
        const seasonFin: RoundEvent = {
          type: 'SeasonFinished',
          season: round.season,
          champion: elite.rows[0]!,
          standings: finalStandings,
          retirements,
          youthPromotions,
          ...(cupChampion ? { cupChampion } : {}),
          boardReviews,
        }
        client.send(JSON.stringify(seasonFin))
      } else {
        // Avança para a próxima rodada (cliente busca via getCurrentRound depois)
        state.currentRound = state.nextRound()
      }

      // Pré-contratos (issue #141): quem chegou à data muda de clube, antes das propostas.
      completePreContracts()

      // Prazo das propostas entre técnicos (issue #63), DEPOIS de avançar o
      // calendário, como no backend (revisão do PR #94); quem perdeu o jogador
      // do vendedor expira na hora.
      state.offers = state.offers.map((o) => advanceOffer(
        o,
        state.clubs[o.sellerClubId]?.squad.some((p) => p.id === o.playerId) ?? true,
      ))
      // Janela do comprador fechada na data nova (issue #137): a pendente expira.
      state.offers = state.offers.map((o) => {
        const buyer = state.clubs[o.buyerClubId]
        const seller = state.clubs[o.sellerClubId]
        const closed = isOpen(o) && buyer && seller &&
          windowBlocker(buyer.country.code, seller.country.code, today()) != null
        return closed ? { ...o, status: { type: 'Expired', reason: 'WINDOW_CLOSED' } } : o
      })
      // Clube da IA responde às propostas (issue #140), depois do prazo e da janela.
      decideAiOffers()

      // Extrato de TODOS os clubes do mundo, como o backend — inclusive de
      // quem folgou ou já caiu na copa (review do PR #78).
      const training: TrainingReport[] = roundTrainingReports(...trainingReports)
      const finished: RoundEvent = {
        type: 'RoundFinished',
        standings: finalStandings,
        finances,
        training,
      }
      client.send(JSON.stringify(finished))

      // Gap para o cliente processar RoundFinished antes do close
      await delay(50)
      client.close(1000, 'Rodada encerrada')
    })()
  }),

  // ─── Navegação pelo mundo (issue #133) ────────────────────────────────
  ...worldNavigationHandlers,
]
