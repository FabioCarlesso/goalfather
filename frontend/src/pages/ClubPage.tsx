import { useState, type ReactNode } from 'react'
import { ContractInfo } from '../components/ContractInfo'
import { PageTitle } from '../components/PageTitle'
import { Link, Navigate, useParams } from 'react-router-dom'
import { useClub } from '../api/queries/useClub'
import { useSignPreContract } from '../api/queries/useSignPreContract'
import { useCreateOffer, MIN_OFFER_CENTS } from '../api/queries/useOffers'
import { useMyClubId } from '../auth/useMyClubId'
import { CURRENCY_SYMBOL, formatMoney } from '../domain/formatters'
import type { Club, ContractOffer, Player, PlayerRefused } from '../domain/types'
import { ContractOfferModal } from '../components/ContractOfferModal'
import { ForeignLimitNotice } from '../components/ForeignLimitNotice'
import { ContractTermsFields } from '../components/ContractTermsFields'
import { PlayerRefusalNotice } from '../components/PlayerRefusalNotice'
import { MIN_CONTRACT_SALARY_CENTS, offerMeetingRefusal } from '../domain/contractOffers'
import { Button } from '../components/ui/Button'
import { EmptyState } from '../components/ui/EmptyState'
import { ErrorState } from '../components/ui/ErrorState'
import { LoadingState } from '../components/ui/LoadingState'
import { CountryFlag } from '../components/CountryFlag'

/**
 * Elenco de outro clube (issue #63) — a vitrine de onde sai a proposta. Desde a
 * issue #140 todo clube negocia: o de técnico humano responde quando o técnico
 * quiser; o da IA, na virada do encaixe. Pagar a multa contrata na hora.
 */
export function ClubPage() {
  const { id } = useParams()
  const clubId = Number(id)
  const myClubId = useMyClubId()
  const validId = Number.isFinite(clubId)
  const { data: club, isPending, isLoadingError, error, refetch } = useClub(validId ? clubId : null)

  // O próprio clube já tem tela: a Dashboard.
  if (clubId === myClubId) return <Navigate to="/dashboard" replace />
  // Sem id válido a query fica desligada e seguiria "pendente" para sempre.
  if (!validId) return <><PageTitle>Clube</PageTitle><EmptyState message="Clube não encontrado." /></>
  if (isPending) return <><PageTitle>Clube</PageTitle><LoadingState label="Carregando clube…" shape="list" /></>
  if (isLoadingError) return <><PageTitle>Clube</PageTitle><ErrorState error={error} onRetry={refetch} /></>

  const human = club.ownerId != null

  return (
    <section className="space-y-6">
      <PageTitle>{club.name}</PageTitle>
      <header>
        <Link to="/standings" className="text-xs text-text-muted hover:text-slate-300">← Tabela</Link>
        <h1 className="text-3xl font-bold text-slate-100">{club.name}</h1>
        <p className="text-sm text-slate-300"><CountryFlag country={club.country} withName /></p>
        <p className="text-sm text-slate-400">
          {human
            ? 'Técnico humano — responde às propostas quando quiser'
            : 'Controlado pela IA — responde às propostas na virada do encaixe'}
        </p>
      </header>

      <OfferForm seller={club} myClubId={myClubId} />
    </section>
  )
}

/** Termos iniciais ao jogador: o salário que ele já ganha e 3 temporadas. */
const initialTermsFor = (player: Player): ContractOffer => ({
  salary: Math.max(player.salary, MIN_CONTRACT_SALARY_CENTS),
  years: 3,
})

/**
 * Elenco + formulário de proposta pelo jogador escolhido. A proposta tem duas
 * partes (issue #138): o valor ao clube e os termos pessoais ao jogador, que
 * responde na hora — recusando, a proposta nem nasce.
 */
function OfferForm({ seller, myClubId }: { seller: Club; myClubId: number }) {
  const create = useCreateOffer(myClubId)
  // O meu elenco, para o aviso de limite de estrangeiros (issue #142).
  const { data: myClub } = useClub(myClubId)
  const [selected, setSelected] = useState<Player | null>(null)
  const [reais, setReais] = useState(MIN_OFFER_CENTS / 100)
  const [terms, setTerms] = useState<ContractOffer>({ salary: MIN_CONTRACT_SALARY_CENTS, years: 3 })
  const [refusal, setRefusal] = useState<PlayerRefused | null>(null)
  // Pré-contrato (issue #141): o jogador em negociação, com modal próprio.
  const [preContracting, setPreContracting] = useState<Player | null>(null)

  const valid = Number.isInteger(reais) && reais * 100 >= MIN_OFFER_CENTS

  const select = (player: Player) => {
    setSelected(player)
    setTerms(initialTermsFor(player))
    setRefusal(null)
  }

  /** A multa do jogador escolhido, se houver (a padrão, num clube da IA). */
  const clause = selected?.contract?.releaseClause

  const submit = () => {
    if (!selected || !valid) return
    create.mutate(
      { buyerClubId: myClubId, sellerClubId: seller.id, playerId: selected.id, amount: reais * 100, contract: terms },
      {
        onSuccess: (result) => {
          if (result.type === 'Success') setSelected(null)
          else if (result.type === 'PlayerRefused') setRefusal(result)
        },
      },
    )
  }

  return (
    <>
      {selected && (
        <div className="rounded-lg border border-emerald-800/60 bg-emerald-950/30 p-4 space-y-3">
          <h2 className="text-lg font-semibold text-slate-100">Proposta por {selected.name}</h2>
          <p className="text-sm text-slate-400">
            {seller.ownerId != null
              ? `O técnico do ${seller.name} tem algumas rodadas para responder.`
              : `O ${seller.name} responde na virada do encaixe: aceita, recusa ou pede mais.`}{' '}
            Fechado o acordo, o valor sai do seu caixa e o jogador entra no seu
            elenco com o contrato abaixo — que ele precisa aceitar antes.
          </p>
          <ForeignLimitNotice player={selected} club={myClub} />
          {clause != null && (
            <p className="text-sm text-slate-300">
              Cláusula de rescisão no {seller.name}:{' '}
              <span className="font-mono text-slate-100">{formatMoney(clause)}</span>. Pagando a
              multa, o clube é obrigado a liberar e o jogador vem na hora.{' '}
              <button
                type="button"
                onClick={() => setReais(clause / 100)}
                className="text-emerald-300 underline hover:text-emerald-200"
              >
                Pagar a multa
              </button>
            </p>
          )}
          <div className="flex flex-wrap items-end gap-3">
            <label className="text-sm text-slate-400">
              Valor da proposta ({CURRENCY_SYMBOL})
              <input
                type="number"
                min={MIN_OFFER_CENTS / 100}
                step={1000}
                value={reais}
                onChange={(e) => setReais(Number(e.target.value))}
                className="mt-1 block w-40 rounded-md border border-slate-700 bg-slate-900 px-2 py-1 text-sm text-slate-100"
              />
            </label>
            <Button
              onClick={submit}
              disabled={!valid || create.isPending}
            >
              {create.isPending ? 'Enviando…' : 'Enviar proposta'}
            </Button>
            <button onClick={() => setSelected(null)} className="text-sm text-slate-400 hover:text-slate-200">
              Cancelar
            </button>
          </div>
          {!valid && (
            <p className="text-xs text-amber-300">A proposta mínima é de {formatMoney(MIN_OFFER_CENTS)}.</p>
          )}
          <div className="space-y-2">
            <h3 className="text-sm font-semibold text-slate-200">Contrato oferecido ao jogador</h3>
            <ContractTermsFields value={terms} onChange={setTerms} />
          </div>
          {refusal && (
            <PlayerRefusalNotice refusal={refusal} onMeetDemand={() => setTerms(offerMeetingRefusal(terms, refusal))} />
          )}
        </div>
      )}

      <SquadList
        squad={seller.squad}
        action={(p) => (
          <>
            {p.contract?.canSignPreContract && (
              <button
                onClick={() => setPreContracting(p)}
                aria-label={`Oferecer pré-contrato a ${p.name}`}
                className={ACTION_CLASS}
              >
                Pré-contrato
              </button>
            )}
            <button
              onClick={() => select(p)}
              aria-pressed={selected?.id === p.id}
              // Comprometido com um terceiro clube: ninguém mais o compra.
              disabled={p.contract?.preContract != null && p.contract.preContract.clubId !== myClubId}
              className={ACTION_CLASS}
            >
              Propor
            </button>
          </>
        )}
      />

      {preContracting && (
        <PreContractModal
          key={preContracting.id}
          player={preContracting}
          current={seller}
          myClubId={myClubId}
          myClub={myClub}
          onClose={() => setPreContracting(null)}
        />
      )}
    </>
  )
}

const ACTION_CLASS =
  'rounded-md border border-slate-700 hover:border-emerald-600 hover:text-emerald-300 disabled:opacity-50 px-2 py-1 text-xs text-slate-400 transition-colors'

/** Oferta de pré-contrato (issue #141): só os termos do jogador — o clube atual não opina nem recebe. */
function PreContractModal({ player, current, myClubId, myClub, onClose }: {
  player: Player
  current: Club
  myClubId: number
  myClub: Club | undefined
  onClose: () => void
}) {
  const sign = useSignPreContract(myClubId)
  const refusal = sign.data?.type === 'PlayerRefused' ? sign.data : null

  return (
    <ContractOfferModal
      open
      title={`Pré-contrato com ${player.name}`}
      description={
        <div className="space-y-1">
          <p>Contrato no {current.name}:</p>
          <ContractInfo player={player} />
          <p className="text-text-muted">
            Aceitando, ele fica no {current.name} até o contrato acabar e chega ao
            seu clube, sem taxa, na primeira janela depois disso.
          </p>
          <ForeignLimitNotice player={player} club={myClub} />
        </div>
      }
      initialOffer={initialTermsFor(player)}
      submitLabel="Oferecer pré-contrato"
      pending={sign.isPending}
      refusal={refusal}
      onSubmit={(contract) =>
        sign.mutate(
          { currentClubId: current.id, playerId: player.id, contract },
          { onSuccess: (result) => { if (result.type !== 'PlayerRefused') onClose() } },
        )
      }
      onClose={onClose}
    />
  )
}

function SquadList({ squad, action }: { squad: Player[]; action?: (player: Player) => ReactNode }) {
  return (
    <div>
      <h2 className="text-xl font-semibold text-slate-100 mb-3">Elenco</h2>
      <ul className="divide-y divide-slate-800 rounded-lg border border-slate-800">
        {squad.map((p) => (
          <li key={p.id} className="flex items-center justify-between px-4 py-2">
            <div className="min-w-0">
              <span className="mr-1.5"><CountryFlag country={p.nationality} /></span>
              <span className="font-medium text-slate-100">{p.name}</span>
              <span className="ml-2 text-xs text-text-muted">{p.position} · {p.age}a</span>
              <div className="mt-0.5">
                <ContractInfo player={p} />
              </div>
            </div>
            <div className="flex items-center gap-3">
              {p.star && <span className="text-yellow-400" title="Estrela">★</span>}
              <span className="text-slate-300 font-mono w-8 text-right">{p.overall}</span>
              {action?.(p)}
            </div>
          </li>
        ))}
      </ul>
    </div>
  )
}
