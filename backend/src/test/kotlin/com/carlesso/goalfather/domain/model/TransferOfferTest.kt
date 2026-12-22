package com.carlesso.goalfather.domain.model

import org.junit.jupiter.api.assertThrows
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.carlesso.goalfather.domain.model.cents

/** Máquina de estados da proposta (issue #63) — sem Spring. */
class TransferOfferTest {

    private fun offer(slotsLeft: Int = 3, status: OfferStatus = OfferStatus.Pending) = TransferOffer(
        id = OfferId(1),
        buyerClubId = ClubId(1),
        buyerClubName = "Comprador",
        sellerClubId = ClubId(2),
        sellerClubName = "Vendedor",
        playerId = PlayerId(10),
        playerName = "Craque",
        amount = 500_000_00.cents,
        slotsLeft = slotsLeft,
        status = status,
    )

    private val terminals = listOf(
        OfferStatus.Accepted,
        OfferStatus.Rejected,
        OfferStatus.Withdrawn,
        OfferStatus.Expired(ExpiryReason.DEADLINE),
    )

    @Test
    fun `pendente aceita, recusa, retira e expira`() {
        assertEquals(OfferStatus.Accepted, offer().accept()?.status)
        assertEquals(OfferStatus.Rejected, offer().reject()?.status)
        assertEquals(OfferStatus.Withdrawn, offer().withdraw()?.status)
        assertEquals(
            OfferStatus.Expired(ExpiryReason.PLAYER_TRANSFERRED),
            offer().expire(ExpiryReason.PLAYER_TRANSFERRED)?.status,
        )
    }

    @Test
    fun `estado terminal nao tem transicao de saida`() {
        for (status in terminals) {
            val closed = offer(status = status)
            assertNull(closed.accept(), "accept a partir de $status")
            assertNull(closed.reject(), "reject a partir de $status")
            assertNull(closed.withdraw(), "withdraw a partir de $status")
            assertNull(closed.expire(ExpiryReason.DEADLINE), "expire a partir de $status")
        }
    }

    // ─── Contraproposta (issue #140) ────────────────────────────────────

    private val counterAmount = 700_000_00.cents

    @Test
    fun `contraproposta sai so da pendente e recomeca o prazo do comprador`() {
        val countered = offer(slotsLeft = 1).counter(counterAmount)
        assertEquals(OfferStatus.Countered(counterAmount), countered?.status)
        assertEquals(3, countered?.slotsLeft)
        assertNull(offer(status = OfferStatus.Countered(counterAmount)).counter(800_000_00.cents))
        for (status in terminals) assertNull(offer(status = status).counter(counterAmount), "counter a partir de $status")
    }

    @Test
    fun `contraproposta tem de subir o valor`() {
        assertThrows<IllegalArgumentException> { offer().counter(500_000_00.cents) }
    }

    @Test
    fun `comprador aceita a contraproposta pelo valor pedido`() {
        val accepted = offer(status = OfferStatus.Countered(counterAmount)).acceptCounter()
        assertEquals(OfferStatus.Accepted, accepted?.status)
        assertEquals(counterAmount, accepted?.amount)
        // Sem contraproposta não há o que aceitar.
        assertNull(offer().acceptCounter())
        for (status in terminals) assertNull(offer(status = status).acceptCounter(), "acceptCounter a partir de $status")
    }

    @Test
    fun `contraproposta e negociacao viva - retira, expira e anda no relogio, mas o vendedor nao responde de novo`() {
        val countered = offer(status = OfferStatus.Countered(counterAmount))
        assertEquals(true, countered.isOpen)
        assertEquals(false, countered.isPending)
        assertEquals(OfferStatus.Withdrawn, countered.withdraw()?.status)
        assertEquals(OfferStatus.Expired(ExpiryReason.MANAGER_LEFT), countered.expire(ExpiryReason.MANAGER_LEFT)?.status)
        assertEquals(2, countered.afterSlot().slotsLeft)
        assertEquals(OfferStatus.Expired(ExpiryReason.DEADLINE), offer(slotsLeft = 1, status = countered.status).afterSlot().status)
        assertNull(countered.accept())
        assertNull(countered.reject())
    }

    @Test
    fun `cada rodada consome uma rodada do prazo`() {
        val after = offer(slotsLeft = 3).afterSlot()

        assertEquals(2, after.slotsLeft)
        assertEquals(OfferStatus.Pending, after.status)
    }

    @Test
    fun `a ultima rodada do prazo expira a proposta por DEADLINE`() {
        val expired = offer(slotsLeft = 3).afterSlot().afterSlot().afterSlot()

        assertEquals(0, expired.slotsLeft)
        assertEquals(OfferStatus.Expired(ExpiryReason.DEADLINE), expired.status)
    }

    @Test
    fun `proposta resolvida nao anda no relogio`() {
        for (status in terminals) {
            val closed = offer(slotsLeft = 2, status = status)
            assertEquals(closed, closed.afterSlot(), "afterRound a partir de $status")
        }
    }

    @Test
    fun `virada expira a proposta cujo jogador saiu do vendedor (revisao PR 94)`() {
        val gone = offer(slotsLeft = 3).advance(playerStillWithSeller = false)
        assertEquals(OfferStatus.Expired(ExpiryReason.PLAYER_TRANSFERRED), gone.status)

        // Com o jogador no elenco, é só o relógio andando.
        assertEquals(offer(slotsLeft = 3).afterSlot(), offer(slotsLeft = 3).advance(playerStillWithSeller = true))
        // Resolvida não muda, saia o jogador ou não.
        val accepted = offer(status = OfferStatus.Accepted)
        assertEquals(accepted, accepted.advance(playerStillWithSeller = false))
    }

    @Test
    fun `involves reconhece os dois lados`() {
        assertEquals(true, offer().involves(ClubId(1)))
        assertEquals(true, offer().involves(ClubId(2)))
        assertEquals(false, offer().involves(ClubId(3)))
    }

    @Test
    fun `invariantes - valor positivo e clubes distintos`() {
        assertThrows<IllegalArgumentException> { offer().copy(amount = 0.cents) }
        assertThrows<IllegalArgumentException> { offer().copy(sellerClubId = ClubId(1)) }
    }
}
