package com.carlesso.goalfather.adapter.`in`.web

import com.carlesso.goalfather.adapter.`in`.web.dto.AuthResponse
import com.carlesso.goalfather.application.port.`in`.AiSellerDesk
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.domain.model.CareerSpell
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Countries
import com.carlesso.goalfather.domain.model.Position
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.cents
import com.carlesso.goalfather.domain.rules.aiAskingPrice
import com.carlesso.goalfather.test.farMatchday
import com.carlesso.goalfather.test.makePlayer
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Trava o FORMATO HTTP das propostas entre técnicos (issue #63): o `type` do
 * `TransferOfferResult` e do `OfferStatus` (sealed → kotlinx, não Jackson),
 * e os 403/404 de posse e existência. As regras em si estão cobertas sem
 * Spring (`TransferOfferRulesTest`, `TransferOfferServiceTest`).
 *
 * Os clubes são criados aqui (faixa 971_xxx) com dono = usuário recém-criado:
 * os clubes do seed têm 11 jogadores (não podem vender) e podem já ter sido
 * reivindicados por outros testes do mesmo contexto.
 */
@SpringBootTest
@AutoConfigureMockMvc
class OfferMvcTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var json: Json
    @Autowired private lateinit var clubRepo: ClubRepository
    @Autowired private lateinit var meterRegistry: MeterRegistry
    @Autowired private lateinit var aiSellers: AiSellerDesk

    /** Ver nota em [AuthSecurityMvcTest]: controllers suspend exigem asyncDispatch. */
    private fun MvcResult.await(): MockHttpServletResponse =
        if (request.isAsyncStarted) mockMvc.perform(asyncDispatch(this)).andReturn().response
        else response

    private data class Manager(val token: String, val clubId: Long)

    /** Usuário novo + clube humano dele, com [squadSize] jogadores (o 1º é goleiro). */
    private fun manager(clubId: Long, squadSize: Int = 12): Manager {
        val body = mockMvc.post("/api/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"username":"offer-${System.nanoTime()}","password":"secret123"}"""
        }.andReturn().await().contentAsString
        val auth = json.decodeFromString(AuthResponse.serializer(), body)
        runBlocking {
            val squad = (1L..squadSize.toLong()).map { n ->
                makePlayer(clubId * 100 + n, position = if (n == 1L) Position.GK else Position.MF)
            }
            val club = Club(ClubId(clubId), "Mvc FC $clubId", 10_000_000_00.cents, 10_000, squad, ownerId = auth.user.id)
            assertIs<ClubSaveResult.Saved>(clubRepo.save(club))
        }
        return Manager(auth.token, clubId)
    }

    private fun post(path: String, token: String, body: String? = null): MockHttpServletResponse =
        mockMvc.post(path) {
            header("Authorization", "Bearer $token")
            if (body != null) {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }
        }.andReturn().await()

    private fun get(path: String, token: String): MockHttpServletResponse =
        mockMvc.get(path) { header("Authorization", "Bearer $token") }.andReturn().await()

    /** Termos generosos por padrão (issue #138): US$ 1 milhão por mês, 2 temporadas. */
    private fun createBody(
        buyer: Manager,
        seller: Manager,
        playerN: Long = 5,
        amount: Long = 300_000_00,
        contract: String = """{"salary":100000000,"years":2}""",
    ) =
        """{"buyerClubId":${buyer.clubId},"sellerClubId":${seller.clubId},""" +
            """"playerId":${seller.clubId * 100 + playerN},"amount":$amount,"contract":$contract}"""

    private fun MockHttpServletResponse.jsonBody(): JsonObject =
        json.parseToJsonElement(contentAsString).jsonObject

    private fun JsonObject.type(): String = getValue("type").jsonPrimitive.content

    @Test
    fun `ciclo proposta - recusa sai com o type do contrato`() {
        val seller = manager(971_001)
        val buyer = manager(971_002)

        val created = post("/api/offers", buyer.token, createBody(buyer, seller))
        assertEquals(200, created.status)
        val body = created.jsonBody()
        assertEquals("Success", body.type())
        val offer = body.getValue("offer").jsonObject
        assertEquals("Pending", offer.getValue("status").jsonObject.type())
        assertEquals(3, offer.getValue("slotsLeft").jsonPrimitive.int)
        assertEquals("Mvc FC 971001", offer.getValue("sellerClubName").jsonPrimitive.content)
        // Os termos aceitos pelo jogador voltam na proposta (issue #138).
        assertEquals(2, offer.getValue("contract").jsonObject.getValue("years").jsonPrimitive.int)
        val offerId = offer.getValue("id").jsonPrimitive.long

        // O vendedor enxerga a proposta recebida na lista do clube.
        val listed = get("/api/clubs/${seller.clubId}/offers", seller.token)
        assertEquals(200, listed.status)
        val ids = json.parseToJsonElement(listed.contentAsString).jsonArray
            .map { it.jsonObject.getValue("id").jsonPrimitive.long }
        assertEquals(listOf(offerId), ids)

        val rejectsBefore = rejectCount()
        val rejected = post("/api/offers/$offerId/reject", seller.token).jsonBody()
        // Métrica por comando × desfecho (revisão do PR #94).
        assertEquals(rejectsBefore + 1, rejectCount())
        assertEquals("Success", rejected.type())
        assertEquals("Rejected", rejected.getValue("offer").jsonObject.getValue("status").jsonObject.type())

        // Estado terminal: aceitar depois da recusa é erro de negócio no 200.
        val late = post("/api/offers/$offerId/accept", seller.token)
        assertEquals(200, late.status)
        val lateBody = late.jsonBody()
        assertEquals("OfferNotPending", lateBody.type())
        assertEquals("Rejected", lateBody.getValue("status").jsonObject.type())
    }

    @Test
    fun `termos recusados pelo jogador voltam PlayerRefused e termos malformados sao 400 (issue 138)`() {
        val seller = manager(971_011)
        val buyer = manager(971_012)

        val refused = post("/api/offers", buyer.token, createBody(buyer, seller, contract = """{"salary":0,"years":2}"""))
        assertEquals(200, refused.status)
        val body = refused.jsonBody()
        assertEquals("PlayerRefused", body.type())
        assertEquals("LOW_SALARY", body.getValue("reason").jsonPrimitive.content)
        assertEquals(1, body.getValue("minYears").jsonPrimitive.int)

        val invalid = post("/api/offers", buyer.token, createBody(buyer, seller, contract = """{"salary":-1,"years":2}"""))
        assertEquals(400, invalid.status)
        assertEquals("INVALID_CONTRACT_OFFER", invalid.jsonBody().getValue("code").jsonPrimitive.content)
    }

    private fun rejectCount(): Double =
        meterRegistry.find("goalfather.transfer.offers").tags("action", "reject", "result", "success")
            .counter()?.count() ?: 0.0

    @Test
    fun `segunda proposta pendente pelo mesmo jogador volta OfferAlreadyPending`() {
        val seller = manager(971_031)
        val buyer = manager(971_032)
        assertEquals("Success", post("/api/offers", buyer.token, createBody(buyer, seller)).jsonBody().type())

        val again = post("/api/offers", buyer.token, createBody(buyer, seller, amount = 400_000_00)).jsonBody()

        assertEquals("OfferAlreadyPending", again.type())
    }

    @Test
    fun `vendedor com elenco minimo volta SellerSquadInvalid no 200`() {
        val seller = manager(971_011, squadSize = 11)
        val buyer = manager(971_012)

        val response = post("/api/offers", buyer.token, createBody(buyer, seller))

        assertEquals(200, response.status)
        val body = response.jsonBody()
        assertEquals("SellerSquadInvalid", body.type())
        assertEquals("TOO_FEW_PLAYERS", body.getValue("violation").jsonPrimitive.content)
        assertEquals(11, body.getValue("minSquadSize").jsonPrimitive.int)
    }

    @Test
    fun `posse e existencia viram 403 e 404`() {
        val seller = manager(971_021)
        val buyer = manager(971_022)

        // Propor em nome do clube de outro técnico.
        assertEquals(403, post("/api/offers", seller.token, createBody(buyer, seller)).status)
        // Ler as propostas de outro clube.
        assertEquals(403, get("/api/clubs/${seller.clubId}/offers", buyer.token).status)

        val offerId = post("/api/offers", buyer.token, createBody(buyer, seller)).jsonBody()
            .getValue("offer").jsonObject.getValue("id").jsonPrimitive.long
        // Comprador não aceita a própria proposta; vendedor não a retira.
        assertEquals(403, post("/api/offers/$offerId/accept", buyer.token).status)
        assertEquals(403, post("/api/offers/$offerId/withdraw", seller.token).status)

        val missing = post("/api/offers/999999999/accept", seller.token)
        assertEquals(404, missing.status)
        assertEquals("OFFER_NOT_FOUND", missing.jsonBody().getValue("code").jsonPrimitive.content)
    }

    @Test
    fun `menor entre paises volta MinorInternationalTransfer, e o extrato de solidariedade e so do dono (issue 142)`() {
        val seller = manager(971_061)
        val buyer = manager(971_062)
        runBlocking {
            val selling = clubRepo.findById(ClubId(seller.clubId))!!
            val young = selling.squad.map { if (it.id.value == seller.clubId * 100 + 5) it.copy(age = 17) else it.copy(age = 25) }
            // O formador é um terceiro clube, e o outro jogador de linha (6) passou por ele.
            val former = ClubId(aiClub(971_063))
            val squad = young.map {
                if (it.id.value == seller.clubId * 100 + 6) it.copy(career = listOf(CareerSpell(former, 12, 23), CareerSpell(selling.id, 23))) else it
            }
            assertIs<ClubSaveResult.Saved>(clubRepo.save(selling.copy(squad = squad)))
            val buying = clubRepo.findById(ClubId(buyer.clubId))!!
            assertIs<ClubSaveResult.Saved>(clubRepo.save(buying.copy(country = Countries.ENGLAND)))
        }

        val refused = post("/api/offers", buyer.token, createBody(buyer, seller, playerN = 5))
        assertEquals(200, refused.status)
        assertEquals("MinorInternationalTransfer", refused.jsonBody().type())
        assertEquals(18, refused.jsonBody().getValue("minAge").jsonPrimitive.int)

        val empty = get("/api/clubs/${seller.clubId}/solidarity-payments", seller.token)
        assertEquals(200, empty.status)
        assertEquals("[]", empty.contentAsString)
        assertEquals(403, get("/api/clubs/${seller.clubId}/solidarity-payments", buyer.token).status)
        assertEquals(404, get("/api/clubs/999999999/solidarity-payments", buyer.token).status)
    }

    // ─── Vendedor da IA (issue #140) ────────────────────────────────────

    /** Clube da IA (sem dono) com 12 jogadores, o 1º goleiro. */
    private fun aiClub(clubId: Long): Long {
        runBlocking {
            val squad = (1L..12L).map { n ->
                makePlayer(clubId * 100 + n, position = if (n == 1L) Position.GK else Position.MF, clubId = clubId)
            }
            assertIs<ClubSaveResult.Saved>(clubRepo.save(Club(ClubId(clubId), "Mvc IA $clubId", 0.cents, 10_000, squad)))
        }
        return clubId
    }

    /** O jogador [playerN] do elenco de [clubId] como a API o mostra. */
    private fun squadPlayer(clubId: Long, playerN: Long, token: String): JsonObject =
        get("/api/clubs/$clubId", token).jsonBody().getValue("squad").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("id").jsonPrimitive.long == clubId * 100 + playerN }

    @Test
    fun `clube da IA mostra a multa padrao, e paga-la contrata na hora`() {
        val ai = Manager(token = "", clubId = aiClub(971_041))
        val buyer = manager(971_042)
        val clause = squadPlayer(ai.clubId, 5, buyer.token)
            .getValue("contract").jsonObject.getValue("releaseClause").jsonPrimitive.long

        val response = post("/api/offers", buyer.token, createBody(buyer, ai, amount = clause)).jsonBody()

        assertEquals("Success", response.type())
        assertEquals("Accepted", response.getValue("offer").jsonObject.getValue("status").jsonObject.type())
        val bought = get("/api/clubs/${buyer.clubId}", buyer.token).jsonBody().getValue("squad").jsonArray
        assertEquals(true, bought.any { it.jsonObject.getValue("id").jsonPrimitive.long == ai.clubId * 100 + 5 })
    }

    @Test
    fun `contraproposta da IA sai com o valor no status, e o comprador fecha pela rota accept-counter`() {
        val ai = Manager(token = "", clubId = aiClub(971_051))
        val buyer = manager(971_052)
        val player = squadPlayer(ai.clubId, 5, buyer.token)
        val asking = runBlocking {
            val club = clubRepo.findById(ClubId(ai.clubId))!!
            aiAskingPrice(club, club.squad.first { it.id == PlayerId(ai.clubId * 100 + 5) }, Money(player.getValue("marketValue").jsonPrimitive.long))
        }
        val offerId = post("/api/offers", buyer.token, createBody(buyer, ai, amount = asking.cents * 8 / 10)).jsonBody()
            .getValue("offer").jsonObject.getValue("id").jsonPrimitive.long

        runBlocking { aiSellers.decide(farMatchday(1)) }

        val listed = json.parseToJsonElement(get("/api/clubs/${buyer.clubId}/offers", buyer.token).contentAsString).jsonArray
            .map { it.jsonObject }.first { it.getValue("id").jsonPrimitive.long == offerId }
        val status = listed.getValue("status").jsonObject
        assertEquals("Countered", status.type())
        assertEquals(asking.cents, status.getValue("amount").jsonPrimitive.long)

        val accepted = post("/api/offers/$offerId/accept-counter", buyer.token).jsonBody()
        assertEquals("Success", accepted.type())
        assertEquals(asking.cents, accepted.getValue("offer").jsonObject.getValue("amount").jsonPrimitive.long)
    }
}
