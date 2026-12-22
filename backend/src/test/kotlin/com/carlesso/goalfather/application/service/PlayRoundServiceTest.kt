package com.carlesso.goalfather.application.service

import java.time.LocalDate
import com.carlesso.goalfather.domain.model.Matchday
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.test.InMemoryCatalogRepository
import com.carlesso.goalfather.test.leagueMatch
import com.carlesso.goalfather.test.testStandings
import com.carlesso.goalfather.application.port.`in`.AiSellerDesk
import com.carlesso.goalfather.application.port.`in`.PreContractClock
import com.carlesso.goalfather.application.port.out.ClubClaimRepository
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.MarketRepository
import com.carlesso.goalfather.application.port.out.PlayerRepository
import com.carlesso.goalfather.application.port.out.RoundReadinessRepository
import com.carlesso.goalfather.application.port.out.SeasonHistoryRepository
import com.carlesso.goalfather.application.port.out.TransferOfferRepository
import com.carlesso.goalfather.application.port.out.PlayerRegistrationRepository
import com.carlesso.goalfather.application.port.out.TransferWindowRepository
import com.carlesso.goalfather.domain.model.world.TransferWindow
import com.carlesso.goalfather.domain.event.MatchEvent
import com.carlesso.goalfather.domain.event.RoundEvent
import com.carlesso.goalfather.domain.model.Availability
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Division
import com.carlesso.goalfather.domain.model.ExpiryReason
import com.carlesso.goalfather.domain.model.Formation
import com.carlesso.goalfather.domain.model.Lineup
import com.carlesso.goalfather.domain.model.MarketEntry
import com.carlesso.goalfather.domain.model.OfferId
import com.carlesso.goalfather.domain.model.OfferStatus
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.Round
import com.carlesso.goalfather.domain.model.RoundFinance
import com.carlesso.goalfather.domain.model.RoundMatch
import com.carlesso.goalfather.domain.model.RoundStage
import com.carlesso.goalfather.domain.model.RoundStatus
import com.carlesso.goalfather.domain.model.Countries
import com.carlesso.goalfather.domain.model.SeasonRecord
import com.carlesso.goalfather.domain.model.Suspension
import com.carlesso.goalfather.domain.model.StandingRow
import com.carlesso.goalfather.domain.model.Standings
import com.carlesso.goalfather.domain.model.TrainingFocus
import com.carlesso.goalfather.domain.model.TransferOffer
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.rules.BENCH_STAMINA_RECOVERY
import com.carlesso.goalfather.domain.rules.worldPlan
import com.carlesso.goalfather.test.COPA_DO_BRASIL
import com.carlesso.goalfather.test.SERIE_A
import com.carlesso.goalfather.test.brazilCatalog
import com.carlesso.goalfather.test.InMemoryCupRepository
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import com.carlesso.goalfather.test.md
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlayRoundServiceTest {

    private val clubRepo: ClubRepository = mockk()
    private val leagueRepo: LeagueRepository = mockk()
    // relaxed: o reset de prontidão (issue #20) é efeito colateral; só alguns
    // testes o verificam explicitamente, os demais ignoram.
    private val readinessRepo: RoundReadinessRepository = mockk(relaxed = true)
    // relaxed: mercado e jogadores soltos só importam na virada de temporada
    // (issue #55); os testes que os verificam stubam explicitamente.
    private val marketRepo: MarketRepository = mockk(relaxed = true)
    private val playerRepo: PlayerRepository = mockk(relaxed = true)
    // relaxed: o histórico (issue #60) só é gravado na virada de temporada; os
    // testes que o inspecionam capturam o record explicitamente.
    private val historyRepo: SeasonHistoryRepository = mockk(relaxed = true)
    // Copa (issue #61): fake em memória, vazia por padrão — os testes de liga
    // seguem sem copa; os de copa a semeiam.
    private val cupRepo = InMemoryCupRepository()
    // relaxed: só a demissão (issue #62) libera clube; os testes que a
    // verificam checam a chamada explicitamente.
    private val claimRepo: ClubClaimRepository = mockk(relaxed = true)
    // relaxed: só os testes do prazo das propostas (issue #63) o stubam.
    private val offerRepo: TransferOfferRepository = mockk(relaxed = true)
    private val service =
        PlayRoundService(clubRepo, leagueRepo, readinessRepo, marketRepo, playerRepo, historyRepo, cupRepo, claimRepo, offerRepo, InMemoryCatalogRepository())

    private val homeClub = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80)
    private val awayClub = makeClub(id = 2, name = "Away FC", squadSize = 11, overall = 70)

    // `InProgress`: o estado em que o WS encontra o encaixe depois de um
    // `POST /round/play` com sucesso. `Scheduled` não simula (issue #151).
    private val round = Round(
        matchday = md(1),
        season = 2026,
        status = RoundStatus.InProgress,
        matches = listOf(
            leagueMatch(
                matchId = 1001,
                homeClubId = ClubId(1),
                awayClubId = ClubId(2),
                homeClubName = "Home FC",
                awayClubName = "Away FC",
            ),
        ),
    )

    private val standings = testStandings(
        season = 2026,
        round = 0,
        rows = listOf(
            StandingRow(position = 1, clubId = ClubId(1), clubName = "Home FC"),
            StandingRow(position = 2, clubId = ClubId(2), clubName = "Away FC"),
        ),
    )

    @Test
    fun `encaixe Scheduled - so RoundNotStarted, sem simular nem gravar nada`() = runTest {
        // Issue #151: o gate de prontidão vale no stream, não só no `play`.
        // Mocks estritos de clube/liga: qualquer leitura de clube ou escrita
        // além do `findRound` estouraria por falta de stub.
        coEvery { leagueRepo.findRound(md(1)) } returns round.copy(status = RoundStatus.Scheduled)

        val events = service.stream(md(1)).toList()

        assertEquals(listOf<RoundEvent>(RoundEvent.RoundNotStarted), events)
        coVerify(exactly = 0) { leagueRepo.finishRound(any()) }
        coVerify(exactly = 0) { leagueRepo.saveStandings(any()) }
        coVerify(exactly = 0) { leagueRepo.saveRound(any()) }
        coVerify(exactly = 0) { clubRepo.findById(any()) }
        coVerify(exactly = 0) { clubRepo.save(any()) }
        coVerify(exactly = 0) { offerRepo.saveIfPending(any()) }
        coVerify(exactly = 0) { readinessRepo.reset(any()) }
    }

    @Test
    fun `stream comeca com KickOff e termina com RoundFinished`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        // Com dono: só jogo de técnico humano é transmitido lance a lance (#129).
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub.copy(ownerId = 9)
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events = service.stream(md(1)).toList()

        // Primeiro evento útil é o KickOff da única partida
        val firstUpdate = events.filterIsInstance<RoundEvent.MatchUpdate>().first()
        assertIs<MatchEvent.KickOff>(firstUpdate.event)
        assertEquals(1001L, firstUpdate.matchId)

        // Último evento é sempre RoundFinished
        assertIs<RoundEvent.RoundFinished>(events.last())
    }

    @Test
    fun `RoundFinished carrega standings recalculadas`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events = service.stream(md(1)).toList()
        val finished = events.last()

        assertIs<RoundEvent.RoundFinished>(finished)
        // Liga de divisão única → uma tabela só no evento (issue #47).
        val table = finished.standings.single()
        assertEquals(1, table.round)
        assertEquals(2026, table.season)
        // Soma de pontos da rodada = 3 (vencedor) ou 2 (empate)
        val total = table.rows.sumOf { it.points }
        assertTrue(total in 2..3, "Total de pontos numa rodada deve ser 2 ou 3, foi $total")
    }

    @Test
    fun `finishRound e saveStandings sao invocados`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        val savedStandings = slot<Standings>()
        val claimed = slot<Round>()
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(capture(claimed)) } returns true
        coEvery { leagueRepo.saveStandings(capture(savedStandings)) } just Runs

        service.stream(md(1)).toList()

        assertTrue(savedStandings.isCaptured)
        // A rodada encerra pelo claim `finishRound` (issue #46), não por um
        // `saveRound` solto — é ele que serializa as instâncias.
        val finished = claimed.captured
        assertEquals(RoundStatus.Finished, finished.status)
        assertNotNull(finished.matches.find { it.status == RoundStatus.Finished })
    }

    @Test
    fun `mesma rodada produz mesma sequencia (determinismo por matchId)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events1 = service.stream(md(1)).toList()
        val events2 = service.stream(md(1)).toList()

        // Mesmo matchId = mesma seed = mesmos eventos (exceto pelas
        // standings que poderiam diferir se mutássemos current — mas
        // mock retorna sempre o initial, então deve casar 100%).
        val updates1 = events1.filterIsInstance<RoundEvent.MatchUpdate>()
        val updates2 = events2.filterIsInstance<RoundEvent.MatchUpdate>()
        assertEquals(updates1, updates2)
    }

    @Test
    fun `apos a ultima rodada da temporada abre a temporada seguinte`() = runTest {
        // 2 clubes ⇒ turno único de 1 rodada ⇒ a rodada 1 é a última da temporada.
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        val savedRounds = mutableListOf<Round>()
        coEvery { leagueRepo.saveRound(capture(savedRounds)) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        service.stream(md(1)).toList()

        // A rodada 1/2026 encerra via `finishRound`; `saveRound` só grava a
        // rodada 1/2027 agendada (issue #46).
        assertEquals(1, savedRounds.size)
        val next = savedRounds.last()
        // Primeiro encaixe de 2027 (issue #125): domingo 03/01/2027 — que pela
        // semana ISO ainda é a W53 de 2026; a temporada é a do ano civil.
        assertEquals(2027, next.matchday.date.year)
        assertEquals(2027, next.season)
        assertEquals(RoundStatus.Scheduled, next.status)
        assertEquals(1, next.matches.size) // 2 clubes → 1 partida por rodada
    }

    @Test
    fun `emite SeasonFinished com o campeao ao fim da temporada`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        val savedStandings = mutableListOf<Standings>()
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(capture(savedStandings)) } just Runs

        val events = service.stream(md(1)).toList()

        val seasonFinished = events.filterIsInstance<RoundEvent.SeasonFinished>().single()
        assertEquals(2026, seasonFinished.season)
        // Campeão = líder da tabela final da elite (divisão 1).
        assertEquals(seasonFinished.standings.single().rows.first().clubId, seasonFinished.champion.clubId)
        // RoundFinished continua sendo o último evento do stream.
        assertIs<RoundEvent.RoundFinished>(events.last())
        // Tabela nova (2027) zerada também foi salva.
        val fresh = savedStandings.last()
        assertEquals(2027, fresh.season)
        assertEquals(0, fresh.round)
        assertTrue(fresh.rows.all { it.points == 0 })
    }

    @Test
    fun `virada de temporada aplica promocao e rebaixamento entre divisoes (issue 47)`() = runTest {
        // Série A e Série B de 6 clubes em turno único → 5 rodadas; a última
        // encerra. A rodada usa clubes fora das tabelas (ids 100/101) de
        // propósito: nenhum ponto muda e a ordem final é EXATAMENTE a das
        // tabelas abaixo, tornando a virada determinística e legível no teste.
        // Com 6 clubes, acesso e rebaixamento são de 2 (um terço da tabela).
        val div1Clubs = (1L..6L).map { makeClub(id = it, name = "D1-$it") }
        val div2Clubs = (7L..12L).map { makeClub(id = it, name = "D2-$it", division = Division(2)) }
        val allClubs = div1Clubs + div2Clubs

        fun tableOf(division: Int, ids: List<Long>, promotion: Int, relegation: Int) = testStandings(
            season = 2026,
            round = 2,
            division = Division(division),
            promotionSpots = promotion,
            relegationSpots = relegation,
            rows = ids.mapIndexed { i, id ->
                StandingRow(position = i + 1, clubId = ClubId(id), clubName = "C$id")
            },
        )

        // O último encaixe do calendário da temporada (issue #125): depois dele
        // não há jogo marcado e a temporada vira.
        val lastMatchday = worldPlan(brazilCatalog(), allClubs, mapOf(Countries.BRAZIL.code to 2026))
            .schedule.matchdays.last()
        val finalRound = Round(
            matchday = lastMatchday,
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(3101, ClubId(100), ClubId(101), "X", "Y", stage = RoundStage.League(3))),
        )
        coEvery { leagueRepo.findRound(lastMatchday) } returns finalRound
        coEvery { leagueRepo.currentStandings() } returns listOf(
            tableOf(1, listOf(1, 2, 3, 4, 5, 6), promotion = 0, relegation = 2),
            tableOf(2, listOf(7, 8, 9, 10, 11, 12), promotion = 2, relegation = 0),
        )
        coEvery { clubRepo.findById(any()) } returns null
        coEvery { clubRepo.findAll() } returns allClubs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }
        val savedRounds = mutableListOf<Round>()
        coEvery { leagueRepo.saveRound(capture(savedRounds)) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        val savedStandings = mutableListOf<Standings>()
        coEvery { leagueRepo.saveStandings(capture(savedStandings)) } just Runs

        val events = service.stream(lastMatchday).toList()

        // Campeão = líder da elite.
        val seasonFinished = events.filterIsInstance<RoundEvent.SeasonFinished>().single()
        assertEquals(ClubId(1), seasonFinished.champion.clubId)

        // 5 e 6 caem, 7 e 8 sobem; os demais ficam onde estavam. Todos os clubes
        // são regravados na virada — desde a issue #55 o elenco envelhece, então
        // não existe mais clube "sem mudança" no fim de temporada.
        val divisionByClub = savedClubs.associate { it.id.value to it.division.value }
        assertEquals(
            mapOf(
                1L to 1, 2L to 1, 3L to 1, 4L to 1, 5L to 2, 6L to 2,
                7L to 1, 8L to 1, 9L to 2, 10L to 2, 11L to 2, 12L to 2,
            ),
            divisionByClub,
        )

        // Rodada 1 da temporada nova respeita as divisões recompostas.
        val nextRound = savedRounds.last()
        assertEquals(2027, nextRound.season)
        val clubsByDivision = nextRound.matches.groupBy({ it.division.value }) {
            listOf(it.homeClubId.value, it.awayClubId.value)
        }.mapValues { (_, ids) -> ids.flatten().toSet() }
        assertEquals(setOf(1L, 2L, 3L, 4L, 7L, 8L), clubsByDivision[1])
        assertEquals(setOf(5L, 6L, 9L, 10L, 11L, 12L), clubsByDivision[2])

        // Tabelas zeradas da temporada nova: uma por divisão, com as vagas de zona.
        val fresh = savedStandings.filter { it.season == 2027 }
        assertEquals(listOf(1, 2), fresh.map { it.division.value })
        assertEquals(setOf(1L, 2L, 3L, 4L, 7L, 8L), fresh[0].rows.map { it.clubId.value }.toSet())
        assertEquals(2, fresh[0].relegationSpots)
        assertEquals(2, fresh[1].promotionSpots)
        assertEquals(0, fresh[0].promotionSpots)
        assertEquals(0, fresh[1].relegationSpots)
    }

    @Test
    fun `no meio da temporada gera a proxima rodada da mesma temporada`() = runTest {
        val clubs = (1L..4L).map { makeClub(id = it, name = "C$it", squadSize = 11, overall = 75) }
        val midRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(
                leagueMatch(1001, ClubId(1), ClubId(4), "C1", "C4"),
                leagueMatch(1002, ClubId(2), ClubId(3), "C2", "C3"),
            ),
        )
        val standings4 = testStandings(
            season = 2026,
            round = 0,
            rows = clubs.mapIndexed { i, c -> StandingRow(i + 1, c.id, c.name) },
        )
        coEvery { leagueRepo.findRound(md(1)) } returns midRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings4)
        clubs.forEach { c -> coEvery { clubRepo.findById(c.id) } returns c }
        coEvery { clubRepo.findAll() } returns clubs
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        val savedRounds = mutableListOf<Round>()
        coEvery { leagueRepo.saveRound(capture(savedRounds)) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events = service.stream(md(1)).toList()

        // 4 clubes ⇒ 3 rodadas/temporada; a rodada 1 não encerra a temporada.
        assertTrue(events.none { it is RoundEvent.SeasonFinished })
        val next = savedRounds.last()
        assertTrue(next.matchday > md(1), "o próximo encaixe vem depois do jogado")
        assertEquals(2, (next.matches.first().stage as RoundStage.League).matchday)
        assertEquals(2026, next.season)
        assertEquals(2, next.matches.size) // 4 clubes → 2 partidas
    }

    @Test
    fun `RoundFinished carrega financas e o caixa do mandante sobe com a bilheteria`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<com.carlesso.goalfather.domain.model.Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()
        val finished = events.last()
        assertIs<RoundEvent.RoundFinished>(finished)

        // Rodada 1 é ímpar → sem folha salarial; mandante (id 1) tem bilheteria > 0.
        val homeFinance = finished.finances.first { it.clubId == ClubId(1) }
        assertTrue(homeFinance.ticketRevenue > 0.cents, "Mandante deveria ter bilheteria")
        assertEquals(0.cents, homeFinance.salariesPaid, "Rodada ímpar não cobra salários")
        val awayFinance = finished.finances.first { it.clubId == ClubId(2) }
        assertEquals(0.cents, awayFinance.ticketRevenue, "Visitante não tem bilheteria")

        // O caixa do mandante salvo reflete o caixa inicial + bilheteria.
        // É a PRIMEIRA gravação do clube: esta liga de 2 clubes vira a temporada
        // já na rodada 1, e a virada regrava o elenco envelhecido (issue #55) a
        // partir de um `findAll` que, no mock, devolve sempre o clube original.
        // Em produção esse re-read traz o caixa já atualizado.
        val savedHome = savedClubs.first { it.id == ClubId(1) }
        assertEquals(homeClub.cash + homeFinance.ticketRevenue, savedHome.cash)
    }

    @Test
    fun `conflito ao gravar a rodada rele o clube e aplica a bilheteria como delta (issue 89)`() = runTest {
        // Cenário da issue: enquanto a rodada finaliza, o técnico amplia o
        // estádio (caixa − custo, capacidade + 1000) e comita primeiro. O save
        // da rodada perde o lock, relê o clube e credita a bilheteria SOBRE o
        // caixa já debitado — nenhuma das duas alterações some.
        val expanded = homeClub.copy(
            cash = homeClub.cash - 100_000_00.cents,
            stadiumCapacity = homeClub.stadiumCapacity + 1_000,
            version = homeClub.version + 1,
        )
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        // 1ª leitura: montagem das partidas; 2ª: a releitura após o conflito.
        coEvery { clubRepo.findById(ClubId(1)) } returnsMany listOf(homeClub, expanded)
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val attempts = mutableListOf<Club>()
        var pendingConflicts = 1
        coEvery { clubRepo.save(capture(attempts)) } answers {
            val club = firstArg<Club>()
            if (club.id == ClubId(1) && pendingConflicts-- > 0) ClubSaveResult.Conflict(club.id)
            else ClubSaveResult.Saved(club)
        }

        val finished = service.stream(md(1)).toList().last()
        assertIs<RoundEvent.RoundFinished>(finished)
        val revenue = finished.finances.first { it.clubId == ClubId(1) }.ticketRevenue

        // [0] = tentativa sobre o clube lido (perdeu); [1] = reaplicada sobre o
        // relido. (Gravações seguintes são da virada de temporada desta liga
        // de 2 clubes, a partir do `findAll` mockado.)
        val homeWrites = attempts.filter { it.id == ClubId(1) }
        assertEquals(homeClub.cash + revenue, homeWrites[0].cash)
        assertEquals(expanded.cash + revenue, homeWrites[1].cash, "bilheteria entra sobre o caixa relido")
        assertEquals(expanded.stadiumCapacity, homeWrites[1].stadiumCapacity, "a ampliação não é desfeita")
        assertEquals(expanded.version, homeWrites[1].version, "regrava a partir da versão relida")
    }

    @Test
    fun `conflito persistente na gravacao da rodada e excepcional e nao some em silencio (issue 89)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Conflict(firstArg<Club>().id) }

        val failure = runCatching { service.stream(md(1)).toList() }.exceptionOrNull()

        assertIs<IllegalStateException>(failure)
    }

    @Test
    fun `bilheteria da rodada usa o preco configurado pelo tecnico (issue 59)`() = runTest {
        suspend fun financesAt(priceCents: Long): List<RoundFinance> {
            val home = homeClub.copy(ticketPriceCents = priceCents.cents)
            coEvery { leagueRepo.findRound(md(1)) } returns round
            coEvery { leagueRepo.currentStandings() } returns listOf(standings)
            coEvery { clubRepo.findById(ClubId(1)) } returns home
            coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
            coEvery { clubRepo.findAll() } returns listOf(home, awayClub)
            coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
            coEvery { leagueRepo.saveRound(any()) } just Runs
            coEvery { leagueRepo.finishRound(any()) } returns true
            coEvery { leagueRepo.saveStandings(any()) } just Runs

            val finished = service.stream(md(1)).toList().last()
            assertIs<RoundEvent.RoundFinished>(finished)
            return finished.finances
        }

        val barato = financesAt(20_00).first { it.clubId == ClubId(1) }
        val caro = financesAt(150_00)

        // O extrato reporta a conta inteira, não só o total (issue #59).
        val caroHome = caro.first { it.clubId == ClubId(1) }
        assertEquals(20_00.cents, barato.ticketPrice)
        assertEquals(150_00.cents, caroHome.ticketPrice)
        assertEquals(20_00.cents * barato.attendance, barato.ticketRevenue)
        assertEquals(150_00.cents * caroHome.attendance, caroHome.ticketRevenue)

        // Ingresso caro esvazia o estádio — é o trade-off da curva de demanda.
        assertTrue(
            caroHome.attendance < barato.attendance,
            "Ingresso caro deveria esvaziar (${caroHome.attendance} vs ${barato.attendance})",
        )

        // Visitante não tem bilheteria nesta rodada, mas o preço que ele cobra
        // em casa continua reportado.
        val visitante = caro.first { it.clubId == ClubId(2) }
        assertEquals(0, visitante.attendance)
        assertEquals(0.cents, visitante.ticketRevenue)
        assertEquals(awayClub.ticketPriceCents, visitante.ticketPrice)
    }

    @Test
    fun `rodada desgasta os titulares e recupera os reservas (issue 54)`() = runTest {
        // Elenco de 14: os 11 primeiros entram em campo (fallback de
        // startingLineup), os 3 últimos ficam no banco e recuperam.
        val deepHome = makeClub(id = 1, name = "Home FC", squadSize = 14, overall = 80, stamina = 80)
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns deepHome
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        // 4 clubes → temporada de 3 rodadas: a rodada 1 NÃO vira temporada, senão
        // a pré-temporada zeraria a fadiga e mascararia o que este teste mede.
        coEvery { clubRepo.findAll() } returns listOf(
            deepHome,
            awayClub,
            makeClub(id = 3, name = "C3"),
            makeClub(id = 4, name = "C4"),
        )
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        service.stream(md(1)).toList()

        val savedHome = savedClubs.last { it.id == ClubId(1) }
        val byId = savedHome.squad.associateBy { it.id.value }
        for (id in 1L..11L) {
            assertTrue(
                byId.getValue(id).stamina < 80,
                "titular $id deveria ter cansado, ficou com ${byId.getValue(id).stamina}",
            )
        }
        for (id in 12L..14L) {
            assertTrue(
                byId.getValue(id).stamina > 80,
                "reserva $id deveria ter recuperado, ficou com ${byId.getValue(id).stamina}",
            )
        }
    }

    @Test
    fun `clube que folga na rodada recupera stamina (issue 54)`() = runTest {
        // Regressão: a fadiga só alcançava os clubes ENVOLVIDOS na rodada, então
        // quem folgasse nunca recuperaria. Hoje toda divisão tem nº par de clubes
        // e ninguém folga, mas a regra não pode depender disso.
        val resting = makeClub(id = 3, name = "Folga FC", squadSize = 11, stamina = 60)
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        // O clube 3 existe na liga mas NÃO tem partida nesta rodada.
        coEvery { clubRepo.findAll() } returns listOf(
            homeClub,
            awayClub,
            resting,
            makeClub(id = 4, name = "C4"),
        )
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        service.stream(md(1)).toList()

        val savedResting = savedClubs.last { it.id == ClubId(3) }
        // Recuperação de banco + a do treino da semana (issue #58): quem não
        // escolhe foco — e todo clube da IA — treina no default `DESCANSO`.
        val expected = 60 + BENCH_STAMINA_RECOVERY + TrainingFocus.DESCANSO.staminaRecovery
        assertTrue(
            savedResting.squad.all { it.stamina == expected },
            "elenco inteiro do clube que folgou deveria recuperar",
        )
    }

    @Test
    fun `lesionado nao entra em campo na rodada seguinte (issue 54)`() = runTest {
        // Regressão do achado da review do PR #69: o guard de lesão vivia só no
        // SaveLineupService, então quem se machucava DEPOIS de escalar seguia
        // titular. Aqui o clube entra na rodada já com um titular lesionado.
        val base = makeClub(id = 1, name = "Home FC", squadSize = 14, overall = 80)
        val injuredHome = base.copy(
            lineup = Lineup(players = base.squad.take(11), formation = Formation.F_4_4_2),
            squad = base.squad.mapIndexed { i, p ->
                if (i == 0) p.copy(availability = Availability.Injured(2)) else p
            },
        )
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns injuredHome
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(
            injuredHome,
            awayClub,
            makeClub(id = 3, name = "C3"),
            makeClub(id = 4, name = "C4"),
        )
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()

        // O lesionado não pode aparecer como autor de nada na partida.
        val actors = events.filterIsInstance<RoundEvent.MatchUpdate>().mapNotNull {
            when (val e = it.event) {
                is MatchEvent.Goal -> e.scorerId
                is MatchEvent.Card -> e.playerId
                is MatchEvent.Injury -> e.playerId
                else -> null
            }
        }.toSet()
        assertTrue(PlayerId(1) !in actors, "lesionado não deveria participar da partida")

        // E, por não ter entrado em campo, descansa em vez de cansar.
        val savedHome = savedClubs.last { it.id == ClubId(1) }
        val injuredPlayer = savedHome.squad.first { it.id == PlayerId(1) }
        assertTrue(injuredPlayer.stamina >= 100, "lesionado no banco deveria recuperar, não cansar")
        assertEquals(Availability.Injured(1), injuredPlayer.availability, "lesão anda uma rodada")
    }

    @Test
    fun `suspenso na liga fica fora do jogo de liga, cumpre o gancho e cartoes contam so na liga (issue 130)`() = runTest {
        val league = SERIE_A
        val base = makeClub(id = 1, name = "Home FC", squadSize = 14, overall = 80)
        val suspendedHome = base.copy(
            // Com dono → engine completa (issue #129): o stream traz os cartões
            // do jogo, que o laço do fim do teste confere um a um.
            ownerId = 9,
            lineup = Lineup(players = base.squad.take(11), formation = Formation.F_4_4_2),
            squad = base.squad.mapIndexed { i, p ->
                when (i) {
                    0 -> p.copy(suspensions = listOf(Suspension(league, 1)))
                    // Gancho na COPA: não pode andar num jogo de liga.
                    1 -> p.copy(suspensions = listOf(Suspension(COPA_DO_BRASIL, 1)))
                    else -> p
                }
            },
        )
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns suspendedHome
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(
            suspendedHome,
            awayClub,
            makeClub(id = 3, name = "C3"),
            makeClub(id = 4, name = "C4"),
        )
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()

        val updates = events.filterIsInstance<RoundEvent.MatchUpdate>().map { it.event }
        val actors = updates.mapNotNull {
            when (it) {
                is MatchEvent.Goal -> it.scorerId
                is MatchEvent.Card -> it.playerId
                is MatchEvent.Injury -> it.playerId
                else -> null
            }
        }.toSet()
        assertTrue(PlayerId(1) !in actors, "suspenso não deveria participar da partida")

        // Só o clube 1: `makeClub` repete os ids 1..N em todos os clubes.
        val persisted = savedClubs.last { it.id == ClubId(1) }.squad.associateBy { it.id }
        assertEquals(emptyList(), persisted.getValue(PlayerId(1)).suspensions, "gancho da liga cumprido")
        // Filtra pela copa: se o jogador 2 for expulso NESTE jogo, ganha um
        // gancho de liga a mais — o que importa é o da copa ficar intacto.
        assertEquals(
            listOf(Suspension(COPA_DO_BRASIL, 1)),
            persisted.getValue(PlayerId(2)).suspensions.filter { it.competitionId == COPA_DO_BRASIL },
            "gancho da copa não anda em jogo de liga",
        )
        // Todo cartão do jogo vira acumulado ou gancho NA LIGA, nunca na copa.
        for (card in updates.filterIsInstance<MatchEvent.Card>()) {
            val player = persisted[card.playerId] ?: continue
            assertTrue(
                player.pendingYellows.containsKey(league) || player.isSuspendedIn(league),
                "cartão de ${card.playerId} deveria contar na liga: $player",
            )
            assertTrue(COPA_DO_BRASIL !in player.pendingYellows)
        }
    }

    @Test
    fun `lesao da rodada afasta o jogador pelas rodadas do evento (issue 54)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        // 4 clubes → a rodada 1 não encerra a temporada (a pré-temporada curaria
        // as lesões antes de podermos observá-las).
        coEvery { clubRepo.findAll() } returns listOf(
            homeClub,
            awayClub,
            makeClub(id = 3, name = "C3"),
            makeClub(id = 4, name = "C4"),
        )
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()

        // O afastamento persistido tem que bater com o que o evento anunciou —
        // é o que garante que a UI e o banco contam a mesma história.
        val injuries = events.filterIsInstance<RoundEvent.MatchUpdate>()
            .map { it.event }
            .filterIsInstance<MatchEvent.Injury>()
            .associate { it.playerId.value to it.roundsOut }

        val persisted = savedClubs.flatMap { it.squad }.associateBy { it.id.value }
        for ((playerId, roundsOut) in injuries) {
            val player = persisted[playerId] ?: continue
            assertEquals(
                Availability.Injured(roundsOut),
                player.availability,
                "jogador $playerId deveria ficar $roundsOut rodada(s) fora",
            )
        }
    }

    @Test
    fun `virada de temporada devolve o elenco inteiro e descansado (issue 54)`() = runTest {
        // Elenco chega machucado e exausto ao fim da temporada.
        val wornOut = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80, stamina = 45)
            .let { c -> c.copy(squad = c.squad.map { it.copy(availability = Availability.Injured(3)) }) }
        val lastRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(1001, ClubId(1), ClubId(2), "Home FC", "Away FC")),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns lastRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns wornOut
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        // 2 clubes → temporada de 1 rodada: a rodada 1 já é a última.
        coEvery { clubRepo.findAll() } returns listOf(wornOut, awayClub)
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()
        assertTrue(events.any { it is RoundEvent.SeasonFinished }, "temporada deveria encerrar")

        val preSeason = savedClubs.last { it.id == ClubId(1) }
        assertTrue(
            preSeason.squad.all { it.stamina == 100 && it.availability == Availability.Available },
            "pré-temporada deveria zerar fadiga e lesões",
        )
    }

    @Test
    fun `virada de temporada envelhece o elenco e aposenta o veterano (issue 55)`() = runTest {
        // Elenco padrão (25 anos) + um veterano em fim de linha: 38 anos,
        // overall baixo e salário de veterano — o caso de aposentadoria da issue.
        val veteran = makePlayer(99, overall = 55, age = 38, salary = 30_000_00)
        val base = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80)
        val aging = base.copy(squad = base.squad + veteran)
        val lastRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(1001, ClubId(1), ClubId(2), "Home FC", "Away FC")),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns lastRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns aging
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        // 2 clubes → temporada de 1 rodada: a rodada 1 já é a última.
        coEvery { clubRepo.findAll() } returns listOf(aging, awayClub)
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        service.stream(md(1)).toList()

        val preSeason = savedClubs.last { it.id == ClubId(1) }
        assertTrue(
            preSeason.squad.none { it.id == PlayerId(99) },
            "veterano de 38 anos e overall baixo deveria se aposentar",
        )
        // A base (issue #139) sobe de 2 a 4 garotos, sem par com o aposentado:
        // o elenco não encolhe. Ninguém vence contrato (os de teste vão até
        // 2099), então a IA não tem excedente a liberar.
        val youths = preSeason.squad.size - base.squad.size
        assertTrue(youths in 2..4, "a base deveria subir de 2 a 4 garotos: $youths")
        assertTrue(
            preSeason.squad.all { it.age == 26 || it.age in 16..18 },
            "todo mundo ganha um ano na virada; quem entrou vem da base",
        )

        // O elenco muda de nível: o envelhecimento não é decorativo.
        assertTrue(
            preSeason.squad.map { it.overall } != base.squad.map { it.overall },
            "algum atributo deveria ter variado na virada",
        )

        // Determinismo (critério de aceite): reprocessar a MESMA virada com o
        // mesmo elenco dá exatamente a mesma evolução — a seed vem de
        // temporada+clube, não de um `Random()` solto.
        savedClubs.clear()
        service.stream(md(1)).toList()
        assertEquals(preSeason.squad, savedClubs.last { it.id == ClubId(1) }.squad)
    }

    @Test
    fun `contrato vencido vira livre na virada da liga do clube e nao na de outra (issue 136)`() = runTest {
        // Virada do BRASIL (temporada 2026, termina em 31/12/2026).
        fun contract(club: Long, end: LocalDate) = Employment.UnderContract(
            clubId = ClubId(club),
            salary = 10_000_00.cents,
            start = LocalDate.of(2024, 1, 1),
            end = end,
        )
        val endOfSeason = LocalDate.of(2026, 12, 31)
        // Técnico humano: quem vence sai livre; quem tem mais um ano fica.
        val human = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80, ownerId = 7).let { c ->
            c.copy(
                squad = c.squad +
                    makePlayer(50, overall = 70).copy(employment = contract(1, endOfSeason)) +
                    makePlayer(51, overall = 70).copy(employment = contract(1, endOfSeason.plusYears(1))),
            )
        }
        // IA: renova só até o tamanho de antes da virada (issue #139).
        val ai = awayClub.copy(squad = awayClub.squad + makePlayer(60, overall = 70).copy(employment = contract(2, endOfSeason)))
        // Clube inglês, fora da liga que virou: um contrato que terminaria "antes"
        // da data da virada brasileira continua intocado — a Europa vira em maio.
        val english = makeClub(id = 3, name = "London FC", squadSize = 11).let { c ->
            c.copy(
                country = Countries.ENGLAND,
                squad = c.squad + makePlayer(70, overall = 70).copy(employment = contract(3, LocalDate.of(2026, 5, 31))),
            )
        }
        val lastRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(1001, ClubId(1), ClubId(2), "Home FC", "Away FC")),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns lastRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns human
        coEvery { clubRepo.findById(ClubId(2)) } returns ai
        coEvery { clubRepo.findAll() } returns listOf(human, ai, english)
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }

        val events = service.stream(md(1)).toList()
        assertTrue(events.any { it is RoundEvent.SeasonFinished }, "temporada deveria encerrar")

        val humanAfter = savedClubs.last { it.id == ClubId(1) }
        assertTrue(humanAfter.squad.none { it.id == PlayerId(50) }, "contrato vencido sai do elenco")
        assertEquals(endOfSeason.plusYears(1), humanAfter.squad.single { it.id == PlayerId(51) }.contract?.end)
        // Livre e sem taxa: vai ao mercado por zero, sem contrato.
        coVerify {
            marketRepo.add(match { it.player.id == PlayerId(50) && it.player.isFreeAgent && it.price == Money.ZERO })
        }

        // A IA (issue #139): a base subiu garotos, e o elenco tenta voltar ao
        // tamanho de antes da virada liberando quem vence — só o 60 vence.
        val aiAfter = savedClubs.last { it.id == ClubId(2) }
        val aiYouths = aiAfter.squad.count { it.age in 16..18 }
        assertTrue(aiYouths in 2..4, "garotos da base na IA: $aiYouths")
        assertEquals(ai.squad.size + aiYouths - 1, aiAfter.squad.size, "a IA libera o excedente que vence")
        assertTrue(aiAfter.squad.none { it.id == PlayerId(60) }, "o excedente que vence sai livre")
        coVerify { marketRepo.add(match { it.player.id == PlayerId(60) && it.price == Money.ZERO }) }

        // A virada do Brasil não toca o clube inglês: o contrato segue lá.
        val englishAfter = savedClubs.lastOrNull { it.id == ClubId(3) } ?: english
        assertEquals(LocalDate.of(2026, 5, 31), englishAfter.squad.single { it.id == PlayerId(70) }.contract?.end)
        coVerify(exactly = 0) { marketRepo.add(match { it.player.id == PlayerId(70) }) }
    }

    @Test
    fun `SeasonFinished conta quem se aposentou e quem subiu da base (issues 55 e 139)`() = runTest {
        val veteran = makePlayer(99, overall = 55, age = 38)
        val base = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80)
        val aging = base.copy(squad = base.squad + veteran)
        val lastRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(1001, ClubId(1), ClubId(2), "Home FC", "Away FC")),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns lastRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns aging
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(aging, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events = service.stream(md(1)).toList()

        val seasonFinished = events.filterIsInstance<RoundEvent.SeasonFinished>().single()
        val retirement = seasonFinished.retirements.single { it.retired.id == PlayerId(99) }
        assertEquals(ClubId(1), retirement.clubId)
        assertEquals(39, retirement.retired.age, "o extrato mostra a idade com que ele parou")
        // A base (issue #139): de 2 a 4 garotos de 16 a 18 anos, do país do clube.
        val youths = seasonFinished.youthPromotions.filter { it.clubId == ClubId(1) }.map { it.player }
        assertTrue(youths.size in 2..4, "garotos da base: ${youths.size}")
        assertTrue(youths.all { it.age in 16..18 && it.nationality == aging.country }, "garotos: $youths")

        // A linha do aposentado sai do banco — deixá-la com `club_id = null` a
        // tornaria indistinguível de um agente livre.
        coVerify { playerRepo.deleteAll(match { PlayerId(99) in it }) }
    }

    @Test
    fun `virada de temporada aposenta quem passou uma virada inteira no pool (issues 55 e 139)`() = runTest {
        // Os dois estavam no mercado desde antes desta virada: o jovem sai por
        // ficar sem clube; o veterano, pela idade.
        val prospect = MarketEntry(makePlayer(201, overall = 70, age = 22), price = Money.ZERO)
        val fading = MarketEntry(makePlayer(202, overall = 55, age = 39), price = 50_000_00.cents)
        val lastRound = Round(
            matchday = md(1),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(leagueMatch(1001, ClubId(1), ClubId(2), "Home FC", "Away FC")),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns lastRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        coEvery { marketRepo.findAll() } returns listOf(prospect, fading)
        coEvery { marketRepo.claim(any()) } returns true

        service.stream(md(1)).toList()

        // Os dois saem do mercado (claim atômico, issue #21) e do banco.
        coVerify { marketRepo.claim(PlayerId(201)) }
        coVerify { marketRepo.claim(PlayerId(202)) }
        coVerify { playerRepo.deleteAll(match { it.containsAll(listOf(PlayerId(201), PlayerId(202))) }) }
        // Ninguém sobrou para regravar: a regra do contador (StillListed) é
        // coberta com outros limites em `MarketPoolRulesTest`.
        coVerify { marketRepo.updateAll(emptyList()) }
    }

    @Test
    fun `folha sem cobertura registra deficit em RoundFinance (issue 23)`() = runTest {
        // Rodada 2 (par) cobra salários. O visitante (sem bilheteria) com caixa
        // zerado não cobre a folha → deficit > 0, sinalizando "no vermelho".
        // Antes esse rombo era truncado em zero e perdido silenciosamente.
        val poorAway = makeClub(id = 2, name = "Away FC", squadSize = 11, overall = 70, cash = 0)
        val salaryRound = Round(
            matchday = md(2),
            season = 2026,
            status = RoundStatus.InProgress,
            matches = listOf(
                leagueMatch(2001, ClubId(1), ClubId(2), "Home FC", "Away FC", stage = RoundStage.League(2)),
            ),
        )
        coEvery { leagueRepo.findRound(md(2)) } returns salaryRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns poorAway
        coEvery { clubRepo.findAll() } returns listOf(homeClub, poorAway)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val finished = service.stream(md(2)).toList().last()
        assertIs<RoundEvent.RoundFinished>(finished)

        val awayFinance = finished.finances.first { it.clubId == ClubId(2) }
        assertTrue(awayFinance.salariesPaid > 0.cents, "Rodada par deve cobrar salários")
        assertEquals(
            awayFinance.salariesPaid,
            awayFinance.deficit,
            "Caixa zero e sem bilheteria → folha inteira vira rombo",
        )

        // O mandante cobre a folha com caixa+bilheteria → sem deficit.
        val homeFinance = finished.finances.first { it.clubId == ClubId(1) }
        assertEquals(0.cents, homeFinance.deficit, "Mandante com caixa folgado não fica no vermelho")
    }

    @Test
    fun `rodada ja finalizada faz replay sem re-aplicar efeitos (idempotencia)`() = runTest {
        val finishedRound = round.copy(status = RoundStatus.Finished)
        coEvery { leagueRepo.findRound(md(1)) } returns finishedRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub

        val events = service.stream(md(1)).toList()

        // Ainda re-emite os eventos (replay para visualização) e termina com RoundFinished.
        assertTrue(events.any { it is RoundEvent.MatchUpdate })
        assertIs<RoundEvent.RoundFinished>(events.last())

        // Nenhum efeito colateral: nem sequer tenta reivindicar o encerramento.
        coVerify(exactly = 0) { leagueRepo.finishRound(any()) }
        coVerify(exactly = 0) { leagueRepo.saveRound(any()) }
        coVerify(exactly = 0) { leagueRepo.saveStandings(any()) }
        coVerify(exactly = 0) { clubRepo.save(any()) }
        coVerify(exactly = 0) { clubRepo.findAll() }
        // Replay não pode zerar a prontidão — a rodada já foi consumida (issue #20).
        coVerify(exactly = 0) { readinessRepo.reset(any()) }
    }

    @Test
    fun `ao finalizar a rodada a prontidao e resetada para a proxima (issue 20)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        service.stream(md(1)).toList()

        // Prontidão da rodada 1 é zerada exatamente uma vez.
        coVerify(exactly = 1) { readinessRepo.reset(md(1)) }
    }

    @Test
    fun `cada rodada encerrada anda o prazo das propostas pendentes (issue 63)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val offer = TransferOffer(
            id = OfferId(1),
            buyerClubId = ClubId(1),
            buyerClubName = "Home FC",
            sellerClubId = ClubId(2),
            sellerClubName = "Away FC",
            playerId = PlayerId(5),
            playerName = "Alvo",
            amount = 100_000_00.cents,
            slotsLeft = 2,
        )
        val lastRound = offer.copy(id = OfferId(2), slotsLeft = 1)
        // Jogador que já não está no elenco do vendedor (revisão do PR #94).
        val orphan = offer.copy(id = OfferId(3), playerId = PlayerId(999))
        coEvery { offerRepo.findPending() } returns listOf(offer, lastRound, orphan)
        val saved = mutableListOf<TransferOffer>()
        coEvery { offerRepo.saveIfPending(capture(saved)) } returns true

        service.stream(md(1)).toList()

        // Uma rodada a menos; quem estava na última expira por prazo; a do
        // jogador que saiu do vendedor expira na hora.
        assertEquals(listOf(1, 0), saved.take(2).map { it.slotsLeft })
        assertEquals(OfferStatus.Pending, saved[0].status)
        assertEquals(OfferStatus.Expired(ExpiryReason.DEADLINE), saved[1].status)
        assertEquals(OfferStatus.Expired(ExpiryReason.PLAYER_TRANSFERRED), saved[2].status)
        // Depois do agendamento da próxima rodada (revisão do PR #94): uma falha
        // aqui não pode deixar a rodada encerrada sem sucessora.
        coVerifyOrder {
            leagueRepo.saveRound(any())
            offerRepo.findPending()
        }
    }

    @Test
    fun `janela do comprador fechada na virada expira as pendentes por WINDOW_CLOSED (issue 137)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val offer = TransferOffer(
            id = OfferId(1),
            buyerClubId = ClubId(1),
            buyerClubName = "Home FC",
            sellerClubId = ClubId(2),
            sellerClubName = "Away FC",
            playerId = PlayerId(5),
            playerName = "Alvo",
            amount = 100_000_00.cents,
            slotsLeft = 3,
        )
        coEvery { offerRepo.findPending() } returns listOf(offer)
        val saved = mutableListOf<TransferOffer>()
        coEvery { offerRepo.saveIfPending(capture(saved)) } returns true
        // Janela do Brasil já fechada na data do relógio (o encaixe seguinte).
        val window = TransferWindow(homeClub.country, LocalDate.of(2026, 1, 5), LocalDate.of(2026, 3, 3))
        val guard = TransferWindowGuard(
            object : TransferWindowRepository {
                override suspend fun findAll() = listOf(window)
            },
            PlayerRegistrationRepository.NONE,
        ) { LocalDate.of(2026, 3, 4) }
        val withWindows = PlayRoundService(
            clubRepo, leagueRepo, readinessRepo, marketRepo, playerRepo, historyRepo, cupRepo, claimRepo, offerRepo,
            InMemoryCatalogRepository(),
            transferWindows = guard,
        )

        withWindows.stream(md(1)).toList()

        // O prazo andou (1ª gravação) e a janela fechada a expirou (2ª).
        assertEquals(OfferStatus.Expired(ExpiryReason.WINDOW_CLOSED), saved.last().status)
    }

    @Test
    fun `a virada do encaixe pede ao clube da IA que responda as propostas (issue 140)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val decided = mutableListOf<Matchday>()
        val moved = mutableListOf<LocalDate>()
        val withAi = PlayRoundService(
            clubRepo, leagueRepo, readinessRepo, marketRepo, playerRepo, historyRepo, cupRepo, claimRepo, offerRepo,
            InMemoryCatalogRepository(),
            aiSellers = AiSellerDesk { decided += it },
            preContracts = PreContractClock { moved += it },
        )

        withAi.stream(md(1)).toList()
        // Replay do encaixe já encerrado: a IA não decide de novo.
        coEvery { leagueRepo.findRound(md(1)) } returns round.copy(status = RoundStatus.Finished)
        withAi.stream(md(1)).toList()

        assertEquals(listOf(md(1)), decided)
        // O pré-contrato anda com a data em que o jogo ENTRA (issue #141), também uma vez.
        assertTrue(moved.single() > md(1).date)
    }

    @Test
    fun `replay da rodada nao anda o prazo das propostas (issue 63)`() = runTest {
        coEvery { leagueRepo.findRound(md(1)) } returns round.copy(status = RoundStatus.Finished)
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub

        service.stream(md(1)).toList()

        coVerify(exactly = 0) { offerRepo.findPending() }
        coVerify(exactly = 0) { offerRepo.saveIfPending(any()) }
    }

    @Test
    fun `dois streams concorrentes da mesma rodada aplicam os efeitos uma unica vez (issue 20)`() = runTest {
        // Dois clientes abrem o WS da mesma rodada ao mesmo tempo — no mesmo
        // processo OU em instâncias diferentes (issue #46). O mock reproduz o
        // compare-and-set que o `@Version` garante no banco: só o primeiro a ver
        // a rodada não-finalizada sai de `finishRound` com `true`.
        var current = round
        val claims = AtomicInteger()
        coEvery { leagueRepo.findRound(md(1)) } answers { current }
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } answers {
            if (current.status == RoundStatus.Finished) return@answers false
            current = firstArg()
            claims.incrementAndGet()
            true
        }
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val a = async { service.stream(md(1)).toList() }
        val b = async { service.stream(md(1)).toList() }
        awaitAll(a, b)

        // Apesar dos dois streams, a rodada é encerrada e a prontidão é zerada
        // UMA vez só — o perdedor da corrida faz apenas replay. (Não asserimos
        // sobre saveStandings: esta liga de 2 clubes vira a temporada na rodada 1,
        // o que grava a tabela 2× num único encerramento — fora do escopo.)
        assertEquals(1, claims.get())
        coVerify(exactly = 1) { readinessRepo.reset(md(1)) }
    }

    @Test
    fun `perdedor da corrida entre instancias nao aplica efeito nenhum (issue 46)`() = runTest {
        // Cenário multi-instância: o nó B simula, mas ao tentar reivindicar o
        // encerramento descobre que o nó A já commitou (`@Version` no banco →
        // OptimisticLockException → `false`). B não pode gravar NADA: caixa,
        // estatísticas, tabela e próxima rodada já foram aplicados por A.
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns homeClub
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { leagueRepo.finishRound(any()) } returns false

        val events = service.stream(md(1)).toList()

        // O stream do perdedor ainda entrega a partida e o RoundFinished — do
        // ponto de vista do cliente, nada muda.
        assertTrue(events.any { it is RoundEvent.MatchUpdate })
        assertIs<RoundEvent.RoundFinished>(events.last())

        coVerify(exactly = 0) { clubRepo.save(any()) }
        coVerify(exactly = 0) { leagueRepo.saveStandings(any()) }
        coVerify(exactly = 0) { leagueRepo.saveRound(any()) }
        coVerify(exactly = 0) { readinessRepo.reset(any()) }
        coVerify(exactly = 0) { clubRepo.findAll() }
    }

    @Test
    fun `rodada inexistente lanca IllegalArgumentException`() = runTest {
        coEvery { leagueRepo.findRound(md(50)) } returns null

        assertThrows<IllegalArgumentException> {
            service.stream(md(50)).toList()
        }
    }

    @Test
    fun `virada de temporada grava a historia antes de zerar as estatisticas (issue 60)`() = runTest {
        // Artilheiro plantado no elenco: é ele que só sobrevive no snapshot se
        // o record for montado ANTES do reset de `goals`.
        val base = makeClub(id = 1, name = "Home FC", squadSize = 11, overall = 80)
        val withScorer = base.copy(
            squad = base.squad.dropLast(1) + base.squad.last().copy(goals = 14),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(ClubId(1)) } returns withScorer
        coEvery { clubRepo.findById(ClubId(2)) } returns awayClub
        coEvery { clubRepo.findAll() } returns listOf(withScorer, awayClub)
        val savedClubs = mutableListOf<Club>()
        coEvery { clubRepo.save(capture(savedClubs)) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs
        val record = slot<SeasonRecord>()
        coEvery { historyRepo.append(capture(record)) } returns true

        val events = service.stream(md(1)).toList()

        val snapshot = record.captured
        assertEquals(2026, snapshot.season)
        // Campeão e classificação final batem com o evento emitido.
        val seasonFinished = events.filterIsInstance<RoundEvent.SeasonFinished>().single()
        assertEquals(seasonFinished.champion.clubId, snapshot.champion.row.clubId)
        assertEquals(
            standings.rows.map { it.clubId }.toSet(),
            snapshot.finalStandings.map { it.row.clubId }.toSet(),
        )
        // O artilheiro sobreviveu ao reset — a ordem do snapshot é a regra.
        assertEquals(14, assertNotNull(snapshot.topScorer).goals)

        // ...e o reset de fato aconteceu: quem foi salvo na virada está zerado.
        val preSeason = savedClubs.last { it.id == ClubId(1) }
        assertTrue(
            preSeason.squad.all { it.goals == 0 },
            "as estatísticas devem ser zeradas DEPOIS do snapshot",
        )
    }

    @Test
    fun `rodada no meio da temporada nao grava historia (issue 60)`() = runTest {
        // 4 clubes ⇒ turno de 3 rodadas: a rodada 1 não encerra nada.
        val clubs = (1L..4L).map { makeClub(id = it, name = "C$it") }
        coEvery { leagueRepo.findRound(md(1)) } returns round
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns clubs
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        service.stream(md(1)).toList()

        coVerify(exactly = 0) { historyRepo.append(any()) }
    }

    @Test
    fun `eventos com mesmo minuto preservam ordem de emissao (estabilidade)`() = runTest {
        // Duas partidas → eventos intercalados. Sort estável garante
        // que para um mesmo minuto, a ordem seja determinística.
        val twoMatchRound = round.copy(
            matches = round.matches + leagueMatch(
                matchId = 1002,
                homeClubId = ClubId(2),
                awayClubId = ClubId(1),
                homeClubName = "Away FC",
                awayClubName = "Home FC",
            ),
        )
        coEvery { leagueRepo.findRound(md(1)) } returns twoMatchRound
        coEvery { leagueRepo.currentStandings() } returns listOf(standings)
        coEvery { clubRepo.findById(any()) } returns homeClub
        coEvery { clubRepo.findAll() } returns listOf(homeClub, awayClub)
        coEvery { clubRepo.save(any()) } answers { ClubSaveResult.Saved(firstArg()) }
        coEvery { leagueRepo.saveRound(any()) } just Runs
        coEvery { leagueRepo.finishRound(any()) } returns true
        coEvery { leagueRepo.saveStandings(any()) } just Runs

        val events = service.stream(md(1)).toList()
        val updates = events.filterIsInstance<RoundEvent.MatchUpdate>()

        // Verifica que minutos são monotonicamente não-decrescentes
        for (i in 1 until updates.size) {
            assertTrue(
                updates[i].event.minute >= updates[i - 1].event.minute,
                "Minuto retrocedeu: ${updates[i - 1].event.minute} -> ${updates[i].event.minute}",
            )
        }
    }
}
