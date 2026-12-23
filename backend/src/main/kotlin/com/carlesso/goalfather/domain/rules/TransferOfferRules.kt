package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.Position
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.result.OfferResult
import kotlinx.serialization.Serializable

/**
 * Regras das propostas de transferência (issue #63; vendedor da IA desde a
 * #140). Funções PURAS, testáveis sem Spring — o use case só busca os
 * clubes e grava o desfecho.
 */

/** Encaixes jogados que o vendedor tem para responder antes de a proposta expirar (issue #125). */
const val OFFER_DEADLINE_SLOTS: Int = 3

/** Menor proposta aceita (US$ 200) — proposta simbólica não é negociação. `val`: [Money] não é `const`. */
val MIN_OFFER_CENTS: Money = 200_00.cents

/** Menor elenco com que um clube pode ficar depois de vender: um time em campo. */
const val MIN_SQUAD_SIZE: Int = 11

/** Maior elenco que um clube pode ter — o mesmo teto da compra no mercado. */
const val MAX_SQUAD_SIZE: Int = 25

/**
 * Por que o elenco do vendedor ficaria inválido sem o jogador. Enum (e não
 * só um `Boolean`) porque a UI explica cada caso de um jeito.
 */
@Serializable
enum class SquadViolation {
    /** Ficaria com menos de [MIN_SQUAD_SIZE] jogadores. */
    TOO_FEW_PLAYERS,

    /** Venderia o último goleiro. */
    NO_GOALKEEPER,
}

/**
 * O que a venda de [playerId] faria com [squad], ou `null` se o elenco que
 * sobra continua jogável.
 *
 * O goleiro só conta quando é ELE que sai: um elenco que já não tinha goleiro
 * não fica "mais inválido" vendendo um atacante, e travar essa venda puniria
 * o técnico por um estado que a proposta não criou.
 */
fun squadViolationAfterSale(squad: List<Player>, playerId: PlayerId): SquadViolation? {
    val sold = squad.firstOrNull { it.id == playerId }
    val remaining = squad.filterNot { it.id == playerId }
    return when {
        remaining.size < MIN_SQUAD_SIZE -> SquadViolation.TOO_FEW_PLAYERS
        sold?.position == Position.GK && remaining.none { it.position == Position.GK } ->
            SquadViolation.NO_GOALKEEPER
        else -> null
    }
}

/**
 * Primeiro motivo de negócio que impede [buyer] de levar [playerId] de
 * [seller] por [amount], ou `null` se a transferência pode acontecer. Quem
 * propõe precisa ter técnico humano; o vendedor pode ser de outro técnico ou
 * da IA (issue #140), que responde na virada do encaixe.
 *
 * Roda DUAS vezes na vida de uma proposta: ao criar (feedback imediato ao
 * comprador) e ao fechar o acordo — a checagem que vale, porque entre uma e
 * outra o caixa do comprador e o elenco dos dois clubes podem ter mudado. É
 * também o que garante que o clube da IA nunca vende para ficar com elenco
 * inválido ([squadViolationAfterSale]).
 *
 * A ordem é a de quem lê a mensagem: primeiro o que invalida a proposta em si
 * (valor, jogador, vendedor), depois o lado do comprador, por fim o do vendedor.
 */
fun offerBlocker(
    buyer: Club,
    seller: Club,
    playerId: PlayerId,
    amount: Money,
    maxSquadSize: Int = MAX_SQUAD_SIZE,
): OfferResult.Rejection? {
    val target = seller.squad.firstOrNull { it.id == playerId }
    // O próprio clube do pré-contrato pode antecipar a chegada pagando a taxa.
    val signedElsewhere = target?.preContract?.takeIf { it.toClubId != buyer.id }
    // Quem já assinou pré-contrato está de saída (issue #141): não conta para o
    // elenco mínimo da IA, que não repõe ninguém.
    val lasting = seller.squad.filter { seller.ownerId != null || it.preContract == null || it.id == playerId }
    val violation = squadViolationAfterSale(lasting, playerId)
    return when {
        amount < MIN_OFFER_CENTS -> OfferResult.InvalidAmount(minimum = MIN_OFFER_CENTS)
        buyer.id == seller.id || target == null -> OfferResult.PlayerNotAvailable(playerId)
        // Definitivo como o jogador fora do elenco: nenhum valor resolve (issue #142).
        isMinorInternationalTransfer(target, seller, buyer) ->
            OfferResult.MinorInternationalTransfer(playerId, ADULT_AGE)
        signedElsewhere != null -> OfferResult.PreContractSigned(playerId, signedElsewhere)
        buyer.ownerId == null -> OfferResult.BuyerNotHuman(buyer.id)
        buyer.cash < amount -> OfferResult.InsufficientFunds(available = buyer.cash, required = amount)
        buyer.squad.size >= maxSquadSize -> OfferResult.SquadFull(maxSize = maxSquadSize)
        violation != null -> OfferResult.SellerSquadInvalid(violation, MIN_SQUAD_SIZE)
        else -> null
    }
}
