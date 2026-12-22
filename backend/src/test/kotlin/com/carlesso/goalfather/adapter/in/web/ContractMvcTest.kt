package com.carlesso.goalfather.adapter.`in`.web

import com.carlesso.goalfather.adapter.`in`.web.dto.AuthResponse
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.service.today
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Position
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.test.makePlayer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Formato HTTP da renovação (issue #138): o `type` do `RenewalResult`, o 400
 * de termos malformados e o 403 de posse, além da persistência do contrato e
 * do esfriamento (V26) num banco de verdade. As regras estão cobertas sem
 * Spring (`ContractNegotiationRulesTest`, `RenewContractServiceTest`).
 * Clubes na faixa 972_xxx.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContractMvcTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var json: Json
    @Autowired private lateinit var clubRepo: ClubRepository
    @Autowired private lateinit var leagueRepo: LeagueRepository

    private fun MvcResult.await(): MockHttpServletResponse =
        if (request.isAsyncStarted) mockMvc.perform(asyncDispatch(this)).andReturn().response
        else response

    private fun manager(clubId: Long): Pair<String, Long> {
        val body = mockMvc.post("/api/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"username":"renew-${System.nanoTime()}","password":"secret123"}"""
        }.andReturn().await().contentAsString
        val auth = json.decodeFromString(AuthResponse.serializer(), body)
        runBlocking {
            val squad = (1L..12L).map { n -> makePlayer(clubId * 100 + n, position = if (n == 1L) Position.GK else Position.MF) }
            val club = Club(ClubId(clubId), "Renova FC $clubId", 1_000_000_00.cents, 10_000, squad, ownerId = auth.user.id)
            assertIs<ClubSaveResult.Saved>(clubRepo.save(club))
        }
        return auth.token to clubId
    }

    private fun renew(token: String, clubId: Long, playerId: Long, body: String): MockHttpServletResponse =
        mockMvc.post("/api/clubs/$clubId/players/$playerId/renewal") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andReturn().await()

    private fun MockHttpServletResponse.jsonBody(): JsonObject = json.parseToJsonElement(contentAsString).jsonObject

    private fun JsonObject.type(): String = getValue("type").jsonPrimitive.content

    @Test
    fun `renovacao aceita grava o contrato novo e a ofensiva esfria a conversa`() {
        val (token, clubId) = manager(972_001)
        val playerId = clubId * 100 + 5

        val renewed = renew(token, clubId, playerId, """{"salary":100000000,"years":2,"releaseClause":500000000}""")
        assertEquals(200, renewed.status, renewed.contentAsString)
        val body = renewed.jsonBody()
        assertEquals("Renewed", body.type())
        val contract = body.getValue("player").jsonObject.getValue("contract").jsonObject
        assertEquals(500_000_000, contract.getValue("releaseClause").jsonPrimitive.long)
        // Gravado: o clube relido já tem o salário novo.
        val saved = runBlocking { assertNotNull(clubRepo.findById(ClubId(clubId))) }
        assertEquals(100_000_000.cents, saved.squad.first { it.id.value == playerId }.salary)

        // Abaixo do salário atual (piso da renovação) e ofensiva: esfria.
        val other = clubId * 100 + 6
        val refused = renew(token, clubId, other, """{"salary":1,"years":2}""").jsonBody()
        assertEquals("PlayerRefused", refused.type())
        assertEquals("LOW_SALARY", refused.getValue("reason").jsonPrimitive.content)
        val until = refused.getValue("cooldownUntil").jsonPrimitive.content

        val cooling = renew(token, clubId, other, """{"salary":100000000,"years":2}""").jsonBody()
        assertEquals("TalksCoolingDown", cooling.type())
        assertEquals(until, cooling.getValue("until").jsonPrimitive.content)
    }

    @Test
    fun `termos malformados sao 400, clube alheio 403 e jogador de fora vem no 200`() {
        val (token, clubId) = manager(972_011)
        val (otherToken, _) = manager(972_012)

        val invalid = renew(token, clubId, clubId * 100 + 5, """{"salary":100,"years":2,"releaseClause":0}""")
        assertEquals(400, invalid.status)
        assertEquals("INVALID_CONTRACT_OFFER", invalid.jsonBody().getValue("code").jsonPrimitive.content)

        // Salário acima do teto (US$ 100 milhões): 400, sem chegar à folha.
        assertEquals(400, renew(token, clubId, clubId * 100 + 5, """{"salary":${Long.MAX_VALUE},"years":2}""").status)

        assertEquals(403, renew(otherToken, clubId, clubId * 100 + 5, """{"salary":100,"years":2}""").status)

        val missing = renew(token, clubId, 1, """{"salary":100,"years":2}""")
        assertEquals(200, missing.status)
        assertEquals("PlayerNotAvailable", missing.jsonBody().type())
    }

    // ─── Pré-contrato (issue #141) ─────────────────────────────────────────

    private fun preContract(token: String, buyerId: Long, body: String): MockHttpServletResponse =
        mockMvc.post("/api/clubs/$buyerId/pre-contracts") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andReturn().await()

    private fun body(currentId: Long, n: Long, contract: String = """{"salary":100000000,"years":2}""") =
        """{"currentClubId":$currentId,"playerId":${currentId * 100 + n},"contract":$contract}"""

    @Test
    fun `pre-contrato assinado aparece no contrato e trava a renovacao`() {
        val (token, buyerId) = manager(972_021)
        val (currentToken, currentId) = manager(972_022)
        // O jogador 5 entra nos últimos 100 dias de contrato.
        runBlocking {
            val today = leagueRepo.today()
            val club = assertNotNull(clubRepo.findById(ClubId(currentId)))
            val squad = club.squad.map { p ->
                val contract = assertNotNull(p.contract)
                if (p.id.value != currentId * 100 + 5) p
                else p.copy(employment = contract.copy(start = today.minusYears(1), end = today.plusDays(100)))
            }
            assertIs<ClubSaveResult.Saved>(clubRepo.save(club.copy(squad = squad)))
        }

        val early = preContract(token, buyerId, body(currentId, 6)).jsonBody()
        assertEquals("TooEarly", early.type())

        val signed = preContract(token, buyerId, body(currentId, 5))
        assertEquals(200, signed.status, signed.contentAsString)
        assertEquals("Signed", signed.jsonBody().type())
        val contract = signed.jsonBody().getValue("player").jsonObject.getValue("contract").jsonObject
        assertEquals("false", contract.getValue("canSignPreContract").jsonPrimitive.content)
        assertEquals(buyerId, contract.getValue("preContract").jsonObject.getValue("clubId").jsonPrimitive.long)

        assertEquals("PreContractSigned", preContract(token, buyerId, body(currentId, 5)).jsonBody().type())
        val renewal = renew(currentToken, currentId, currentId * 100 + 5, """{"salary":100000000,"years":2}""").jsonBody()
        assertEquals("PreContractSigned", renewal.type())
    }

    @Test
    fun `pre-contrato - clube alheio 403, clube inexistente 404 e termos malformados 400`() {
        val (token, buyerId) = manager(972_031)
        val (_, currentId) = manager(972_032)

        assertEquals(403, preContract(token, currentId, body(buyerId, 5)).status)
        assertEquals(404, preContract(token, buyerId, body(999_999_999, 5)).status)
        assertEquals(400, preContract(token, buyerId, body(currentId, 5, """{"salary":-1,"years":2}""")).status)
    }
}
