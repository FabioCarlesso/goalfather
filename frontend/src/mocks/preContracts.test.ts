import { describe, expect, it } from 'vitest'
import type { Contract, Player, PreContract } from '../domain/types'
import { contractTurnover, MulberryRng } from './engine'
import { offerBlocker, type OfferClub } from './offers'
import { canSignPreContract, duePreContracts, preContractBlocker, preContractEligibleFrom, preContractStart } from './preContracts'

// Espelho do PreContractRulesTest (issue #141), para o mock não divergir do backend.

const END = '2026-12-31'
const FIRST_DAY = '2026-07-04'

const contract = (end = END, preContract?: PreContract): Contract => ({
  start: '2026-01-01', end, finalSeason: false, canSignPreContract: false, ...(preContract ? { preContract } : {}),
})

const player = (id: number, c: Contract = contract('2099-12-31')): Player => ({
  id, name: `P${id}`, position: id % 100 === 1 ? 'GK' : 'MF', overall: 70, pace: 70, shooting: 70, passing: 70, defending: 70,
  stamina: 100, salary: 10_000_00, age: 25, goals: 0, yellowCards: 0, redCards: 0,
  availability: { type: 'Available' }, suspensions: [], star: false, contract: c,
})

const signedWith = (clubId: number): PreContract => ({ clubId, clubName: `Clube ${clubId}`, effectiveFrom: '2027-01-04' })
const squad = (base: number, size: number): Player[] => Array.from({ length: size }, (_, i) => player(base + i + 1))

const buyer: OfferClub = { id: 1, cash: 1_000_000_00, squad: squad(100, 12), ownerId: 7 }
/** Clube da IA com o 202 em fim de contrato. */
const current = (size = 14, preContract?: PreContract): OfferClub => ({
  id: 2, cash: 0, ownerId: null,
  squad: squad(200, size).map((p) => (p.id === 202 ? player(202, contract(END, preContract)) : p)),
})

describe('pré-contrato do mock (issue #141)', () => {
  it('vale a partir de exatos 180 dias do término', () => {
    expect(preContractEligibleFrom({ end: END })).toBe(FIRST_DAY)
    expect(canSignPreContract({ end: END }, '2026-07-03')).toBe(false)
    expect(canSignPreContract({ end: END }, FIRST_DAY)).toBe(true)
    expect(canSignPreContract({ end: END }, END)).toBe(true)
    expect(canSignPreContract({ end: END }, '2027-01-01')).toBe(false)
  })

  it('a mudança cai na primeira janela do comprador depois do término', () => {
    expect(preContractStart(END, 'BRA', 'BRA')).toBe('2027-01-04')
    expect(preContractStart(END, 'ENG', 'BRA')).toBe('2027-01-01')
    expect(preContractStart('2027-05-31', 'BRA', 'ENG')).toBe('2027-07-19')
    expect(preContractStart(END, 'XXX', 'BRA')).toBeUndefined()
  })

  it('segue a ordem de checagem do backend', () => {
    expect(preContractBlocker(buyer, current(), 202, 0, END)).toBeNull()
    expect(preContractBlocker(buyer, current(), 999, 0, END)?.type).toBe('PlayerNotAvailable')
    expect(preContractBlocker(buyer, current(14, signedWith(9)), 202, 0, END)?.type).toBe('PreContractSigned')
    expect(preContractBlocker(buyer, current(), 202, 0, '2026-07-03')).toEqual({ type: 'TooEarly', playerId: 202, eligibleFrom: FIRST_DAY })
    expect(preContractBlocker(buyer, current(), 202, 13, END)?.type).toBe('SquadFull')
    expect(preContractBlocker(buyer, current(11), 202, 0, END)?.type).toBe('SellerSquadInvalid')
    expect(preContractBlocker(buyer, { ...current(11), ownerId: 8 }, 202, 0, END)).toBeNull()
  })

  it('comprometido: um terceiro não compra, o clube de destino pode antecipar', () => {
    expect(offerBlocker(buyer, current(14, signedWith(9)), 202, 500_00)?.type).toBe('PreContractSigned')
    expect(offerBlocker(buyer, current(14, signedWith(1)), 202, 500_00)).toBeNull()
  })

  it('na virada ele não sai livre nem é renovado; muda só na data', () => {
    const { squad: before } = current(14, signedWith(1))
    for (const human of [true, false]) {
      const turn = contractTurnover(before, 2026, 'BRA', human, new MulberryRng(1), before.length)
      expect(turn.released).toEqual([])
      expect(turn.squad).toEqual(before)
    }
    expect(duePreContracts(before, '2027-01-03')).toEqual([])
    expect(duePreContracts(before, '2027-01-04').map((p) => p.id)).toEqual([202])
  })
})
