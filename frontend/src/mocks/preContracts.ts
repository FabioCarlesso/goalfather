// --- #141 Pré-contrato ---
// Espelho, no mock, de domain/rules/PreContractRules.kt. Descartável junto do
// resto do mock quando o backend for o único alvo.

import type { Contract, Player, PreContractResult } from '../domain/types'
import { MAX_SQUAD_SIZE, MIN_SQUAD_SIZE, squadViolationAfterSale, type OfferClub } from './offers'
import { ADULT_AGE, isMinorInternational } from './internationalTransfers'
import { windowBlocker } from './transferWindows'

export const PRE_CONTRACT_DAYS = 180

const addDays = (iso: string, days: number): string => {
  const date = new Date(`${iso}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + days)
  return date.toISOString().slice(0, 10)
}

export const preContractEligibleFrom = (contract: Pick<Contract, 'end'>): string =>
  addDays(contract.end, -PRE_CONTRACT_DAYS)

/** Só o prazo: faltam 180 dias ou menos. Datas ISO comparam como texto. */
export const canSignPreContract = (contract: Pick<Contract, 'end'>, today: string): boolean =>
  preContractEligibleFrom(contract) <= today && today <= contract.end

/** Primeiro dia de janela do comprador depois do término; `undefined` = federação sem calendário. */
export function preContractStart(contractEnd: string, buyer: string, origin: string): string | undefined {
  const free = addDays(contractEnd, 1)
  const block = windowBlocker(buyer, origin, free)
  if (!block) return free
  return block.type === 'TransferWindowClosed' ? block.nextOpens : undefined
}

/** Espelha `preContractBlocker`, na mesma ordem de checagem. */
export function preContractBlocker(
  buyer: OfferClub,
  current: OfferClub,
  playerId: number,
  incoming: number,
  today: string,
): Exclude<PreContractResult, { type: 'Signed' }> | null {
  const player = current.squad.find((p) => p.id === playerId)
  const contract = player?.contract
  if (!contract || buyer.id === current.id) return { type: 'PlayerNotAvailable', playerId }
  if (isMinorInternational(player, current.country?.code, buyer.country?.code)) {
    return { type: 'MinorInternationalTransfer', playerId, minAge: ADULT_AGE }
  }
  if (contract.preContract) return { type: 'PreContractSigned', playerId, preContract: contract.preContract }
  if (!canSignPreContract(contract, today)) {
    return { type: 'TooEarly', playerId, eligibleFrom: preContractEligibleFrom(contract) }
  }
  const staying = buyer.squad.filter((p) => p.contract && !p.contract.preContract && p.contract.end > contract.end)
  if (staying.length + incoming >= MAX_SQUAD_SIZE) return { type: 'SquadFull', maxSize: MAX_SQUAD_SIZE }
  if (current.ownerId != null) return null
  const violation = squadViolationAfterSale(current.squad.filter((p) => !p.contract?.preContract), playerId)
  return violation ? { type: 'SellerSquadInvalid', violation, minSquadSize: MIN_SQUAD_SIZE } : null
}

/** Quem deste elenco muda de clube em [today]. */
export const duePreContracts = (squad: Player[], today: string): Player[] =>
  squad.filter((p) => p.contract?.preContract && p.contract.preContract.effectiveFrom <= today)
