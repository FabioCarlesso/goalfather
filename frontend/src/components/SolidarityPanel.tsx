import { errorMessage } from '../api/errorMessages'
import { formatGameDate } from '../domain/calendar'
import { formatMoney } from '../domain/formatters'
import type { SolidarityPayment } from '../domain/types'
import { Card } from './ui/Card'

interface Props {
  clubId: number
  payments: SolidarityPayment[] | undefined
  error: Error | null
}

/** Extrato da solidariedade (issue #142): receita como formador e desconto nas vendas para fora. */
export function SolidarityPanel({ clubId, payments, error }: Props) {
  return (
    <Card title="Solidariedade" className="space-y-3">
      <p className="text-sm text-slate-400">
        5% de cada venda entre países vão para os clubes que formaram o jogador, dos 12 aos 23 anos.
      </p>
      {error && !payments && <p className="text-sm text-red-400">{errorMessage(error)}</p>}
      {!error && !payments && <p className="text-sm text-text-muted">Carregando…</p>}
      {payments?.length === 0 && <p className="text-sm text-text-muted">Nenhum repasse até agora.</p>}
      {payments && payments.length > 0 && (
        <ul aria-label="Extrato de solidariedade" className="divide-y divide-slate-800">
          {payments.map((p, index) => {
            const received = p.receiverClubId === clubId
            return (
              // O extrato só cresce no topo e não tem id no contrato: a posição a partir do fim é estável.
              <li key={payments.length - index} className="flex items-center justify-between gap-4 py-2 text-sm">
                <div className="min-w-0">
                  <div className="text-slate-100">{p.playerName}</div>
                  <div className="text-xs text-text-muted">
                    {formatGameDate(p.paidOn)} · {p.sellerClubName} → {p.buyerClubName}
                    {!received && ` · repasse ao ${p.receiverClubName}`}
                  </div>
                </div>
                <span className={`font-mono ${received ? 'text-emerald-300' : 'text-red-300'}`}>
                  {received ? '+' : '−'}{formatMoney(p.amount)}
                </span>
              </li>
            )
          })}
        </ul>
      )}
    </Card>
  )
}
