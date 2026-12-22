package com.carlesso.goalfather.adapter.out.persistence

import com.carlesso.goalfather.application.port.`in`.PreContractClock
import com.carlesso.goalfather.application.port.`in`.PreContractUseCase
import com.carlesso.goalfather.application.port.`in`.RenewContractUseCase
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.PreContractRepository
import com.carlesso.goalfather.application.service.today
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.MAX_SALARY
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.Position
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.result.PreContractResult
import com.carlesso.goalfather.domain.result.RenewalResult
import com.carlesso.goalfather.test.GENEROUS_TERMS
import com.carlesso.goalfather.test.makePlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Pré-contrato (issue #141) contra o H2 real: as colunas da V29, a mudança de
 * clube numa transação só e a disputa com a renovação. Clubes na faixa 973_xxx.
 */
@SpringBootTest
class PreContractIntegrationTest {

    @Autowired private lateinit var clubRepo: ClubRepository
    @Autowired private lateinit var leagueRepo: LeagueRepository
    @Autowired private lateinit var preContracts: PreContractUseCase
    @Autowired private lateinit var clock: PreContractClock
    @Autowired private lateinit var pair: PreContractRepository
    @Autowired private lateinit var renewals: RenewContractUseCase

    private fun newClub(id: Long, expiring: Boolean = false): Club = runBlocking {
        val today = leagueRepo.today()
        val squad = (1L..12L).map { n ->
            val player = makePlayer(id * 100 + n, position = if (n == 1L) Position.GK else Position.MF, clubId = id)
            if (!expiring || n != 5L) return@map player
            player.copy(employment = Employment.UnderContract(ClubId(id), 10_000_00.cents, today.minusYears(1), today.plusDays(100)))
        }
        assertIs<ClubSaveResult.Saved>(
            clubRepo.save(Club(ClubId(id), "Pré FC $id", 1_000_000_00.cents, 10_000, squad, ownerId = id)),
        ).club
    }

    private suspend fun find(clubId: Long, playerId: PlayerId): Player? =
        clubRepo.findById(ClubId(clubId))?.squad?.firstOrNull { it.id == playerId }

    @Test
    fun `assinatura sobrevive ao banco e na data o jogador muda de clube`() = runBlocking {
        val buyer = newClub(973_001)
        val current = newClub(973_002, expiring = true)
        val playerId = PlayerId(973_002_05)
        // O teto do salário (US$ 100 milhões) não cabia na coluna INT antes da V29.
        val terms = ContractOffer(MAX_SALARY, years = 2, releaseClause = 5_000_000_00.cents)

        assertIs<PreContractResult.Signed>(preContracts.sign(buyer.id, current.id, playerId, terms))
        val pre = assertNotNull(find(973_002, playerId)?.preContract)
        assertEquals(terms, pre.terms)
        assertEquals(buyer.name, pre.toClubName)

        clock.complete(pre.effectiveFrom.minusDays(1))
        assertNotNull(find(973_002, playerId))

        clock.complete(pre.effectiveFrom)
        assertNull(find(973_002, playerId))
        val arrived = assertNotNull(find(973_001, playerId))
        assertEquals(MAX_SALARY, arrived.salary)
        assertEquals(terms.releaseClause, arrived.contract?.releaseClause)
        assertNull(arrived.preContract)
        assertEquals(buyer.cash, clubRepo.findById(buyer.id)?.cash, "sem taxa")
    }

    @Test
    fun `mudanca com leitura velha de um dos clubes nao grava nenhum`() = runBlocking {
        val to = newClub(973_011)
        val from = newClub(973_012)
        val player = from.squad.last()
        // Outra escrita chega ao comprador antes.
        assertIs<ClubSaveResult.Saved>(clubRepo.save(to.copy(cash = to.cash + 1.cents)))

        val result = pair.complete(
            from = from.copy(squad = from.squad - player),
            to = to.copy(squad = to.squad + player),
        )

        assertIs<ClubSaveResult.Conflict>(result)
        assertNotNull(find(973_012, player.id), "segue no clube de origem")
        assertNull(find(973_011, player.id))
    }

    @Test
    fun `renovacao e pre-contrato simultaneos - so um vale`() = runBlocking {
        val buyer = newClub(973_021)
        val current = newClub(973_022, expiring = true)
        val playerId = PlayerId(973_022_05)

        val signing = async(Dispatchers.IO) { preContracts.sign(buyer.id, current.id, playerId, GENEROUS_TERMS) }
        val renewal = async(Dispatchers.IO) { renewals.renew(current.id, playerId, GENEROUS_TERMS) }
        val signed = signing.await() is PreContractResult.Signed
        val renewed = renewal.await() is RenewalResult.Renewed

        assertEquals(1, listOf(signed, renewed).count { it }, "assinou=$signed renovou=$renewed")
        assertEquals(signed, find(973_022, playerId)?.preContract != null)
    }
}
