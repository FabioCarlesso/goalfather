// Apresentação das propostas de transferência (issue #63; clubes da IA desde a
// #140). Só rótulos e filtros de exibição — as regras (prazo, elenco mínimo,
// caixa, decisão da IA) são do backend.

import type { ExpiryReason, OfferStatus, TransferOffer } from './types'

/** Rótulo do estado da proposta — `switch` exaustivo sobre o `oneOf` do contrato. */
export function offerStatusLabel(status: OfferStatus): string {
  switch (status.type) {
    case 'Pending':   return 'Pendente'
    case 'Countered': return 'Contraproposta'
    case 'Accepted':  return 'Aceita'
    case 'Rejected':  return 'Recusada'
    case 'Withdrawn': return 'Retirada'
    case 'Expired':   return 'Expirada'
  }
}

export function expiryReasonLabel(reason: ExpiryReason): string {
  switch (reason) {
    case 'DEADLINE':           return 'o prazo acabou sem resposta'
    case 'PLAYER_TRANSFERRED': return 'o jogador deixou o clube vendedor'
    case 'MANAGER_LEFT':       return 'o técnico de um dos clubes deixou o cargo'
    case 'WINDOW_CLOSED':      return 'a janela de transferências do comprador fechou'
  }
}

export const isPendingOffer = (offer: TransferOffer): boolean => offer.status.type === 'Pending'

/**
 * Negociação viva (issue #140): esperando o vendedor (`Pending`) ou o comprador
 * responder à contraproposta do clube da IA (`Countered`).
 */
export const isOpenOffer = (offer: TransferOffer): boolean =>
  offer.status.type === 'Pending' || offer.status.type === 'Countered'

/** Propostas que o clube RECEBEU (ele é o vendedor). */
export const receivedOffers = (offers: TransferOffer[], clubId: number): TransferOffer[] =>
  offers.filter((o) => o.sellerClubId === clubId)

/** Propostas que o clube ENVIOU (ele é o comprador). */
export const sentOffers = (offers: TransferOffer[], clubId: number): TransferOffer[] =>
  offers.filter((o) => o.buyerClubId === clubId)

/** Quantas propostas recebidas aguardam resposta — o número do badge. */
export const pendingReceivedCount = (offers: TransferOffer[], clubId: number): number =>
  receivedOffers(offers, clubId).filter(isPendingOffer).length
