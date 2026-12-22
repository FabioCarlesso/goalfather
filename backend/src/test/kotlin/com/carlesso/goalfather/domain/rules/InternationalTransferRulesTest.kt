package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.CareerSpell
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Countries
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.model.sumOfMoney
import com.carlesso.goalfather.domain.result.OfferResult
import com.carlesso.goalfather.domain.result.PreContractResult
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Menores entre países e solidariedade (issue #142) — regras puras, sem Spring. */
class InternationalTransferRulesTest {

    private val brazil = makeClub(id = 1, ownerId = 7, cash = 1_000_000_00)
    private val neighbour = makeClub(id = 3, ownerId = 9, cash = 1_000_000_00)
    private val england = makeClub(id = 2, ownerId = 8, cash = 1_000_000_00).copy(country = Countries.ENGLAND)
    private val fee = 100_000_00.cents

    private fun contract(club: Long) = Employment.UnderContract(
        ClubId(club), 1_000_00.cents, LocalDate.of(2026, 1, 1), LocalDate.of(2028, 12, 31),
    )

    private fun player(age: Int, club: Long = 1, career: List<CareerSpell> = emptyList()): Player =
        makePlayer(500, clubId = club).copy(age = age, employment = contract(club), career = career)

    private fun spell(club: Long, from: Int, until: Int? = null) = CareerSpell(ClubId(club), from, until)

    // ─── Menores ───────────────────────────────────────────────────────────

    @Test
    fun `menor de 18 nao se transfere entre paises, mas dentro do pais sim`() {
        assertTrue(isMinorInternationalTransfer(player(17), brazil, england))
        assertFalse(isMinorInternationalTransfer(player(18), brazil, england), "aos 18 já pode")
        assertFalse(isMinorInternationalTransfer(player(17), brazil, neighbour))
    }

    @Test
    fun `proposta e pre-contrato por menor de fora sao recusados`() {
        fun seller(age: Int) = brazil.copy(squad = (1L..13L).map { makePlayer(it, clubId = 1) } + player(age))
        val id = PlayerId(500)

        assertEquals(OfferResult.MinorInternationalTransfer(id, 18), offerBlocker(england, seller(17), id, fee))
        assertNull(offerBlocker(england, seller(18), id, fee))
        assertNull(offerBlocker(neighbour, seller(17), id, fee))

        val lastDay = LocalDate.of(2028, 12, 31)
        assertEquals(
            PreContractResult.MinorInternationalTransfer(id, 18),
            preContractBlocker(england, seller(17), id, incoming = 0, today = lastDay),
        )
        assertNull(preContractBlocker(neighbour, seller(17), id, incoming = 0, today = lastDay))
    }

    @Test
    fun `menor livre so assina no proprio pais, e a segunda nacionalidade conta`() {
        val free = player(17).released()
        assertTrue(isForeignMinorRegistration(free, england))
        assertFalse(isForeignMinorRegistration(free, brazil))
        assertFalse(isForeignMinorRegistration(free.copy(secondNationality = Countries.ENGLAND), england))
        assertFalse(isForeignMinorRegistration(free.copy(age = 18), england))
    }

    // ─── Carreira ──────────────────────────────────────────────────────────

    @Test
    fun `a primeira troca registra o clube antigo como formador desde os 12`() {
        val moved = player(20).signed(contract(club = 2))
        assertEquals(listOf(spell(1, 12, 20), spell(2, 20)), moved.career)
    }

    @Test
    fun `renovar nao mexe na carreira, e soltar fecha a passagem`() {
        assertTrue(player(20).signed(contract(club = 1)).career.isEmpty())

        val released = player(20).signed(contract(club = 2)).copy(age = 22).released()
        assertEquals(listOf(spell(1, 12, 20), spell(2, 20, 22)), released.career)

        // Um ano parado: ninguém o formou nesse intervalo.
        val back = released.copy(age = 23).signed(contract(club = 3))
        assertEquals(spell(3, 23), back.career.last())
        assertEquals(released.career, back.career.dropLast(1))
    }

    @Test
    fun `livre que o jogo nunca viu em clube comeca a carreira onde assina`() {
        val signed = player(20).copy(employment = Employment.FreeAgent).signed(contract(club = 3))
        assertEquals(listOf(spell(3, 20)), signed.career)
    }

    // ─── Solidariedade ─────────────────────────────────────────────────────

    @Test
    fun `5 por cento dividido pelas temporadas entre 12 e 23 anos`() {
        // Clube 3 dos 12 aos 18 (6), clube 1 dos 18 aos 26: só até os 23 contam (6).
        val target = player(26, career = listOf(spell(3, 12, 18), spell(1, 18)))
        assertEquals(
            listOf(SolidarityShare(ClubId(3), 2_500_00.cents), SolidarityShare(ClubId(1), 2_500_00.cents)),
            solidarityShares(target, brazil, england, fee),
        )
    }

    @Test
    fun `venda nacional nao gera solidariedade`() {
        val target = player(26, career = listOf(spell(3, 12, 18), spell(1, 18)))
        assertTrue(solidarityShares(target, brazil, neighbour, fee).isEmpty())
    }

    @Test
    fun `o resto da divisao vai para o formador mais recente e a soma bate sempre`() {
        // 5% de US$ 200,20 = 1001 centavos; três partes iguais dão 333, sobram 2.
        val thirds = player(24, career = listOf(spell(3, 12, 16), spell(4, 16, 20), spell(1, 20)))
        val shares = solidarityShares(thirds, brazil, england, 200_20.cents)
        assertEquals(listOf(333L, 333L, 335L), shares.map { it.amount.cents })

        for (cents in 200_00L..205_00L) {
            for (split in 13..22) {
                val target = player(24, career = listOf(spell(3, 12, split), spell(1, split)))
                val sum = solidarityShares(target, brazil, england, cents.cents).sumOfMoney { it.amount }
                assertEquals(cents * 5 / 100, sum.cents, "taxa $cents, troca aos $split")
            }
        }
    }

    @Test
    fun `clube a que ele voltou soma as passagens e conta como o mais recente`() {
        val target = player(24, career = listOf(spell(3, 12, 14), spell(1, 14, 20), spell(3, 20, 23), spell(1, 23)))
        assertEquals(mapOf(ClubId(3) to 5, ClubId(1) to 7), target.formationSeasons())
        assertEquals(listOf(ClubId(3), ClubId(1)), target.formationSeasons().keys.toList())
    }

    @Test
    fun `sem dado de formacao o clube atual e o formador`() {
        val all = listOf(SolidarityShare(ClubId(1), 5_000_00.cents))
        assertEquals(all, solidarityShares(player(27), brazil, england, fee), "nunca trocou de clube")
        assertEquals(
            all,
            solidarityShares(player(27, career = listOf(spell(3, 25, 26), spell(1, 26))), brazil, england, fee),
            "só apareceu depois dos 23",
        )
    }

    @Test
    fun `quem saiu na mesma idade em que chegou nao formou ninguem`() {
        val target = player(21, career = listOf(spell(3, 12, 20), spell(4, 20, 20), spell(1, 20)))
        assertEquals(setOf(ClubId(3), ClubId(1)), target.formationSeasons().keys)
    }

}
