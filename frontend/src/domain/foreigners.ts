// Aviso de limite de estrangeiros na contratação (issue #142). SÓ apresentação:
// ter mais estrangeiros que o limite é permitido — o que o backend recusa é
// ESCALÁ-LOS (`TOO_MANY_FOREIGN_PLAYERS`). O aviso existe para o técnico não
// descobrir isso depois de pagar.

import type { Club, Player } from './types'

type Newcomer = Pick<Player, 'nationality' | 'secondNationality'>
type BuyingClub = Pick<Club, 'country' | 'foreignPlayerLimit'> & { squad: Pick<Player, 'foreign'>[] }

/** O texto do aviso, ou `null` se a chegada de [player] cabe no limite de [club]. */
export function foreignLimitWarning(player: Newcomer, club: BuyingClub): string | null {
  const limit = club.foreignPlayerLimit
  if (limit === undefined) return null
  const home = club.country.code
  if (player.nationality.code === home || player.secondNationality?.code === home) return null
  // Os do elenco já vêm marcados pelo backend.
  const foreigners = club.squad.filter((p) => p.foreign).length + 1
  if (foreigners <= limit) return null
  return `Com ele, seu elenco terá ${foreigners} estrangeiros, e só ${limit} podem ser escalados por partida.`
}
