package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.CareerSpell
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.model.sumOfMoney

/*
 * Transferência internacional (issue #142): a proteção de menores e o mecanismo
 * de solidariedade da FIFA. Funções PURAS — quem busca clubes e grava é a
 * aplicação.
 */

/** A transferência de um clube para o outro cruza fronteira? O que conta é o país dos CLUBES. */
fun isInternational(seller: Club, buyer: Club): Boolean = seller.country.code != buyer.country.code

/**
 * Menor de 18 não se transfere entre países (artigo 19 do regulamento da FIFA).
 * As exceções reais (família que se muda, fronteira) não existem no jogo.
 */
fun isMinorInternationalTransfer(player: Player, seller: Club, buyer: Club): Boolean =
    player.age < ADULT_AGE && isInternational(seller, buyer)

/**
 * A mesma proteção para o LIVRE: sem clube de origem não há fronteira a cruzar,
 * e a FIFA cobre o caso pela nacionalidade — o menor só se registra no próprio
 * país (qualquer uma das duas nacionalidades serve). Sem isto, bastaria soltá-lo
 * no mercado para furar a regra acima.
 */
fun isForeignMinorRegistration(player: Player, buyer: Club): Boolean =
    player.age < ADULT_AGE && player.isForeignAt(buyer)

// ─── Carreira ───────────────────────────────────────────────────────────────

/** As idades de formação da FIFA: as temporadas dos 12 aos 23 anos, inclusive. */
val FORMATION_AGES: IntRange = 12..23

/**
 * A carreira de quem sai do clube em que está: fecha a passagem aberta na idade
 * atual. Carreira vazia é jogador de quem nada se sabe (veio do pack, ou da
 * base do clube): vale o clube atual como único formador, desde os 12.
 */
private fun Player.careerOnLeaving(): List<CareerSpell> {
    val club = contract?.clubId ?: return career
    return career.ifEmpty { listOf(CareerSpell(club, FORMATION_AGES.first)) }
        .map { if (it.untilAge == null) it.copy(untilAge = age) else it }
}

/** A carreira do jogador ao assinar [next]. Renovar com o mesmo clube não muda nada. */
internal fun Player.careerWith(next: Employment): List<CareerSpell> = when (next) {
    Employment.FreeAgent -> careerOnLeaving()
    is Employment.UnderContract ->
        if (next.clubId == contract?.clubId) career
        else careerOnLeaving() + CareerSpell(next.clubId, fromAge = age)
}

// ─── Solidariedade ──────────────────────────────────────────────────────────

/** Quanto de cada transferência internacional vai para os formadores: 5%. */
const val SOLIDARITY_PERCENT: Long = 5

/** A parte de um clube formador. */
data class SolidarityShare(val clubId: ClubId, val amount: Money)

/**
 * Temporadas COMPLETAS de formação de [this] em cada clube, do formador mais
 * antigo para o mais recente. A passagem aberta conta até a idade atual.
 * `LinkedHashMap` (o `mutableMapOf` do Kotlin) guarda a ordem de inserção: tirar
 * e recolocar a chave leva para o fim o clube a que ele voltou.
 */
internal fun Player.formationSeasons(): Map<ClubId, Int> {
    val seasons = mutableMapOf<ClubId, Int>()
    for (spell in career) {
        val count = (spell.fromAge until (spell.untilAge ?: age)).count { it in FORMATION_AGES }
        if (count > 0) seasons[spell.clubId] = count + (seasons.remove(spell.clubId) ?: 0)
    }
    return seasons
}

/**
 * Como os [SOLIDARITY_PERCENT]% de [fee] se dividem entre os formadores de
 * [player], na venda de [seller] para [buyer]. Vazia na venda nacional.
 *
 * Proporcional às temporadas de formação que o jogo conhece. Nenhuma conhecida
 * (jogador do pack, ou que só apareceu depois dos 23) → o clube atual vale como
 * formador, e a parte fica com o próprio vendedor.
 *
 * **Sem centavo perdido:** a divisão inteira trunca cada parte, e o que sobra
 * vai para o formador mais recente. A soma das partes é sempre o fundo inteiro.
 */
fun solidarityShares(player: Player, seller: Club, buyer: Club, fee: Money): List<SolidarityShare> {
    if (!isInternational(seller, buyer)) return emptyList()
    val fund = (fee.cents * SOLIDARITY_PERCENT / 100).cents
    if (!fund.isPositive) return emptyList()
    val seasons = player.formationSeasons().ifEmpty { mapOf(seller.id to 1) }
    val total = seasons.values.sum()
    val shares = seasons.map { (club, count) -> SolidarityShare(club, (fund.cents * count / total).cents) }
    val rest = fund - shares.sumOfMoney { it.amount }
    return (shares.dropLast(1) + shares.last().let { it.copy(amount = it.amount + rest) })
        .filter { it.amount.isPositive }
}
