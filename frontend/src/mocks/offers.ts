// Propostas no mock (issue #63; vendedor da IA desde a #140) — espelho de
// domain/rules/TransferOfferRules.kt e das transições de TransferOffer.kt.
// Descartável junto do resto do mock quando o backend for o único alvo.

import { ADULT_AGE, isMinorInternational } from './internationalTransfers'
import type { Country, Player, TransferOffer, TransferOfferResult } from '../domain/types'

export const OFFER_DEADLINE_SLOTS = 3
export const MIN_OFFER_CENTS = 200_00
export const MIN_SQUAD_SIZE = 11
export const MAX_SQUAD_SIZE = 25

type Rejection = Exclude<TransferOfferResult, { type: 'Success' }>

/** O mínimo de clube que as regras enxergam. */
export interface OfferClub {
  id: number
  cash: number
  squad: Player[]
  ownerId?: number | null
  country?: Pick<Country, 'code'>
}

/** Espelha `squadViolationAfterSale`: o goleiro só conta quando é ELE que sai. */
export function squadViolationAfterSale(squad: Player[], playerId: number): 'TOO_FEW_PLAYERS' | 'NO_GOALKEEPER' | null {
  const sold = squad.find((p) => p.id === playerId)
  const remaining = squad.filter((p) => p.id !== playerId)
  if (remaining.length < MIN_SQUAD_SIZE) return 'TOO_FEW_PLAYERS'
  if (sold?.position === 'GK' && !remaining.some((p) => p.position === 'GK')) return 'NO_GOALKEEPER'
  return null
}

/** Espelha `offerBlocker`, na mesma ordem de checagem. */
export function offerBlocker(buyer: OfferClub, seller: OfferClub, playerId: number, amount: number): Rejection | null {
  if (amount < MIN_OFFER_CENTS) return { type: 'InvalidAmount', minimum: MIN_OFFER_CENTS }
  const target = seller.squad.find((p) => p.id === playerId)
  if (buyer.id === seller.id || !target) return { type: 'PlayerNotAvailable', playerId }
  // Menor de idade entre países (issue #142).
  if (isMinorInternational(target, seller.country?.code, buyer.country?.code)) {
    return { type: 'MinorInternationalTransfer', playerId, minAge: ADULT_AGE }
  }
  // Pré-contrato com um terceiro (issue #141); o próprio destino pode antecipar a chegada.
  const preContract = target.contract?.preContract
  if (preContract && preContract.clubId !== buyer.id) return { type: 'PreContractSigned', playerId, preContract }
  if (buyer.ownerId == null) return { type: 'BuyerNotHuman', clubId: buyer.id }
  if (buyer.cash < amount) return { type: 'InsufficientFunds', available: buyer.cash, required: amount }
  if (buyer.squad.length >= MAX_SQUAD_SIZE) return { type: 'SquadFull', maxSize: MAX_SQUAD_SIZE }
  // Clube da IA: quem já está de saída não conta para o elenco mínimo (issue #141).
  const lasting = seller.squad.filter((p) => seller.ownerId != null || !p.contract?.preContract || p.id === playerId)
  const violation = squadViolationAfterSale(lasting, playerId)
  if (violation) return { type: 'SellerSquadInvalid', violation, minSquadSize: MIN_SQUAD_SIZE }
  return null
}

/**
 * Negociação viva (issue #140): esperando o vendedor ou o comprador responder
 * à contraproposta — espelha `TransferOffer.isOpen`.
 */
export const isOpen = (offer: TransferOffer): boolean =>
  offer.status.type === 'Pending' || offer.status.type === 'Countered'

/** Espelha `TransferOffer.afterSlot`: um encaixe a menos; o último expira. */
export function afterRound(offer: TransferOffer): TransferOffer {
  if (!isOpen(offer)) return offer
  return offer.slotsLeft <= 1
    ? { ...offer, slotsLeft: 0, status: { type: 'Expired', reason: 'DEADLINE' } }
    : { ...offer, slotsLeft: offer.slotsLeft - 1 }
}

/**
 * Espelha `TransferOffer.advance`: jogador fora do elenco do vendedor expira a
 * proposta na virada; senão, o prazo anda (revisão do PR #94).
 */
export function advanceOffer(offer: TransferOffer, playerStillWithSeller: boolean): TransferOffer {
  if (!isOpen(offer)) return offer
  return playerStillWithSeller
    ? afterRound(offer)
    : { ...offer, status: { type: 'Expired', reason: 'PLAYER_TRANSFERRED' } }
}

/**
 * Espelha a demissão do backend (revisão do PR #94): as pendentes que envolvem
 * [clubId] expiram por `MANAGER_LEFT`, dos dois lados.
 */
export function expireOffersOf(offers: TransferOffer[], clubId: number): TransferOffer[] {
  return offers.map((o) =>
    isOpen(o) && (o.buyerClubId === clubId || o.sellerClubId === clubId)
      ? { ...o, status: { type: 'Expired', reason: 'MANAGER_LEFT' } }
      : o)
}

/** Erro de quem age sobre proposta que já não está pendente (espelha `closed`). */
export function closedOfferResult(offer: TransferOffer): Rejection {
  return offer.status.type === 'Expired'
    ? { type: 'OfferExpired', offerId: offer.id, reason: offer.status.reason }
    : { type: 'OfferNotPending', offerId: offer.id, status: offer.status }
}
