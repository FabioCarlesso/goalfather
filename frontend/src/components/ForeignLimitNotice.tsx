import { foreignLimitWarning } from '../domain/foreigners'
import type { Club, Player } from '../domain/types'

/** Aviso ao contratar um estrangeiro acima do limite do clube (issue #142). Não impede a compra. */
export function ForeignLimitNotice({ player, club }: { player: Player; club: Club | undefined }) {
  const warning = club && foreignLimitWarning(player, club)
  if (!warning) return null
  return (
    <p role="status" className="rounded-md border border-amber-700/50 bg-amber-900/20 px-3 py-2 text-sm text-amber-200">
      {warning}
    </p>
  )
}
