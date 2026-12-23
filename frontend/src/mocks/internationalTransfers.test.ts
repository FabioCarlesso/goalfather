import { describe, expect, it } from 'vitest'
import { careerOnLeaving, isMinorInternational, solidarityShares } from './internationalTransfers'

// Espelho do InternationalTransferRulesTest (issue #142), para o mock não divergir do backend.
describe('transferência internacional do mock (issue #142)', () => {
  it('menor de 18 só se transfere dentro do país', () => {
    expect(isMinorInternational({ age: 17 }, 'BRA', 'ENG')).toBe(true)
    expect(isMinorInternational({ age: 18 }, 'BRA', 'ENG')).toBe(false)
    expect(isMinorInternational({ age: 17 }, 'BRA', 'BRA')).toBe(false)
  })

  it('sem histórico, o clube que ele deixa o formou desde os 12', () => {
    expect(careerOnLeaving([], 1, 20)).toEqual([{ clubId: 1, fromAge: 12, untilAge: 20 }])
    expect(solidarityShares([], 27, 1, 100_000_00)).toEqual([{ clubId: 1, amount: 5_000_00 }])
  })

  it('divide 5% pelas temporadas de formação, com o resto para o mais recente', () => {
    const career = [{ clubId: 3, fromAge: 12, untilAge: 16 }, { clubId: 4, fromAge: 16, untilAge: 20 }, { clubId: 1, fromAge: 20 }]
    expect(solidarityShares(career, 24, 1, 200_20)).toEqual([
      { clubId: 3, amount: 333 }, { clubId: 4, amount: 333 }, { clubId: 1, amount: 335 },
    ])
  })
})
