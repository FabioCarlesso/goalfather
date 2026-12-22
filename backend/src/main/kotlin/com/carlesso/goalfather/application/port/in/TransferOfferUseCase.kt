package com.carlesso.goalfather.application.port.`in`

import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.Matchday
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.OfferId
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.TransferOffer
import com.carlesso.goalfather.domain.result.OfferResult

/**
 * Propostas de transferência (issue #63): de um técnico humano por um jogador
 * de outro técnico ou, desde a issue #140, de um clube da IA. Uma porta para o
 * ciclo de vida inteiro do agregado — como a `RoundReadinessUseCase` —,
 * porque os comandos compartilham as mesmas regras e o mesmo repositório.
 *
 * `requesterId` é o usuário autenticado: cada comando confere se ele é o dono
 * do lado certo da proposta (comprador propõe, retira e aceita a
 * contraproposta; vendedor aceita e recusa) e devolve [OfferResult.NotOwner]
 * caso contrário. A criação leva os termos pessoais oferecidos ao jogador
 * (issue #138), que responde na hora. O clube da IA responde na virada do
 * encaixe ([AiSellerDesk]).
 */
interface TransferOfferUseCase {

    /** Propostas em que [clubId] é comprador ou vendedor, da mais nova para a mais antiga. */
    suspend fun offersOf(clubId: ClubId): List<TransferOffer>

    suspend fun create(
        buyerClubId: ClubId,
        sellerClubId: ClubId,
        playerId: PlayerId,
        amount: Money,
        terms: ContractOffer,
        requesterId: Long,
    ): OfferResult

    suspend fun accept(offerId: OfferId, requesterId: Long): OfferResult

    /** O comprador aceita a contraproposta do clube da IA (issue #140): o acordo sai pelo valor pedido. */
    suspend fun acceptCounter(offerId: OfferId, requesterId: Long): OfferResult

    suspend fun reject(offerId: OfferId, requesterId: Long): OfferResult

    suspend fun withdraw(offerId: OfferId, requesterId: Long): OfferResult
}

/**
 * A mesa do clube da IA como vendedor (issue #140). O `PlayRoundService` a
 * chama UMA vez por encaixe encerrado, depois do prazo e da janela das
 * propostas: cada proposta pendente a um clube da IA recebe a resposta dele
 * (aceita, recusa ou contrapropõe). O [matchday] encerrado entra na seed, para
 * a mesma virada decidir sempre igual.
 */
fun interface AiSellerDesk {
    suspend fun decide(matchday: Matchday)

    companion object {
        /** Sem decisões: o default do `PlayRoundService` montado à mão nos testes. */
        val NONE: AiSellerDesk = AiSellerDesk { }
    }
}
