import { describe, expect, it } from 'vitest'
import { foreignLimitWarning } from './foreigners'

const BRA = { code: 'BRA', name: 'Brasil', confederation: 'CONMEBOL' as const }
const ARG = { code: 'ARG', name: 'Argentina', confederation: 'CONMEBOL' as const }
const club = (foreigners: number, limit?: number) => ({
  country: BRA,
  foreignPlayerLimit: limit,
  squad: Array.from({ length: 15 }, (_, i) => ({ foreign: i < foreigners })),
})

describe('aviso de limite de estrangeiros (issue #142)', () => {
  it('avisa só quando a chegada passa do limite', () => {
    expect(foreignLimitWarning({ nationality: ARG }, club(8, 9))).toBeNull()
    expect(foreignLimitWarning({ nationality: ARG }, club(9, 9))).toMatch(/10 estrangeiros, e só 9/)
  })

  it('não avisa para quem é do país, pela primeira ou pela segunda nacionalidade', () => {
    expect(foreignLimitWarning({ nationality: BRA }, club(9, 9))).toBeNull()
    expect(foreignLimitWarning({ nationality: ARG, secondNationality: BRA }, club(9, 9))).toBeNull()
  })

  it('não avisa em federação sem limite', () => {
    expect(foreignLimitWarning({ nationality: ARG }, club(15))).toBeNull()
  })
})
