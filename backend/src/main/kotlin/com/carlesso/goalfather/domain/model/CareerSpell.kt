package com.carlesso.goalfather.domain.model

import kotlinx.serialization.Serializable

/**
 * Uma passagem do jogador por um clube (issue #142), em IDADES: chegou com
 * [fromAge] e saiu com [untilAge] (`null` = ainda está lá). O jogo não guarda
 * data de nascimento, e a idade só anda na virada da temporada; então a
 * diferença entre as duas É o número de temporadas completas no clube. É também
 * o que a solidariedade da FIFA pergunta: onde ele jogou entre os 12 e os 23.
 */
@Serializable
data class CareerSpell(val clubId: ClubId, val fromAge: Int, val untilAge: Int? = null) {
    init {
        require(untilAge == null || untilAge >= fromAge) { "passagem termina antes de começar: $fromAge..$untilAge" }
    }
}
