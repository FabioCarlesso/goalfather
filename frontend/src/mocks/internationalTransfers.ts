// --- #142 Transferência internacional ---
// Espelho, no mock, de domain/rules/InternationalTransferRules.kt. Descartável
// junto do resto do mock quando o backend for o único alvo.

import type { Player } from '../domain/types'

export const ADULT_AGE = 18
export const SOLIDARITY_PERCENT = 5
const FORMATION_FROM = 12
const FORMATION_TO = 23

/** Passagem por um clube, em idades; sem `untilAge` = ainda está lá. */
export interface CareerSpell { clubId: number; fromAge: number; untilAge?: number }

export const isMinorInternational = (player: Pick<Player, 'age'>, from: string | undefined, to: string | undefined): boolean =>
  player.age < ADULT_AGE && from !== to

/** Espelha `careerOnLeaving`: sem histórico, o clube que ele deixa o formou desde os 12. */
export const careerOnLeaving = (career: CareerSpell[], clubId: number, age: number): CareerSpell[] =>
  (career.length > 0 ? career : [{ clubId, fromAge: FORMATION_FROM }])
    .map((s) => (s.untilAge === undefined ? { ...s, untilAge: age } : s))

/** Espelha `solidarityShares`: truncado, com o resto para o formador mais recente. */
export function solidarityShares(career: CareerSpell[], age: number, sellerId: number, fee: number): { clubId: number; amount: number }[] {
  const fund = Math.floor((fee * SOLIDARITY_PERCENT) / 100)
  if (fund <= 0) return []
  const seasons = new Map<number, number>()
  for (const s of career) {
    const count = Math.min(s.untilAge ?? age, FORMATION_TO + 1) - Math.max(s.fromAge, FORMATION_FROM)
    if (count <= 0) continue
    const before = seasons.get(s.clubId) ?? 0
    seasons.delete(s.clubId)
    seasons.set(s.clubId, before + count)
  }
  if (seasons.size === 0) seasons.set(sellerId, 1)
  const total = [...seasons.values()].reduce((a, b) => a + b, 0)
  const shares = [...seasons].map(([clubId, count]) => ({ clubId, amount: Math.floor((fund * count) / total) }))
  shares[shares.length - 1]!.amount += fund - shares.reduce((sum, s) => sum + s.amount, 0)
  return shares.filter((s) => s.amount > 0)
}
