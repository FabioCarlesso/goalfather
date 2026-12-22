package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.Position
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.model.world.LeagueStrength
import com.carlesso.goalfather.test.makeClub
import com.carlesso.goalfather.test.makePlayer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** O clube da IA como vendedor (issue #140) — regras puras, sem Spring. */
class AiSellerRulesTest {

    /**
     * Elenco 4-4-2 completo com overall 80, mais dois atacantes reservas: o 78
     * (id 13) e o 70 (id 12), o alvo padrão. O alvo fica fora dos 11 e tem 3
     * colegas de posição, então nenhum ajuste se aplica a ele: pede o valor.
     */
    private fun aiSeller(cash: Long = 1_000_000_00, star: Boolean = false): Club {
        val starters = listOf(Position.GK) + List(4) { Position.CB } + List(4) { Position.MF } + List(2) { Position.FW }
        val squad = starters.mapIndexed { i, pos ->
            makePlayer(i + 1L, position = pos, overall = if (star && i == 9) 85 else 80, clubId = 2)
        } + makePlayer(12, position = Position.FW, overall = 70, clubId = 2) +
            makePlayer(13, position = Position.FW, overall = 78, clubId = 2)
        return makeClub(id = 2, cash = cash, squadSize = 0, ownerId = null).copy(squad = squad)
    }

    private val value = 100_000_00.cents
    private fun Club.player(id: Long): Player = squad.first { it.id == PlayerId(id) }
    private val reserve get() = aiSeller().player(12)

    private fun decide(amount: Money, seller: Club = aiSeller(), player: Player = reserve, clause: Money? = null, seed: Int = 1) =
        aiSellerDecision(seller, player, amount, value, clause, Random(seed))

    // ─── Preço pedido ───────────────────────────────────────────────────

    @Test
    fun `reserva com reposicao pede o proprio valor`() {
        assertEquals(value, aiAskingPrice(aiSeller(), reserve, value))
    }

    @Test
    fun `titular craque custa mais`() {
        val seller = aiSeller(star = true)
        // 1,3 (titular) × 1,25 (craque) = 1,625 do valor.
        assertEquals(162_500_00.cents, aiAskingPrice(seller, seller.player(10), value))
    }

    @Test
    fun `clube sem caixa vende mais barato`() {
        assertEquals(85_000_00.cents, aiAskingPrice(aiSeller(cash = 0), reserve, value))
    }

    @Test
    fun `profundidade na posicao`() {
        assertEquals(1.5, depthFactor(0))
        assertEquals(1.2, depthFactor(1))
        assertEquals(1.0, depthFactor(3))
        assertEquals(0.9, depthFactor(4))
    }

    @Test
    fun `preco pedido nunca fica abaixo da proposta minima`() {
        assertEquals(MIN_OFFER_CENTS, aiAskingPrice(aiSeller(), reserve, 1_00.cents))
    }

    // ─── Decisão ────────────────────────────────────────────────────────

    @Test
    fun `proposta no preco ou muito acima e aceita`() {
        assertEquals(AiDecision.Accept, decide(value))
        assertEquals(AiDecision.Accept, decide(value * 3))
    }

    @Test
    fun `proposta abaixo do valor vira contraproposta pelo preco pedido`() {
        assertEquals(AiDecision.Counter(value), decide(80_000_00.cents))
    }

    @Test
    fun `proposta muito abaixo e recusada`() {
        assertEquals(AiDecision.Reject, decide(50_000_00.cents))
    }

    @Test
    fun `faixa negociavel depende da seed, e a mesma seed decide igual`() {
        val amount = 95_000_00.cents
        val outcomes = (1..200).map { decide(amount, seed = it) }
        assertTrue(AiDecision.Accept in outcomes)
        assertTrue(AiDecision.Counter(value) in outcomes)
        assertTrue(outcomes.all { it == AiDecision.Accept || it == AiDecision.Counter(value) })
        assertEquals(decide(amount, seed = 42), decide(amount, seed = 42))
    }

    @Test
    fun `multa paga obriga o clube a aceitar, mesmo abaixo do preco pedido`() {
        val seller = aiSeller(star = true)
        // Craque titular pede 162,5 mil; a multa (artificialmente baixa) de 120 mil vence.
        assertEquals(AiDecision.Accept, decide(120_000_00.cents, seller, seller.player(10), clause = 120_000_00.cents))
        assertIs<AiDecision.Counter>(decide(119_999_00.cents, seller, seller.player(10), clause = 120_000_00.cents))
    }

    // ─── Cláusula ───────────────────────────────────────────────────────

    private val strength = LeagueStrength(70)

    @Test
    fun `jogador da IA sem multa ganha a clausula padrao de 3 vezes o valor pleno`() {
        val expected = fullContractValue(reserve, strength).cents * DEFAULT_RELEASE_CLAUSE_MULTIPLIER
        val clause = releaseClauseOf(reserve, aiSeller(), strength)
        // Arredondada para cima a US$ 100.
        assertTrue(clause != null && clause.cents >= expected && clause.cents - expected < 100_00)
    }

    @Test
    fun `multa do contrato vale sobre a padrao`() {
        val contract = (reserve.employment as Employment.UnderContract).copy(releaseClause = 5_000_00.cents)
        assertEquals(5_000_00.cents, releaseClauseOf(reserve.copy(employment = contract), aiSeller(), strength))
    }

    @Test
    fun `jogador de tecnico humano sem multa nao tem clausula, e o livre tambem nao`() {
        assertNull(releaseClauseOf(reserve, aiSeller().copy(ownerId = 7), strength))
        assertNull(releaseClauseOf(reserve.copy(employment = Employment.FreeAgent), aiSeller(), strength))
    }

    @Test
    fun `clausula padrao fica acima do maior preco pedido possivel`() {
        // Pior caso de prêmio: titular, craque e sem reposição = 1,3 × 1,25 × 1,5.
        val maxPremium = STARTER_PREMIUM * STAR_PREMIUM * depthFactor(0)
        assertTrue(DEFAULT_RELEASE_CLAUSE_MULTIPLIER > maxPremium)
    }
}
