package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Countries
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PreContract
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.model.world.TransferWindow
import com.carlesso.goalfather.domain.model.world.TransferWindowScope
import com.carlesso.goalfather.domain.result.OfferResult
import com.carlesso.goalfather.domain.result.PreContractResult
import com.carlesso.goalfather.test.GENEROUS_TERMS
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pré-contrato (issue #141) — regras puras, com datas nas bordas. */
class PreContractRulesTest {

    private val end = LocalDate.of(2026, 12, 31)
    private val firstDay = LocalDate.of(2026, 7, 4) // 31/12 menos 180 dias

    private fun contract(end: LocalDate = this.end, club: Long = 2, pre: PreContract? = null) =
        Employment.UnderContract(ClubId(club), 10_000_00.cents, LocalDate.of(2026, 1, 1), end, preContract = pre)

    private fun preContractWith(club: Long) =
        PreContract(ClubId(club), "Clube $club", GENEROUS_TERMS, LocalDate.of(2027, 1, 4))

    private fun Club.with(id: Long, transform: (Player) -> Player): Club =
        copy(squad = squad.map { if (it.id.value == id) transform(it) else it })

    /** Clube 2, com os ids 201.. e o 201 em fim de contrato. */
    private fun current(ownerId: Long? = null, size: Int = 14, pre: PreContract? = null): Club =
        makeClub(id = 2, ownerId = ownerId).copy(squad = (201L until 201L + size).map { makePlayer(it, clubId = 2) })
            .with(201) { it.copy(employment = contract(pre = pre)) }

    private val buyer = makeClub(id = 1, ownerId = 7)
    private val target = current().squad.first().id

    // ─── Prazo ─────────────────────────────────────────────────────────────

    @Test
    fun `assina a partir de exatos 180 dias do termino, nao antes`() {
        assertEquals(firstDay, preContractEligibleFrom(contract()))
        assertFalse(canSignPreContract(contract(), firstDay.minusDays(1)), "181 dias")
        assertTrue(canSignPreContract(contract(), firstDay), "180 dias")
        assertTrue(canSignPreContract(contract(), end), "último dia")
        assertFalse(canSignPreContract(contract(), end.plusDays(1)), "contrato já terminou")
    }

    @Test
    fun `oferta com mais de 180 dias e recusada e diz a partir de quando`() {
        assertEquals(
            PreContractResult.TooEarly(target, firstDay),
            preContractBlocker(buyer, current(), target, incoming = 0, today = firstDay.minusDays(1)),
        )
        assertNull(preContractBlocker(buyer, current(), target, incoming = 0, today = firstDay))
    }

    // ─── Data da mudança ───────────────────────────────────────────────────

    private val windows = listOf(
        TransferWindow(Countries.BRAZIL, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 3, 2)),
        TransferWindow(Countries.ENGLAND, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 1)),
        TransferWindow(Countries.BRAZIL, LocalDate.of(2027, 7, 19), LocalDate.of(2027, 9, 10)),
    )

    @Test
    fun `a mudanca cai no primeiro dia de janela do comprador depois do termino`() {
        val bra = Countries.BRAZIL.code
        val eng = Countries.ENGLAND.code
        assertEquals(LocalDate.of(2027, 1, 4), preContractStart(end, buyer = bra, origin = bra, windows = windows))
        // Janela já aberta no dia seguinte ao término: muda nele.
        assertEquals(LocalDate.of(2027, 1, 1), preContractStart(end, buyer = eng, origin = bra, windows = windows))
        // Europeu que termina em maio espera a janela de julho da CBF.
        assertEquals(LocalDate.of(2027, 7, 19), preContractStart(LocalDate.of(2027, 5, 31), buyer = bra, origin = eng, windows = windows))
        assertNull(preContractStart(end, buyer = bra, origin = bra, windows = emptyList()), "federação sem calendário")
    }

    @Test
    fun `quem vem de fora nao entra pela janela so domestica`() {
        val domestic = TransferWindow(Countries.BRAZIL, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 3), TransferWindowScope.DOMESTIC_ONLY)
        val all = windows + domestic
        val bra = Countries.BRAZIL.code
        assertEquals(LocalDate.of(2027, 1, 1), preContractStart(end, bra, origin = bra, windows = all))
        assertEquals(LocalDate.of(2027, 1, 4), preContractStart(end, bra, origin = Countries.ENGLAND.code, windows = all))
    }

    // ─── Bloqueios ─────────────────────────────────────────────────────────

    @Test
    fun `quem ja assinou nao assina de novo, nem com o mesmo clube`() {
        val signed = preContractWith(1)
        assertEquals(
            PreContractResult.PreContractSigned(target, signed),
            preContractBlocker(buyer, current(pre = signed), target, incoming = 1, today = end),
        )
    }

    @Test
    fun `o proprio clube e o jogador de fora do elenco nao valem`() {
        val same = current(ownerId = 7)
        assertIs<PreContractResult.PlayerNotAvailable>(preContractBlocker(same, same, target, 0, end))
        assertIs<PreContractResult.PlayerNotAvailable>(preContractBlocker(buyer, current(), buyer.squad.first().id, 0, end))
    }

    @Test
    fun `elenco do comprador e projetado para a data da mudanca`() {
        val full = buyer.copy(squad = (1L..25L).map { makePlayer(it) })
        assertEquals(PreContractResult.SquadFull(25), preContractBlocker(full, current(), target, 0, end))
        // Um contrato que vence junto abre a vaga; um pré-contrato já assinado a ocupa.
        val opening = full.with(3) { it.copy(employment = contract(club = 1)) }
        assertNull(preContractBlocker(opening, current(), target, incoming = 0, today = end))
        assertEquals(PreContractResult.SquadFull(25), preContractBlocker(opening, current(), target, incoming = 1, today = end))
    }

    @Test
    fun `clube da IA nao perde jogador se ficasse sem time, contando quem ja assinou`() {
        assertEquals(
            PreContractResult.SellerSquadInvalid(SquadViolation.TOO_FEW_PLAYERS, MIN_SQUAD_SIZE),
            preContractBlocker(buyer, current(size = 11), target, 0, end),
        )
        // 12, com um já de saída: o próximo deixaria 10.
        val leaving = current(size = 12).with(205) { it.copy(employment = contract(pre = preContractWith(9))) }
        assertIs<PreContractResult.SellerSquadInvalid>(preContractBlocker(buyer, leaving, target, 0, end))
        // O técnico humano responde pelo próprio elenco.
        assertNull(preContractBlocker(buyer, current(ownerId = 8, size = 11), target, 0, end))
    }

    @Test
    fun `depois de assinado, so o novo clube ainda pode comprar`() {
        val amount = 100_000_00.cents
        assertNull(offerBlocker(buyer, current(pre = preContractWith(1)), target, amount), "antecipar a chegada")
        assertIs<OfferResult.PreContractSigned>(offerBlocker(buyer, current(pre = preContractWith(9)), target, amount))
    }

    @Test
    fun `IA nao vende contando com quem ja esta de saida`() {
        val leaving = current(size = 12).with(205) { it.copy(employment = contract(pre = preContractWith(9))) }
        assertIs<OfferResult.SellerSquadInvalid>(offerBlocker(buyer, leaving, target, 100_000_00.cents))
    }

    // ─── Virada e vínculo ──────────────────────────────────────────────────

    @Test
    fun `na virada quem assinou nao sai livre nem e renovado`() {
        for (owner in listOf<Long?>(null, 8L)) {
            val club = current(ownerId = owner, pre = preContractWith(1))
            val turn = contractTurnover(club, endedSeason = 2026, targetSize = club.squad.size)
            assertTrue(turn.released.isEmpty() && turn.renewed.isEmpty(), "dono $owner")
            assertEquals(club.squad, turn.squad)
        }
    }

    @Test
    fun `quem esta de saida nao conta para o alvo da IA - a vaga e da base`() {
        // Alvo 14: 15 no elenco, mas um já está de saída. Ninguém mais sobra.
        val club = current(size = 15, pre = preContractWith(1)).with(210) { it.copy(employment = contract()) }
        assertTrue(contractTurnover(club, 2026, targetSize = 14).released.isEmpty())
        assertEquals(1, contractTurnover(club, 2026, targetSize = 13).released.size)
    }

    @Test
    fun `transferencia sem termos nao leva o pre-contrato junto`() {
        val moved = current(pre = preContractWith(1)).squad.first().transferredTo(buyer, today = end)
        assertNull(moved.preContract)
    }

    @Test
    fun `pre-contrato com o proprio clube ou antes do termino nao e representavel`() {
        assertFailsWith<IllegalArgumentException> { contract(club = 2, pre = preContractWith(2)) }
        assertFailsWith<IllegalArgumentException> { contract(pre = preContractWith(1).copy(effectiveFrom = end)) }
    }
}
