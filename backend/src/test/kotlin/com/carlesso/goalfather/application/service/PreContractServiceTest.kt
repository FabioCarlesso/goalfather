package com.carlesso.goalfather.application.service

import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.ContractTalksRepository
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.MarketRepository
import com.carlesso.goalfather.application.port.out.PlayerRegistrationRepository
import com.carlesso.goalfather.application.port.out.PreContractRepository
import com.carlesso.goalfather.application.port.out.TransferWindowRepository
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.Countries
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Matchday
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Round
import com.carlesso.goalfather.domain.model.Slot
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.model.world.TransferWindow
import com.carlesso.goalfather.domain.result.PreContractResult
import com.carlesso.goalfather.domain.result.RenewalResult
import com.carlesso.goalfather.domain.result.TransferResult
import com.carlesso.goalfather.domain.rules.RefusalReason
import com.carlesso.goalfather.test.GENEROUS_TERMS
import com.carlesso.goalfather.test.InMemoryCatalogRepository
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pré-contrato no serviço (issue #141): assinar, esperar a data e mudar de clube. Sem Spring. */
class PreContractServiceTest {

    private var today: LocalDate = LocalDate.of(2026, 9, 6)
    private val start = LocalDate.of(2027, 1, 4)

    private val target = makePlayer(212, clubId = 2).copy(
        employment = Employment.UnderContract(ClubId(2), 10_000_00.cents, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)),
    )
    private val clubs = listOf(
        makeClub(id = 1, name = "Comprador", ownerId = 7),
        makeClub(id = 2, name = "Atual", ownerId = 8).copy(squad = (201L..211L).map { makePlayer(it, clubId = 2) } + target),
    ).associateBy { it.id }.toMutableMap()

    private val clubRepo: ClubRepository = mockk {
        coEvery { findAll() } answers { clubs.values.toList() }
        coEvery { findById(any()) } answers { clubs[ClubId(firstArg<Long>())] }
        coEvery { save(any()) } answers { saved(firstArg()) }
    }
    private val leagueRepo: LeagueRepository = mockk {
        coEvery { findLatest() } answers { Round(Matchday.of(today, Slot.WEEKEND), season = today.year, matches = emptyList()) }
        coEvery { currentStandings() } returns emptyList()
    }
    private val registrations: PlayerRegistrationRepository = mockk(relaxed = true)
    private val windowRepo: TransferWindowRepository = mockk {
        coEvery { findAll() } returns listOf(TransferWindow(Countries.BRAZIL, start, LocalDate.of(2027, 3, 2)))
    }
    private val catalog = InMemoryCatalogRepository(emptyList())
    private var conflicts = 0
    private val pair = PreContractRepository { from, to ->
        if (conflicts-- > 0) return@PreContractRepository ClubSaveResult.Conflict(from.id)
        saved(from)
        saved(to)
    }
    private val service =
        PreContractService(clubRepo, leagueRepo, catalog, pair, TransferWindowGuard(windowRepo, registrations) { today })

    private fun saved(club: Club): ClubSaveResult {
        clubs[club.id] = club
        return ClubSaveResult.Saved(club)
    }

    private fun club(id: Long) = clubs.getValue(ClubId(id))
    private fun playerAt(clubId: Long) = club(clubId).squad.firstOrNull { it.id == target.id }
    private suspend fun sign(offer: ContractOffer = GENEROUS_TERMS) = service.sign(ClubId(1), ClubId(2), target.id, offer)

    @Test
    fun `assina fora da janela e o jogador segue no clube atual`() = runTest {
        val signed = assertIs<PreContractResult.Signed>(sign())

        val pre = assertNotNull(playerAt(2)?.preContract)
        assertEquals(pre, signed.player.preContract)
        assertEquals("Comprador", pre.toClubName)
        assertEquals(start, pre.effectiveFrom)
        assertEquals(target.salary, playerAt(2)?.salary, "o contrato atual não muda")
        assertNull(playerAt(1))
    }

    @Test
    fun `na data muda de clube sem taxa, com o contrato combinado`() = runTest {
        sign()
        val (buyerCash, currentCash) = club(1).cash to club(2).cash

        today = start.minusDays(1)
        service.complete(today)
        assertNotNull(playerAt(2), "ainda não chegou o dia")

        today = LocalDate.of(2027, 1, 10)
        service.complete(today)

        assertNull(playerAt(2))
        val contract = assertNotNull(playerAt(1)?.contract)
        assertEquals(ClubId(1), contract.clubId)
        assertEquals(GENEROUS_TERMS.salary, contract.salary)
        assertEquals(today, contract.start)
        assertEquals(LocalDate.of(2028, 12, 31), contract.end, "2 temporadas: 2027 e 2028")
        assertNull(contract.preContract)
        assertEquals(buyerCash, club(1).cash)
        assertEquals(currentCash, club(2).cash)
        coVerify(exactly = 1) { registrations.record(target.id, ClubId(1), today) }

        // Repetir o encaixe não muda mais nada.
        service.complete(today)
        assertEquals(1, clubs.values.flatMap { it.squad }.count { it.id == target.id })
    }

    @Test
    fun `depois de assinado o clube atual nao renova nem vende`() = runTest {
        sign()
        val pre = assertNotNull(playerAt(2)?.preContract)

        val renewal = RenewContractService(clubRepo, leagueRepo, catalog, ContractTalksRepository.NONE)
            .renew(ClubId(2), target.id, GENEROUS_TERMS)
        assertEquals(RenewalResult.PreContractSigned(target.id, pre), renewal)

        val market: MarketRepository = mockk()
        val sale = SellPlayerService(clubRepo, market, catalog, leagueRepo).execute(ClubId(2), target.id)
        assertEquals(TransferResult.PreContractSigned(target.id, pre), sale)
        assertNotNull(playerAt(2))
    }

    @Test
    fun `renovado antes, o jogador nao esta mais em fim de contrato`() = runTest {
        RenewContractService(clubRepo, leagueRepo, catalog, ContractTalksRepository.NONE)
            .renew(ClubId(2), target.id, GENEROUS_TERMS)

        assertEquals(PreContractResult.TooEarly(target.id, LocalDate.of(2027, 7, 4)), sign())
    }

    @Test
    fun `o jogador pode recusar os termos`() = runTest {
        val refused = assertIs<PreContractResult.PlayerRefused>(sign(ContractOffer(Money.dollars(1), years = 2)))
        assertEquals(RefusalReason.LOW_SALARY, refused.refusal.reason)
        assertNull(playerAt(2)?.preContract)
    }

    @Test
    fun `sem calendario de janelas nao ha data de mudanca`() = runTest {
        coEvery { windowRepo.findAll() } returns emptyList()
        assertEquals(PreContractResult.NoTransferWindow, sign())
    }

    @Test
    fun `conflito de lock na mudanca e refeito, e se persistir fica para o proximo encaixe`() = runTest {
        sign()
        today = start
        conflicts = 1
        service.complete(today)
        assertNotNull(playerAt(1), "refeito no mesmo encaixe")
        assertTrue(playerAt(2) == null)
    }

    @Test
    fun `conflito que persiste deixa o jogador onde esta ate o proximo encaixe`() = runTest {
        sign()
        today = start
        conflicts = MAX_CLUB_WRITE_ATTEMPTS
        service.complete(today)
        assertNotNull(playerAt(2)?.preContract)

        service.complete(today.plusDays(3))
        assertNotNull(playerAt(1))
    }
}
