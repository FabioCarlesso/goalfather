package com.carlesso.goalfather.domain.model

import com.carlesso.goalfather.domain.rules.OFFER_DEADLINE_SLOTS
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** Identificador tipado de proposta (issue #63) — mesmo idioma de [PlayerId]/[ClubId]. */
@JvmInline
value class OfferId(val value: Long)

/**
 * Por que uma proposta expirou (issue #63). Duas causas com a mesma
 * consequência — a proposta morreu sem resposta —, mas a UI explica cada uma
 * de um jeito: "o prazo acabou" não é "o jogador já foi vendido a outro".
 */
@Serializable
enum class ExpiryReason {
    /** Passaram os encaixes do prazo sem o vendedor responder. */
    DEADLINE,

    /** O jogador deixou o elenco do vendedor (outra proposta aceita, venda ao mercado, aposentadoria). */
    PLAYER_TRANSFERRED,

    /**
     * O técnico de um dos dois clubes saiu — demitido pela diretoria (issue
     * #62). A proposta era dele, não do clube: sem isso o clube, já da IA,
     * pagaria por ela, e o próximo técnico herdaria uma negociação que não
     * começou (revisão do PR #94).
     */
    MANAGER_LEFT,

    /**
     * A janela de transferência do comprador fechou com a proposta pendente
     * (issue #137) — ou virou só doméstica, com vendedor de outro país. O
     * aceite já não poderia registrar o jogador.
     */
    WINDOW_CLOSED,
}

/**
 * Ciclo de vida de uma proposta (issue #63) — a máquina de estados da issue.
 *
 * `sealed` porque só [Expired] carrega dado (o motivo): com um enum + um
 * `expiryReason` solto, "aceita com motivo de expiração" seria representável.
 * Aqui não é — mesmo raciocínio de [Availability].
 *
 * Só [Pending] e [Countered] têm saída: os outros quatro são TERMINAIS. A
 * regra mora nas transições de [TransferOffer] (`when` exaustivo), não
 * espalhada em `if`s.
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface OfferStatus {

    /** Aguardando o vendedor. */
    @Serializable
    @SerialName("Pending")
    data object Pending : OfferStatus

    /**
     * O clube vendedor da IA pediu [amount] em vez do valor oferecido (issue
     * #140). A bola volta ao COMPRADOR: aceita (o acordo sai por [amount]) ou
     * retira. Carrega dado, então é `data class`, como [Expired].
     */
    @Serializable
    @SerialName("Countered")
    data class Countered(val amount: Money) : OfferStatus

    /** Aceita: o jogador mudou de clube e o dinheiro, de mãos. */
    @Serializable
    @SerialName("Accepted")
    data object Accepted : OfferStatus

    /** Recusada pelo vendedor. */
    @Serializable
    @SerialName("Rejected")
    data object Rejected : OfferStatus

    /** Retirada pelo comprador antes da resposta. */
    @Serializable
    @SerialName("Withdrawn")
    data object Withdrawn : OfferStatus

    /** Morreu sem resposta — ver [ExpiryReason]. */
    @Serializable
    @SerialName("Expired")
    data class Expired(val reason: ExpiryReason) : OfferStatus
}

/**
 * Proposta em dinheiro de um técnico humano por um jogador do elenco de outro
 * clube (issue #63) — de outro técnico ou, desde a issue #140, da IA, que
 * responde na virada do encaixe. Imutável como o resto do domínio.
 *
 * Os nomes (jogador e clubes) são uma FOTO do momento da proposta, como os
 * nomes de clube da `RoundMatch`: o histórico de propostas continua legível
 * mesmo depois que o jogador muda de clube, se aposenta ou sai do banco.
 *
 * [slotsLeft] é o prazo em ENCAIXES jogados (issue #125; antes, rodadas),
 * contado para baixo a cada encaixe encerrado ([afterSlot]). Encaixe vazio —
 * semana sem jogo nenhum no mundo — não existe para o relógio: o jogo pula
 * direto ao próximo encaixe com jogo, então "3 encaixes" são 3 cliques de
 * "jogar". Contador em vez de "encaixe de vencimento" porque a proposta não
 * precisa saber do calendário para expirar.
 *
 * [terms] são os termos pessoais que o jogador JÁ aceitou do comprador (issue
 * #138): o acordo entre clubes só se completa com eles, e o aceite assina
 * exatamente esse contrato. `null` só em proposta gravada antes da issue —
 * essa transfere o contrato antigo, como era (`transferredTo`).
 *
 * Valores em centavos, como todo dinheiro do contrato. Sem `@Serializable`: a
 * API fala por um DTO (`TransferOfferDto`); só o [OfferStatus] cruza a
 * fronteira como está, porque a forma JSON dele já é a do contrato.
 */
data class TransferOffer(
    val id: OfferId,
    val buyerClubId: ClubId,
    val buyerClubName: String,
    val sellerClubId: ClubId,
    val sellerClubName: String,
    val playerId: PlayerId,
    val playerName: String,
    val amount: Money,
    val slotsLeft: Int,
    val status: OfferStatus = OfferStatus.Pending,
    val terms: ContractOffer? = null,
) {
    init {
        require(amount.isPositive) { "amount deve ser positivo: $amount" }
        require(slotsLeft >= 0) { "slotsLeft não pode ser negativo: $slotsLeft" }
        require(buyerClubId != sellerClubId) { "Clube não faz proposta a si mesmo: ${buyerClubId.value}" }
    }

    val isPending: Boolean get() = status == OfferStatus.Pending

    /**
     * Ainda em negociação: esperando o vendedor ([OfferStatus.Pending]) ou o
     * comprador ([OfferStatus.Countered]). É o que o prazo, a janela e a
     * demissão do técnico enxergam como "viva".
     */
    val isOpen: Boolean get() = when (status) {
        OfferStatus.Pending, is OfferStatus.Countered -> true
        OfferStatus.Accepted, OfferStatus.Rejected, OfferStatus.Withdrawn, is OfferStatus.Expired -> false
    }

    /** [clubId] está de um dos lados da proposta? */
    fun involves(clubId: ClubId): Boolean = buyerClubId == clubId || sellerClubId == clubId

    // ─── Transições ──────────────────────────────────────────────────────
    // Devolvem `null` quando a transição não existe a partir do estado atual.
    // O chamador traduz o `null` no erro de negócio certo olhando o `status`
    // atual — ausência no tipo, sem exception.

    /** O vendedor aceita a proposta como veio. Só a partir de [OfferStatus.Pending]. */
    fun accept(): TransferOffer? = fromPending { copy(status = OfferStatus.Accepted) }

    /** O vendedor recusa. Só a partir de [OfferStatus.Pending]. */
    fun reject(): TransferOffer? = fromPending { copy(status = OfferStatus.Rejected) }

    /**
     * O vendedor da IA pede [counterAmount] (issue #140). O prazo recomeça: a
     * partir daqui é o COMPRADOR quem tem [OFFER_DEADLINE_SLOTS] encaixes para
     * responder. Contraproposta que não sobe o valor não é contraproposta.
     */
    fun counter(counterAmount: Money, deadline: Int = OFFER_DEADLINE_SLOTS): TransferOffer? {
        require(counterAmount > amount) { "contraproposta ($counterAmount) não passa da oferta ($amount)" }
        return fromPending { copy(status = OfferStatus.Countered(counterAmount), slotsLeft = deadline) }
    }

    /**
     * O comprador aceita a contraproposta: o acordo entre os clubes sai pelo
     * valor pedido, que passa a ser o [amount] da proposta. Só a partir de
     * [OfferStatus.Countered].
     *
     * `as?` + `?.let`: o *smart cast* de uma propriedade `val` de outra
     * instância não vale dentro de lambda, então o cast seguro entrega o
     * `Countered` já tipado, ou `null` se o estado for outro.
     */
    fun acceptCounter(): TransferOffer? =
        (status as? OfferStatus.Countered)?.let { copy(amount = it.amount, status = OfferStatus.Accepted) }

    /** O comprador desiste: antes da resposta do vendedor ou diante da contraproposta. */
    fun withdraw(): TransferOffer? = whileOpen { copy(status = OfferStatus.Withdrawn) }

    fun expire(reason: ExpiryReason): TransferOffer? = whileOpen { copy(status = OfferStatus.Expired(reason)) }

    /**
     * Um encaixe a menos no prazo; o último encaixe expira a proposta por
     * [ExpiryReason.DEADLINE]. Vale para quem ainda espera resposta, de um
     * lado ou do outro. Proposta já resolvida não muda.
     */
    fun afterSlot(): TransferOffer = when {
        !isOpen -> this
        slotsLeft <= 1 -> copy(slotsLeft = 0, status = OfferStatus.Expired(ExpiryReason.DEADLINE))
        else -> copy(slotsLeft = slotsLeft - 1)
    }

    /**
     * O que a virada da rodada faz com a proposta: se o jogador já não está no
     * elenco do vendedor (vendido ao mercado, a outro clube, aposentado), ela
     * morre agora por [ExpiryReason.PLAYER_TRANSFERRED] — nenhum aceite poderia
     * mais dar certo, e mantê-la pendente só ofereceria ao vendedor um botão
     * fadado a falhar. Senão, o prazo anda um encaixe ([afterSlot]).
     */
    fun advance(playerStillWithSeller: Boolean): TransferOffer =
        if (playerStillWithSeller) afterSlot()
        else expire(ExpiryReason.PLAYER_TRANSFERRED) ?: this

    /**
     * O coração da máquina de estados. `when` exaustivo SEM `else` — um estado
     * novo no `sealed` quebra a compilação aqui até alguém decidir quais
     * transições saem dele.
     *
     * `inline`: a lambda `next` é copiada no lugar da chamada, sem alocar
     * objeto, e o `copy(...)` dentro dela é o desta instância (o `this` da
     * transição que a chamou). É uma função de ordem superior sem custo.
     */
    private inline fun fromPending(next: () -> TransferOffer): TransferOffer? = when (status) {
        OfferStatus.Pending -> next()
        is OfferStatus.Countered, OfferStatus.Accepted, OfferStatus.Rejected, OfferStatus.Withdrawn,
        is OfferStatus.Expired -> null
    }

    /** Como [fromPending], mas também a partir de [OfferStatus.Countered]: o que vale em qualquer negociação viva. */
    private inline fun whileOpen(next: () -> TransferOffer): TransferOffer? = if (isOpen) next() else null
}
