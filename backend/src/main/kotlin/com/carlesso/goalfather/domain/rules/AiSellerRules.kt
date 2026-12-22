package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.world.LeagueStrength
import kotlin.math.ceil
import kotlin.random.Random

/*
 * O clube da IA como vendedor (issue #140). Funções PURAS: o clube, o jogador,
 * o valor e o sorteio entram por parâmetro. O use case só busca, decide com
 * estas regras e grava.
 *
 * A decisão compara a oferta com um PREÇO PEDIDO: o valor de mercado do
 * jogador no clube (#135, que já desconta o contrato restante) ajustado pelo
 * que ele representa para o elenco. A seed vem de fora (proposta + encaixe),
 * então a mesma proposta na mesma virada tem sempre a mesma resposta.
 */

/** Titular (entre os 11 melhores do elenco): o clube pede 30% a mais. */
const val STARTER_PREMIUM: Double = 1.3

/** Craque (`Player.star`): mais 25% em cima, porque é ele que vende ingresso. */
const val STAR_PREMIUM: Double = 1.25

/**
 * Profundidade na posição: quantos OUTROS jogadores da mesma posição o elenco
 * tem. Sem reposição pede 50% a mais; com um só, 20%; com quatro ou mais, o
 * clube aceita 10% a menos, porque o jogador sobra.
 */
fun depthFactor(othersInPosition: Int): Double = when {
    othersInPosition <= 0 -> 1.5
    othersInPosition == 1 -> 1.2
    othersInPosition >= 4 -> 0.9
    else -> 1.0
}

/**
 * Clube apertado: caixa abaixo de [CASH_NEED_PAYROLL_MONTHS] folhas mensais.
 * Ele pede 15% a menos, porque precisa do dinheiro.
 */
const val CASH_NEED_PAYROLL_MONTHS: Long = 2

const val CASH_NEED_DISCOUNT: Double = 0.85

/**
 * Faixas da razão `oferta ÷ preço pedido`: a partir de 1 o clube aceita; entre
 * [NEGOTIABLE_RATIO] e 1 aceita às vezes (a chance sobe com a oferta) e, se
 * não aceitar, contrapropõe o preço; entre [COUNTER_RATIO] e [NEGOTIABLE_RATIO],
 * contrapropõe; abaixo disso, recusa.
 */
const val NEGOTIABLE_RATIO: Double = 0.9

const val COUNTER_RATIO: Double = 0.65

/**
 * A cláusula padrão de um jogador da IA sem multa no contrato vale
 * [DEFAULT_RELEASE_CLAUSE_MULTIPLIER] vezes o valor de contrato pleno na liga
 * do clube. Bem acima do preço pedido de um titular craque sem reposição
 * (1,3 × 1,25 × 1,5 ≈ 2,4): pagar a multa é a forma cara e garantida.
 */
const val DEFAULT_RELEASE_CLAUSE_MULTIPLIER: Long = 3

/** Preço pedido e cláusula saem arredondados para cima a US$ 100. */
private const val PRICE_ROUNDING_CENTS: Long = 100_00

/**
 * Resposta do clube da IA a uma proposta. `sealed`: só [Counter] carrega dado,
 * e o `when` de quem aplica a decisão é exaustivo.
 */
sealed interface AiDecision {
    data object Accept : AiDecision
    data class Counter(val amount: Money) : AiDecision
    data object Reject : AiDecision
}

/**
 * Quanto o clube da IA [seller] pede por [player], que vale [value] no elenco
 * dele. O contrato restante já está em [value] (deságio da #135); somar outro
 * desconto aqui contaria o mesmo fato duas vezes.
 */
fun aiAskingPrice(seller: Club, player: Player, value: Money): Money {
    val starters = seller.squad.inStartingOrder().take(STARTING_ELEVEN)
    val othersInPosition = seller.squad.count { it.position == player.position && it.id != player.id }
    val payroll = seller.squad.fold(Money.ZERO) { total, p -> total + p.salary }
    val factor = (if (player in starters) STARTER_PREMIUM else 1.0) *
        (if (player.star) STAR_PREMIUM else 1.0) *
        depthFactor(othersInPosition) *
        (if (payroll.isPositive && seller.cash < payroll * CASH_NEED_PAYROLL_MONTHS) CASH_NEED_DISCOUNT else 1.0)
    return roundedUp(value.cents * factor).coerceAtLeast(MIN_OFFER_CENTS)
}

/**
 * A resposta do clube da IA [seller] a [amount] por [player].
 *
 * - [releaseClause] paga (ou superada) → aceita sem conversa: a multa obriga o
 *   clube a liberar.
 * - Senão compara com [aiAskingPrice] pelas faixas de [NEGOTIABLE_RATIO] e
 *   [COUNTER_RATIO]. A contraproposta é sempre o preço pedido.
 *
 * [rng] só decide a faixa negociável. Vem com a seed de quem chama, então o
 * desfecho é reproduzível.
 */
fun aiSellerDecision(
    seller: Club,
    player: Player,
    amount: Money,
    value: Money,
    releaseClause: Money?,
    rng: Random,
): AiDecision {
    if (releaseClause != null && amount >= releaseClause) return AiDecision.Accept
    val asking = aiAskingPrice(seller, player, value)
    val ratio = amount.cents.toDouble() / asking.cents
    return when {
        ratio >= 1.0 -> AiDecision.Accept
        ratio >= NEGOTIABLE_RATIO ->
            if (rng.nextDouble() < (ratio - NEGOTIABLE_RATIO) / (1.0 - NEGOTIABLE_RATIO)) AiDecision.Accept
            else AiDecision.Counter(asking)
        ratio >= COUNTER_RATIO -> AiDecision.Counter(asking)
        else -> AiDecision.Reject
    }
}

/**
 * Cláusula de rescisão que vale para [player] no clube [seller], numa liga de
 * força [leagueStrength]: a do contrato, se houver. Jogador de clube da IA sem
 * multa no contrato ganha a padrão ([DEFAULT_RELEASE_CLAUSE_MULTIPLIER]), para
 * todo jogador do mundo ter um preço que obriga a liberar. Jogador de técnico
 * humano sem multa não tem cláusula: só o técnico dele decide.
 *
 * Livre não tem contrato e, portanto, não tem cláusula (`null`).
 */
fun releaseClauseOf(player: Player, seller: Club, leagueStrength: LeagueStrength): Money? {
    val contract = player.contract ?: return null
    return contract.releaseClause
        ?: if (seller.ownerId == null) defaultReleaseClause(player, leagueStrength) else null
}

/** A cláusula padrão de [player] numa liga de força [leagueStrength]. */
fun defaultReleaseClause(player: Player, leagueStrength: LeagueStrength): Money =
    roundedUp(fullContractValue(player, leagueStrength).cents.toDouble() * DEFAULT_RELEASE_CLAUSE_MULTIPLIER)

private const val STARTING_ELEVEN: Int = 11

/**
 * Folga do arredondamento para cima: `1,3 × 1,25` em `Double` dá
 * `1,6250000000000002`, e sem a folga um preço exato subiria um degrau inteiro.
 */
private const val ROUNDING_EPSILON: Double = 1e-6

private fun roundedUp(cents: Double): Money =
    Money(ceil(cents / PRICE_ROUNDING_CENTS - ROUNDING_EPSILON).toLong() * PRICE_ROUNDING_CENTS)
