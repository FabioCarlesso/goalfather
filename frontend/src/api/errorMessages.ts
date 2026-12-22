// Tradução de erros da API para mensagens amigáveis em pt-BR.
// Usado pelo tratamento global de erros do TanStack Query (toast).

import { ApiError } from './client'
import { formatMoney, formatSeats } from '../domain/formatters'
import { formatGameDate } from '../domain/calendar'
import { MIN_STADIUM_EXPANSION_SEATS } from './queries/useExpandStadium'
import type { PreContract, PreContractResult, TransferOfferResult, TransferResult } from '../domain/types'
import { offerStatusLabel, expiryReasonLabel } from '../domain/offers'
import { registrationLimitMessage, windowClosedMessage } from '../domain/transferWindow'
import { preContractLabel, refusalMessage } from '../domain/contractOffers'

/** Mensagens por `code` estável do ErrorResponse (não pela mensagem livre). */
const MESSAGES: Record<string, string> = {
  INSUFFICIENT_FUNDS: 'Caixa insuficiente para a operação.',
  CLUB_NOT_FOUND: 'Clube não encontrado.',
  ROUND_NOT_FOUND: 'Nenhuma rodada disponível.',
  ROUND_ALREADY_FINISHED: 'Esta rodada já foi encerrada.',
  INCOMPLETE_LINEUP: 'Escalação incompleta — preencha os 11 titulares.',
  INVALID_LINEUP: 'Escalação inválida — jogadores fora do elenco.',
  DUPLICATE_PLAYERS: 'Escalação inválida — o mesmo jogador está em mais de uma vaga.',
  TOO_MANY_FOREIGN_PLAYERS: 'Escalação inválida — mais estrangeiros que o limite da competição.',
  INVALID_STADIUM_EXPANSION: `A ampliação mínima é de ${formatSeats(MIN_STADIUM_EXPANSION_SEATS)} assentos.`,
  // Lock otimista do clube (issue #89): nada foi aplicado.
  CLUB_WRITE_CONFLICT: 'O clube foi alterado por outra operação ao mesmo tempo. Confira os dados e tente de novo.',
  OFFER_NOT_FOUND: 'Proposta não encontrada.',
  // Termos pessoais malformados (issue #138).
  INVALID_CONTRACT_OFFER: 'Termos inválidos — salário entre zero e US$ 100 milhões e multa, se houver, positiva.',
  FORBIDDEN: 'Você não é dono do clube desta operação.',
  NOT_FOUND: 'Recurso não encontrado.',
  MALFORMED_REQUEST: 'Requisição inválida — os dados enviados não puderam ser lidos.',
  INVALID_PARAMETER: 'Parâmetro inválido na requisição.',
  INTERNAL_ERROR: 'Erro no servidor. Tente novamente em instantes.',
}

/**
 * 409 do lock otimista do clube (issue #89): nada foi aplicado e o clube em
 * cache ficou velho — quem trata o erro deve recarregá-lo.
 */
export function isClubWriteConflict(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409 && error.body?.code === 'CLUB_WRITE_CONFLICT'
}

/** Converte qualquer erro em uma mensagem legível para exibir ao usuário. */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    const code = error.body?.code
    // O limite vem no `details` (issue #130): a mensagem diz o número sem a UI conhecê-lo.
    const foreignLimit = error.body?.details?.limit
    if (code === 'TOO_MANY_FOREIGN_PLAYERS' && foreignLimit) {
      return `Escalação inválida — no máximo ${foreignLimit} estrangeiros em campo.`
    }
    if (code && MESSAGES[code]) return MESSAGES[code]
    if (error.body?.message) return error.body.message
    if (error.status >= 500) return 'Erro no servidor. Tente novamente em instantes.'
    return `Falha na requisição (HTTP ${error.status}).`
  }
  if (error instanceof Error) {
    // Falha de rede (fetch rejeitado) — backend fora do ar, por exemplo.
    return 'Não foi possível conectar ao servidor.'
  }
  return 'Ocorreu um erro inesperado.'
}

/**
 * Mensagem para as variantes de erro de `TransferResult` (compra/venda),
 * que chegam com HTTP 200 — o resultado de negócio vive no payload.
 */
export function transferErrorMessage(result: Exclude<TransferResult, { type: 'Success' }>): string {
  switch (result.type) {
    case 'InsufficientFunds':
      return `Caixa insuficiente: necessário ${formatMoney(result.required)}, disponível ${formatMoney(result.available)}.`
    case 'SquadFull':
      return `Elenco cheio — limite de ${result.maxSize} jogadores.`
    case 'PlayerNotAvailable':
      return `Jogador #${result.playerId} indisponível.`
    case 'Conflict':
      return 'O clube foi alterado por outra operação ao mesmo tempo — nada foi aplicado. Tente de novo.'
    // Janelas de transferência (issue #137).
    case 'TransferWindowClosed':
      return windowClosedMessage(result.nextOpens)
    case 'TransferLimitReached':
      return registrationLimitMessage(result.limit)
    // Termos pessoais recusados (issue #138).
    case 'PlayerRefused':
      return refusalMessage(result)
    case 'PreContractSigned':
      return preContractSignedMessage(result.preContract)
    case 'MinorInternationalTransfer':
      return minorTransferMessage(result.minAge)
  }
}

/** Ele já se comprometeu com outro clube (issue #141). */
const preContractSignedMessage = (preContract: PreContract): string =>
  `O jogador já está comprometido: ${preContractLabel(preContract)}.`

/** Menor de idade entre países (issue #142): a idade mínima vem do backend. */
export const minorTransferMessage = (minAge: number): string =>
  `Menores de ${minAge} anos não podem se transferir para outro país.`

/** Erros de negócio do pré-contrato (issue #141), que chegam no 200. */
export function preContractErrorMessage(result: Exclude<PreContractResult, { type: 'Signed' }>): string {
  switch (result.type) {
    case 'TooEarly':
      return `Ele só pode assinar pré-contrato a partir de ${formatGameDate(result.eligibleFrom)}.`
    case 'PreContractSigned':
      return preContractSignedMessage(result.preContract)
    case 'MinorInternationalTransfer':
      return minorTransferMessage(result.minAge)
    case 'PlayerRefused':
      return refusalMessage(result)
    case 'PlayerNotAvailable':
      return 'O jogador não está mais no elenco deste clube.'
    case 'SquadFull':
      return `Seu elenco já estará cheio na chegada dele — limite de ${result.maxSize} jogadores.`
    case 'SellerSquadInvalid':
      return result.violation === 'NO_GOALKEEPER'
        ? 'O clube atual ficaria sem goleiro.'
        : `O clube atual ficaria com menos de ${result.minSquadSize} jogadores.`
    case 'TransferWindowClosed':
      return 'A sua federação não tem janela prevista para registrar o jogador.'
    case 'Conflict':
      return 'O clube do jogador foi alterado por outra operação ao mesmo tempo — nada foi aplicado. Tente de novo.'
  }
}

/** De que lado da proposta está quem lê a mensagem. */
export type OfferRole = 'buyer' | 'seller'

/**
 * Mensagem para os erros de negócio das propostas entre técnicos (issue #63),
 * que chegam no 200 como variantes de `TransferOfferResult`. `switch`
 * exaustivo: uma variante nova no contrato quebra a compilação aqui.
 *
 * `role` existe porque as mesmas regras barram os dois lados (revisão do PR
 * #94): "o vendedor não pode ficar sem goleiro" é a frase certa para quem
 * propõe, mas o vendedor que tenta aceitar precisa ler "você".
 */
export function offerErrorMessage(
  result: Exclude<TransferOfferResult, { type: 'Success' }>,
  role: OfferRole,
): string {
  const seller = role === 'seller'
  switch (result.type) {
    case 'InvalidAmount':
      return `A proposta mínima é de ${formatMoney(result.minimum)}.`
    case 'InsufficientFunds':
      return seller
        ? `O comprador não tem mais caixa para esta proposta (disponível ${formatMoney(result.available)}).`
        : `Caixa insuficiente: necessário ${formatMoney(result.required)}, disponível ${formatMoney(result.available)}.`
    case 'SquadFull':
      return seller
        ? `O elenco do comprador está cheio — limite de ${result.maxSize} jogadores.`
        : `Seu elenco está cheio — limite de ${result.maxSize} jogadores.`
    case 'PlayerNotAvailable':
      return seller
        ? 'Este jogador não está mais no seu elenco.'
        : 'O jogador não está mais no elenco do vendedor.'
    case 'BuyerNotHuman':
      return seller
        ? 'O técnico que fez esta proposta deixou o clube — ela não vale mais.'
        : 'Seu clube não tem mais técnico humano.'
    case 'SellerSquadInvalid':
      if (result.violation === 'NO_GOALKEEPER') {
        return seller ? 'Você não pode vender seu último goleiro.' : 'O vendedor não pode ficar sem goleiro.'
      }
      return seller
        ? `Seu elenco não pode ficar com menos de ${result.minSquadSize} jogadores.`
        : `O vendedor não pode ficar com menos de ${result.minSquadSize} jogadores.`
    case 'OfferAlreadyPending':
      return 'Você já tem uma proposta pendente por este jogador — retire-a para mudar o valor.'
    case 'OfferNotPending':
      return `Esta proposta já foi ${offerStatusLabel(result.status).toLowerCase()}.`
    case 'OfferExpired':
      return `Esta proposta expirou: ${expiryReasonLabel(result.reason)}.`
    case 'RoundInProgress':
      return 'Há jogos em andamento agora — tente de novo depois que eles terminarem.'
    case 'Conflict':
      return 'Um dos clubes foi alterado por outra operação ao mesmo tempo — nada foi aplicado. Tente de novo.'
    // Janelas de transferência (issue #137): a janela é a do COMPRADOR.
    case 'TransferWindowClosed':
      return seller
        ? `A janela do comprador está fechada${result.nextOpens ? ` — abre em ${formatGameDate(result.nextOpens)}` : ''}.`
        : windowClosedMessage(result.nextOpens)
    case 'TransferLimitReached':
      return registrationLimitMessage(result.limit)
    case 'PlayerRefused':
      return refusalMessage(result)
    case 'PreContractSigned':
      return preContractSignedMessage(result.preContract)
    case 'MinorInternationalTransfer':
      return minorTransferMessage(result.minAge)
  }
}
