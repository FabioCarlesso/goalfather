package com.carlesso.goalfather.domain.result

import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ExpiryReason
import com.carlesso.goalfather.domain.model.Matchday
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.OfferId
import com.carlesso.goalfather.domain.model.OfferStatus
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.PreContract
import com.carlesso.goalfather.domain.model.TransferOffer
import com.carlesso.goalfather.domain.rules.PlayerResponse
import com.carlesso.goalfather.domain.rules.RegistrationLimit
import com.carlesso.goalfather.domain.rules.SquadViolation
import java.time.LocalDate

/**
 * Desfecho de um comando sobre propostas de transferência (issue #63): criar,
 * aceitar, recusar ou retirar. Erros de negócio como VALOR, nunca exception.
 *
 * **Hierarquia `sealed` em dois níveis.** [Rejection] é ela mesma uma `sealed
 * interface` DENTRO de [OfferResult]: agrupa os erros de NEGÓCIO, que viajam no
 * payload do 200 (como o `TransferResult` do mercado), separados dos três que
 * viram status HTTP ([ClubNotFound], [OfferNotFound], [NotOwner]). O controller
 * faz `when` com um ramo `is Rejection` e continua exaustivo — sem `else` —,
 * porque o compilador sabe que `Rejection` também é fechada. Uma variante nova
 * em qualquer nível quebra a compilação no lugar certo.
 */
sealed interface OfferResult {

    /** Comando aplicado; [offer] traz o estado novo. */
    data class Success(val offer: TransferOffer) : OfferResult

    /** O clube do comando não existe → 404. */
    data class ClubNotFound(val clubId: ClubId) : OfferResult

    /** A proposta não existe → 404. */
    data class OfferNotFound(val offerId: OfferId) : OfferResult

    /**
     * O usuário não pode agir em nome deste lado da proposta → 403: só o dono
     * do comprador propõe e retira; só o dono do vendedor aceita e recusa.
     */
    data object NotOwner : OfferResult

    /** Erros de negócio — viajam no 200 (contrato `TransferOfferResult`). */
    sealed interface Rejection : OfferResult

    /** Valor da proposta abaixo do mínimo. */
    data class InvalidAmount(val minimum: Money) : Rejection

    /** O comprador não tem caixa para a proposta. */
    data class InsufficientFunds(val available: Money, val required: Money) : Rejection

    /** O elenco do comprador já está no limite. */
    data class SquadFull(val maxSize: Int) : Rejection

    /** O jogador não está (mais) no elenco do vendedor — ou é do próprio comprador. */
    data class PlayerNotAvailable(val playerId: PlayerId) : Rejection

    /**
     * O comprador deixou de ter técnico humano (revisão do PR #94) — a proposta
     * foi do técnico demitido, e o clube da IA não paga por ela. Rede de
     * segurança: a demissão já expira as pendentes (`MANAGER_LEFT`).
     */
    data class BuyerNotHuman(val clubId: ClubId) : Rejection

    /** Vender deixaria o elenco do vendedor inválido — ver [SquadViolation]. */
    data class SellerSquadInvalid(val violation: SquadViolation, val minSquadSize: Int) : Rejection

    /**
     * O comprador já tem uma proposta pendente pelo mesmo jogador (revisão do
     * PR #94): para mudar o valor, retira a antiga e faz outra — sem isso o
     * vendedor via a mesma oferta repetida N vezes na lista.
     */
    data class OfferAlreadyPending(val offerId: OfferId) : Rejection

    /** A proposta já foi aceita, recusada ou retirada. */
    data class OfferNotPending(val offerId: OfferId, val status: OfferStatus) : Rejection

    /** A proposta expirou — prazo vencido ou jogador vendido a outro. */
    data class OfferExpired(val offerId: OfferId, val reason: ExpiryReason) : Rejection

    /**
     * Aceite bloqueado durante a simulação da rodada (issue #63): o jogador não
     * troca de clube no meio do processamento.
     */
    data class RoundInProgress(val matchday: Matchday) : Rejection

    /** Lock otimista de um dos clubes (issue #89): nada foi aplicado. */
    data class Conflict(val clubId: ClubId) : Rejection

    /**
     * Janela do comprador fechada — ou só doméstica, com vendedor de outro
     * país (issue #137). Vale na criação e no aceite.
     */
    data class TransferWindowClosed(val nextOpens: LocalDate?) : Rejection

    /** O jogador já esgotou o limite de registros da janela ou da temporada (issue #137). */
    data class TransferLimitReached(val playerId: PlayerId, val limit: RegistrationLimit) : Rejection

    /**
     * O jogador recusou os termos pessoais do comprador (issue #138): a
     * proposta nem nasce — acordo entre clubes sem o "sim" do jogador não
     * transfere ninguém.
     */
    data class PlayerRefused(val playerId: PlayerId, val refusal: PlayerResponse.Refuses) : Rejection

    /** Ele já assinou pré-contrato com um TERCEIRO clube (issue #141): ninguém mais o compra. */
    data class PreContractSigned(val playerId: PlayerId, val preContract: PreContract) : Rejection

    /**
     * Menor de 18 anos entre países (issue #142): a FIFA proíbe, e o jogo não
     * tem exceções. [minAge] viaja junto para a UI dizer a regra sem conhecê-la.
     */
    data class MinorInternationalTransfer(val playerId: PlayerId, val minAge: Int) : Rejection
}
