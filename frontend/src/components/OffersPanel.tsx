import type { ReactNode } from 'react'
import { formatMoney } from '../domain/formatters'
import { contractOfferSummary } from '../domain/contractOffers'
import {
  expiryReasonLabel,
  isOpenOffer,
  isPendingOffer,
  offerStatusLabel,
  receivedOffers,
  sentOffers,
} from '../domain/offers'
import type { TransferOffer } from '../domain/types'
import type { OfferAction } from '../api/queries/useOffers'
import { Card } from './ui/Card'

/** Quantas propostas já resolvidas aparecem por lado — o resto é histórico. */
const RECENT_RESOLVED = 5

interface Props {
  offers: TransferOffer[]
  clubId: number
  onAction: (offerId: number, action: OfferAction) => void
  /** Proposta com comando em voo — os botões dela ficam travados. */
  busyOfferId?: number | null
}

/**
 * Propostas na Dashboard (issue #63): as recebidas, com aceitar/recusar, e as
 * enviadas, com retirar — ou, diante da contraproposta de um clube da IA
 * (issue #140), aceitar o valor pedido. O painel só exibe e dispara — quem
 * decide se a transferência pode acontecer é o backend.
 */
export function OffersPanel({ offers, clubId, onAction, busyOfferId = null }: Props) {
  const received = receivedOffers(offers, clubId)
  const sent = sentOffers(offers, clubId)
  const pendingReceived = received.filter(isPendingOffer).length

  return (
    <Card
      as="section"
      title={
        <>
          Propostas
          {pendingReceived > 0 && (
            <span className="ml-2 rounded-full bg-amber-500 px-2 py-0.5 text-xs font-bold text-slate-950">
              {pendingReceived} nova{pendingReceived === 1 ? '' : 's'}
            </span>
          )}
        </>
      }
      actions={<span className="text-xs text-text-muted">clubes da IA respondem na virada do encaixe</span>}
      className="space-y-4"
    >

      <OfferList
        title="Recebidas"
        emptyText="Nenhuma proposta recebida."
        offers={received}
        describe={(o) => (
          <>
            <strong className="text-slate-100">{o.buyerClubName}</strong> oferece{' '}
            <span className="font-mono text-slate-100">{formatMoney(o.amount)}</span> por{' '}
            <strong className="text-slate-100">{o.playerName}</strong>
            <ContractTerms offer={o} />
          </>
        )}
        actions={(o) => (
          <>
            <ActionButton
              label="Aceitar"
              tone="accept"
              disabled={busyOfferId === o.id}
              onClick={() => onAction(o.id, 'accept')}
            />
            <ActionButton
              label="Recusar"
              tone="neutral"
              disabled={busyOfferId === o.id}
              onClick={() => onAction(o.id, 'reject')}
            />
          </>
        )}
      />

      <OfferList
        title="Enviadas"
        emptyText="Nenhuma proposta enviada. Veja os elencos dos outros clubes na Tabela."
        offers={sent}
        describe={(o) => (
          <>
            <span className="font-mono text-slate-100">{formatMoney(o.amount)}</span> por{' '}
            <strong className="text-slate-100">{o.playerName}</strong> ({o.sellerClubName})
            {o.status.type === 'Countered' && (
              <span className="block text-xs text-amber-300">
                O {o.sellerClubName} pede{' '}
                <span className="font-mono">{formatMoney(o.status.amount)}</span>
              </span>
            )}
            <ContractTerms offer={o} />
          </>
        )}
        actions={(o) => o.status.type === 'Countered'
          ? (
            <>
              <ActionButton
                label="Aceitar contraproposta"
                tone="accept"
                disabled={busyOfferId === o.id}
                onClick={() => onAction(o.id, 'accept-counter')}
              />
              <ActionButton
                label="Recusar"
                tone="neutral"
                disabled={busyOfferId === o.id}
                onClick={() => onAction(o.id, 'withdraw')}
              />
            </>
          )
          : (
            <ActionButton
              label="Retirar"
              tone="neutral"
              disabled={busyOfferId === o.id}
              onClick={() => onAction(o.id, 'withdraw')}
            />
          )}
      />
    </Card>
  )
}

function OfferList({
  title,
  emptyText,
  offers,
  describe,
  actions,
}: {
  title: string
  emptyText: string
  offers: TransferOffer[]
  describe: (offer: TransferOffer) => ReactNode
  actions: (offer: TransferOffer) => ReactNode
}) {
  const open = offers.filter(isOpenOffer)
  const resolved = offers.filter((o) => !isOpenOffer(o)).slice(0, RECENT_RESOLVED)

  return (
    <div>
      <h3 className="mb-2 text-xs uppercase tracking-wide text-text-muted">{title}</h3>
      {open.length === 0 && resolved.length === 0 ? (
        <p className="text-sm italic text-text-muted">{emptyText}</p>
      ) : (
        <ul className="divide-y divide-slate-800 rounded-md border border-slate-800">
          {open.map((o) => (
            <li key={o.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm text-slate-300">
              <span>
                {describe(o)}
                <span className="ml-2 text-xs text-text-muted">
                  expira em {o.slotsLeft} data{o.slotsLeft === 1 ? '' : 's'} de jogo
                </span>
              </span>
              <span className="flex gap-2">{actions(o)}</span>
            </li>
          ))}
          {resolved.map((o) => (
            <li key={o.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm text-text-muted">
              <span>{describe(o)}</span>
              <StatusTag offer={o} />
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

function StatusTag({ offer }: { offer: TransferOffer }) {
  const color = {
    Pending:   'text-amber-300',
    Countered: 'text-amber-300',
    Accepted:  'text-emerald-400',
    Rejected:  'text-red-400',
    Withdrawn: 'text-slate-400',
    Expired:   'text-slate-400',
  }[offer.status.type]
  const reason = offer.status.type === 'Expired' ? expiryReasonLabel(offer.status.reason) : undefined
  return (
    <span className={`text-xs font-semibold ${color}`} title={reason}>
      {offerStatusLabel(offer.status)}
    </span>
  )
}

function ActionButton({
  label,
  tone,
  disabled,
  onClick,
}: { label: string; tone: 'accept' | 'neutral'; disabled: boolean; onClick: () => void }) {
  const toneClasses = tone === 'accept'
    ? 'bg-accent hover:bg-emerald-800 text-white border-transparent'
    : 'border-slate-700 text-slate-300 hover:border-slate-500'
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      className={`rounded-md border px-2.5 py-1 text-xs font-medium transition-colors disabled:opacity-50 ${toneClasses}`}
    >
      {label}
    </button>
  )
}

/** Termos que o jogador já aceitou (issue #138) — ausentes em proposta anterior à issue. */
function ContractTerms({ offer }: { offer: TransferOffer }) {
  if (!offer.contract) return null
  return (
    <span className="block text-xs text-text-muted">
      Contrato aceito pelo jogador: {contractOfferSummary(offer.contract)}
    </span>
  )
}
