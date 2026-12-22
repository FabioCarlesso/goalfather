import { describe, expect, it } from 'vitest'
import {
  advanceOffer,
  expireOffersOf,
  afterRound,
  closedOfferResult,
  offerBlocker,
  squadViolationAfterSale,
  MIN_OFFER_CENTS,
  type OfferClub,
} from './offers'
import type { Player, Position, TransferOffer } from '../domain/types'
import { aiAskingPriceOf, aiSellerDecisionOf, marketValueOf, releaseClauseOf } from './engine'

// Espelho das regras de TransferOfferRules.kt (issue #63) — os mesmos casos do
// TransferOfferRulesTest, para o mock não divergir do backend.

const player = (id: number, position: Position = 'MF'): Player => ({
  id, name: `P${id}`, position, overall: 75, pace: 75, shooting: 75, passing: 75, defending: 75,
  stamina: 100, salary: 10_000_00, age: 25, goals: 0, yellowCards: 0, redCards: 0,
  availability: { type: 'Available' }, suspensions: [], star: false,
})

/** Goleiro (id 1) + linha. */
const squad = (size: number, goalkeepers = 1): Player[] =>
  Array.from({ length: size }, (_, i) => player(i + 1, i < goalkeepers ? 'GK' : 'MF'))

describe('regras de proposta do mock (issue #63)', () => {
  it('vendedor não fica com menos de 11 nem sem o último goleiro', () => {
    expect(squadViolationAfterSale(squad(12), 5)).toBeNull()
    expect(squadViolationAfterSale(squad(11), 5)).toBe('TOO_FEW_PLAYERS')
    expect(squadViolationAfterSale(squad(14), 1)).toBe('NO_GOALKEEPER')
    expect(squadViolationAfterSale(squad(14, 0), 3)).toBeNull()
  })

  const buyer: OfferClub = { id: 1, cash: 1_000_000_00, squad: squad(11), ownerId: 10 }
  const seller: OfferClub = { id: 2, cash: 0, squad: squad(13), ownerId: 20 }

  it('segue a ordem de checagem do backend', () => {
    expect(offerBlocker(buyer, seller, 5, 500_000_00)).toBeNull()
    expect(offerBlocker(buyer, seller, 5, MIN_OFFER_CENTS - 1)).toEqual({ type: 'InvalidAmount', minimum: MIN_OFFER_CENTS })
    expect(offerBlocker(buyer, seller, 999, 500_000_00)).toEqual({ type: 'PlayerNotAvailable', playerId: 999 })
    // Clube da IA negocia desde a issue #140.
    expect(offerBlocker(buyer, { ...seller, ownerId: null }, 5, 500_000_00)).toBeNull()
    expect(offerBlocker({ ...buyer, ownerId: null }, seller, 5, 500_000_00)).toEqual({ type: 'BuyerNotHuman', clubId: 1 })
    expect(offerBlocker({ ...buyer, cash: 1 }, seller, 5, 500_000_00))
      .toEqual({ type: 'InsufficientFunds', available: 1, required: 500_000_00 })
    expect(offerBlocker(buyer, { ...seller, squad: squad(11) }, 5, 500_000_00))
      .toEqual({ type: 'SellerSquadInvalid', violation: 'TOO_FEW_PLAYERS', minSquadSize: 11 })
  })

  const offer: TransferOffer = {
    id: 7, buyerClubId: 1, buyerClubName: 'A', sellerClubId: 2, sellerClubName: 'B',
    playerId: 5, playerName: 'P5', amount: 500_000_00, slotsLeft: 2, status: { type: 'Pending' },
  }

  it('o prazo anda uma rodada e a última expira por DEADLINE', () => {
    expect(afterRound(offer)).toMatchObject({ slotsLeft: 1, status: { type: 'Pending' } })
    expect(afterRound(afterRound(offer))).toMatchObject({ slotsLeft: 0, status: { type: 'Expired', reason: 'DEADLINE' } })
    const accepted: TransferOffer = { ...offer, status: { type: 'Accepted' } }
    expect(afterRound(accepted)).toBe(accepted)
  })

  it('a virada expira a proposta cujo jogador saiu do vendedor (revisão do PR #94)', () => {
    expect(advanceOffer(offer, false)).toMatchObject({ status: { type: 'Expired', reason: 'PLAYER_TRANSFERRED' } })
    expect(advanceOffer(offer, true)).toEqual(afterRound(offer))
    const rejected: TransferOffer = { ...offer, status: { type: 'Rejected' } }
    expect(advanceOffer(rejected, false)).toBe(rejected)
  })

  it('a demissão expira as pendentes do clube, dos dois lados (revisão do PR #94)', () => {
    const asSeller: TransferOffer = { ...offer, id: 8, buyerClubId: 3, sellerClubId: 1 }
    const others: TransferOffer = { ...offer, id: 9, buyerClubId: 3, sellerClubId: 4 }
    const accepted: TransferOffer = { ...offer, id: 10, status: { type: 'Accepted' } }
    const after = expireOffersOf([offer, asSeller, others, accepted], 1)
    expect(after.map((o) => o.status)).toEqual([
      { type: 'Expired', reason: 'MANAGER_LEFT' },
      { type: 'Expired', reason: 'MANAGER_LEFT' },
      { type: 'Pending' },
      { type: 'Accepted' },
    ])
  })

  it('proposta resolvida explica por que não aceita mais comando', () => {
    expect(closedOfferResult({ ...offer, status: { type: 'Expired', reason: 'DEADLINE' } }))
      .toEqual({ type: 'OfferExpired', offerId: 7, reason: 'DEADLINE' })
    expect(closedOfferResult({ ...offer, status: { type: 'Rejected' } }))
      .toEqual({ type: 'OfferNotPending', offerId: 7, status: { type: 'Rejected' } })
  })

  it('contraproposta é negociação viva: anda no prazo e a demissão a expira (issue #140)', () => {
    const countered: TransferOffer = { ...offer, status: { type: 'Countered', amount: 600_000_00 } }
    expect(afterRound(countered)).toMatchObject({ slotsLeft: 1, status: { type: 'Countered' } })
    expect(expireOffersOf([countered], 1)[0].status).toEqual({ type: 'Expired', reason: 'MANAGER_LEFT' })
  })
})

describe('vendedor da IA no mock (issue #140)', () => {
  const contract = { start: '2026-01-01', end: '2028-12-31', finalSeason: false }
  const member = (id: number, overall: number): Player =>
    ({ ...player(id), overall, salary: 1_000_00, contract })
  // 12 meias; o 12 (overall 60) é o reserva.
  const seller = { cash: 1_000_000_00, squad: [...Array.from({ length: 11 }, (_, i) => member(i + 1, 80)), member(12, 60)] }
  const reserve = seller.squad[11]

  it('reserva com muita reposição pede menos que o valor; titular pede mais', () => {
    // 11 colegas na posição: 0,9 do valor.
    expect(aiAskingPriceOf(seller, reserve, 100_000_00)).toBe(90_000_00)
    expect(aiAskingPriceOf(seller, seller.squad[0], 100_000_00)).toBe(117_000_00)
  })

  it('decide pelas faixas do pedido, e a multa obriga a aceitar', () => {
    expect(aiSellerDecisionOf(100_000_00, 100_000_00, undefined)).toEqual({ type: 'Accept' })
    expect(aiSellerDecisionOf(100_000_00, 80_000_00, undefined)).toEqual({ type: 'Counter', amount: 100_000_00 })
    expect(aiSellerDecisionOf(100_000_00, 50_000_00, undefined)).toEqual({ type: 'Reject' })
    expect(aiSellerDecisionOf(100_000_00, 50_000_00, 50_000_00)).toEqual({ type: 'Accept' })
  })

  it('multa: a do contrato, a padrão da IA, ou nenhuma para o técnico humano', () => {
    expect(releaseClauseOf({ ...reserve, contract: { ...contract, releaseClause: 7_000_00 } }, true, 70)).toBe(7_000_00)
    expect(releaseClauseOf(reserve, false, 70)).toBeUndefined()
    const clause = releaseClauseOf(reserve, true, 70)!
    expect(clause).toBeGreaterThanOrEqual(marketValueOf(reserve, 70) * 3)
    expect(clause % 100_00).toBe(0)
  })
})
