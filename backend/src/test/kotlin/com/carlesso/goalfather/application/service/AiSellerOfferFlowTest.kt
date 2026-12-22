package com.carlesso.goalfather.application.service

import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.TransferCompletion
import com.carlesso.goalfather.application.port.out.TransferOfferRepository
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.OfferId
import com.carlesso.goalfather.domain.model.OfferStatus
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.Round
import com.carlesso.goalfather.domain.model.RoundStatus
import com.carlesso.goalfather.domain.model.SolidarityPayment
import com.carlesso.goalfather.domain.model.TrainingFocus
import com.carlesso.goalfather.domain.model.TransferOffer
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.result.OfferResult
import com.carlesso.goalfather.domain.rules.MARKET_REFERENCE_STRENGTH
import com.carlesso.goalfather.domain.rules.aiAskingPrice
import com.carlesso.goalfather.domain.rules.defaultReleaseClause
import com.carlesso.goalfather.domain.rules.squadMarketValue
import com.carlesso.goalfather.test.GENEROUS_TERMS
import com.carlesso.goalfather.test.InMemoryCatalogRepository
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import com.carlesso.goalfather.test.md
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Comprar de um clube da IA (issue #140), de ponta a ponta no serviço: a
 * proposta nasce, a virada do encaixe traz a decisão da IA e o acordo vira
 * transferência. Repositórios em memória em vez de mocks, para o estado andar
 * de verdade entre os passos.
 */
class AiSellerOfferFlowTest {

    private val buyerOwner = 10L
    private val catalog = InMemoryCatalogRepository()
    private val leagueRepo: LeagueRepository = mockk {
        coEvery { findLatest() } returns Round(matchday = md(4), season = 2026, status = RoundStatus.Scheduled, matches = emptyList())
        coEvery { currentStandings() } returns emptyList()
    }

    private val buyer = makeClub(id = 1, name = "Comprador", cash = 1_000_000_00, squadSize = 11, ownerId = buyerOwner)

    /** 12 meias (ids 101..112): o 112 é o reserva, e vendê-lo deixa o elenco com 11. */
    private val ai = makeClub(id = 2, name = "Clube da IA", cash = 50_000_00, squadSize = 0, ownerId = null)
        .copy(squad = (101L..112L).map { makePlayer(it, clubId = 2) })
    private val target = ai.squad.last()

    private val clubs = FakeClubs(listOf(buyer, ai))
    private val offers = FakeOffers(clubs)
    private val service = TransferOfferService(offers, clubs, leagueRepo, catalog)

    private suspend fun asking(): Money =
        aiAskingPrice(ai, target, squadMarketValue(target, ai, catalog.findAll(), md(4).date))

    private suspend fun propose(amount: Money): OfferResult =
        service.create(buyer.id, ai.id, target.id, amount, GENEROUS_TERMS, requesterId = buyerOwner)

    private fun soleOffer(): TransferOffer = offers.all().single()

    @Test
    fun `proposta pelo preco pedido nasce pendente e a IA aceita na virada`() = runTest {
        val price = asking()
        assertIs<OfferResult.Success>(propose(price))
        assertEquals(OfferStatus.Pending, soleOffer().status)

        service.decide(md(4))

        assertEquals(OfferStatus.Accepted, soleOffer().status)
        assertTrue(clubs.byId(buyer.id).squad.any { it.id == target.id })
        assertEquals(11, clubs.byId(ai.id).squad.size)
        assertEquals(ai.cash + price, clubs.byId(ai.id).cash)
        assertEquals(buyer.cash - price, clubs.byId(buyer.id).cash)
        // O contrato assinado é o que o jogador aceitou na proposta (#138).
        assertEquals(GENEROUS_TERMS.salary, assertNotNull(clubs.byId(buyer.id).squad.last().contract).salary)
    }

    @Test
    fun `proposta abaixo vira contraproposta, e o comprador fecha pelo valor pedido`() = runTest {
        val price = asking()
        propose(Money(price.cents * 8 / 10))

        service.decide(md(4))
        assertEquals(OfferStatus.Countered(price), soleOffer().status)
        // Nada mudou de mãos ainda.
        assertEquals(ai.squad.size, clubs.byId(ai.id).squad.size)

        val result = service.acceptCounter(soleOffer().id, requesterId = buyerOwner)

        assertIs<OfferResult.Success>(result)
        assertEquals(price, result.offer.amount)
        assertEquals(buyer.cash - price, clubs.byId(buyer.id).cash)
        assertTrue(clubs.byId(buyer.id).squad.any { it.id == target.id })
    }

    @Test
    fun `so o dono do comprador aceita a contraproposta, e a virada nao responde de novo`() = runTest {
        propose(Money(asking().cents * 8 / 10))
        service.decide(md(4))
        val countered = soleOffer()

        assertEquals(OfferResult.NotOwner, service.acceptCounter(countered.id, requesterId = 999))
        service.decide(md(5))
        assertEquals(countered.status, soleOffer().status)
    }

    @Test
    fun `proposta muito abaixo e recusada`() = runTest {
        propose(Money(asking().cents / 2))

        service.decide(md(4))

        assertEquals(OfferStatus.Rejected, soleOffer().status)
        assertEquals(ai.squad.size, clubs.byId(ai.id).squad.size)
    }

    @Test
    fun `multa paga transfere ja na criacao, sem esperar a virada`() = runTest {
        val clause = defaultReleaseClause(target, MARKET_REFERENCE_STRENGTH)

        val result = propose(clause)

        assertIs<OfferResult.Success>(result)
        assertEquals(OfferStatus.Accepted, result.offer.status)
        assertTrue(clubs.byId(buyer.id).squad.any { it.id == target.id })
        assertEquals(ai.cash + clause, clubs.byId(ai.id).cash)
    }

    @Test
    fun `IA aceitou mas o comprador ficou sem caixa - a proposta e recusada`() = runTest {
        propose(asking())
        clubs.save(clubs.byId(buyer.id).copy(cash = Money.ZERO))

        service.decide(md(4))

        assertEquals(OfferStatus.Rejected, soleOffer().status)
        assertEquals(ai.squad.size, clubs.byId(ai.id).squad.size)
    }

    @Test
    fun `a virada nao decide pelo vendedor humano`() = runTest {
        clubs.save(clubs.byId(ai.id).copy(ownerId = 20))
        propose(asking())

        service.decide(md(4))

        assertEquals(OfferStatus.Pending, soleOffer().status)
    }

    // ─── Fakes ──────────────────────────────────────────────────────────

    private class FakeClubs(initial: List<Club>) : ClubRepository {
        private val clubs = initial.associateBy { it.id }.toMutableMap()
        fun byId(id: ClubId): Club = clubs.getValue(id)
        override suspend fun findById(id: ClubId): Club? = clubs[id]
        override suspend fun findAll(): List<Club> = clubs.values.sortedBy { it.id.value }
        override suspend fun findAvailable(): List<Club> = findAll().filter { it.ownerId == null }
        override suspend fun save(club: Club): ClubSaveResult {
            clubs[club.id] = club
            return ClubSaveResult.Saved(club)
        }
        override suspend fun updateTicketPrice(id: ClubId, ticketPriceCents: Money): Club? = null
        override suspend fun updateTrainingFocus(id: ClubId, focus: TrainingFocus): Club? = null
    }

    /** Propostas em memória com o mesmo compare-and-set do adapter: só grava a que ainda está aberta. */
    private class FakeOffers(private val clubs: FakeClubs) : TransferOfferRepository {
        private val offers = sortedMapOf<Long, TransferOffer>()
        private var nextId = 1L
        fun all(): List<TransferOffer> = offers.values.toList()

        override suspend fun create(offer: TransferOffer): TransferOffer =
            offer.copy(id = OfferId(nextId++)).also { offers[it.id.value] = it }
        override suspend fun findById(id: OfferId): TransferOffer? = offers[id.value]
        override suspend fun findByClub(clubId: ClubId): List<TransferOffer> = all().filter { it.involves(clubId) }
        override suspend fun findPending(): List<TransferOffer> = all().filter { it.isOpen }
        override suspend fun findPendingForPlayer(playerId: PlayerId): List<TransferOffer> =
            findPending().filter { it.playerId == playerId }
        override suspend fun saveIfPending(offer: TransferOffer): Boolean {
            if (offers[offer.id.value]?.isOpen != true) return false
            offers[offer.id.value] = offer
            return true
        }
        override suspend fun completeTransfer(
            accepted: TransferOffer,
            seller: Club,
            buyer: Club,
            rivals: List<TransferOffer>,
            solidarity: List<SolidarityPayment>,
        ): TransferCompletion {
            if (!saveIfPending(accepted)) return TransferCompletion.OfferNoLongerPending
            clubs.save(seller)
            clubs.save(buyer)
            rivals.forEach { saveIfPending(it) }
            return TransferCompletion.Completed
        }
    }
}
