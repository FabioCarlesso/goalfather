package com.carlesso.goalfather.application.service

import com.carlesso.goalfather.application.port.`in`.PreContractClock
import com.carlesso.goalfather.application.port.`in`.PreContractUseCase
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.CompetitionCatalogRepository
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.PreContractRepository
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.PreContract
import com.carlesso.goalfather.domain.result.PreContractResult
import com.carlesso.goalfather.domain.rules.PlayerResponse
import com.carlesso.goalfather.domain.rules.incomingPreContracts
import com.carlesso.goalfather.domain.rules.leagueStrengthOf
import com.carlesso.goalfather.domain.rules.playerResponse
import com.carlesso.goalfather.domain.rules.preContractBlocker
import com.carlesso.goalfather.domain.rules.signed
import com.carlesso.goalfather.domain.rules.stature
import org.slf4j.LoggerFactory
import java.time.LocalDate

/**
 * Pré-contratos (issue #141): a assinatura ([PreContractUseCase]) e a mudança
 * de clube na data ([PreContractClock]). As regras são do domínio
 * (`PreContractRules.kt`, `playerResponse`).
 *
 * **Quem assina primeiro leva.** O pré-contrato é gravado no contrato do
 * jogador, dentro do elenco do clube ATUAL e sob o lock otimista dele. É a mesma
 * linha que a renovação e a venda gravam: de duas ações simultâneas só uma
 * passa, e a outra relê e encontra o jogador comprometido (ou renovado).
 */
class PreContractService(
    private val clubRepo: ClubRepository,
    private val leagueRepo: LeagueRepository,
    private val catalogRepo: CompetitionCatalogRepository,
    private val preContracts: PreContractRepository,
    private val windows: TransferWindowGuard = TransferWindowGuard.UNRESTRICTED,
) : PreContractUseCase, PreContractClock {

    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun sign(
        buyerClubId: ClubId,
        currentClubId: ClubId,
        playerId: PlayerId,
        offer: ContractOffer,
    ): PreContractResult = retryOnConflict(isConflict = { it is PreContractResult.Conflict }) {
        attempt(buyerClubId, currentClubId, playerId, offer)
    }

    private suspend fun attempt(
        buyerClubId: ClubId,
        currentClubId: ClubId,
        playerId: PlayerId,
        offer: ContractOffer,
    ): PreContractResult {
        val clubs = clubRepo.findAll()
        val unavailable = PreContractResult.PlayerNotAvailable(playerId)
        val buyer = clubs.firstOrNull { it.id == buyerClubId } ?: return unavailable
        val current = clubs.firstOrNull { it.id == currentClubId } ?: return unavailable
        val incoming = clubs.incomingPreContracts(buyer.id).size
        preContractBlocker(buyer, current, playerId, incoming, leagueRepo.today())?.let { return it }

        val player = current.squad.first { it.id == playerId }
        val contract = player.contract ?: return unavailable
        val effectiveFrom = windows.preContractStart(buyer, current.country.code, contract.end)
            ?: return PreContractResult.NoTransferWindow

        val catalog = catalogRepo.findAll()
        val response = playerResponse(
            player,
            offer,
            buyer = buyer.stature(catalog.leagueStrengthOf(buyer)),
            current = current.stature(catalog.leagueStrengthOf(current)),
        )
        if (response is PlayerResponse.Refuses) return PreContractResult.PlayerRefused(playerId, response)

        val committed = player.signed(
            contract.copy(preContract = PreContract(buyer.id, buyer.name, offer, effectiveFrom)),
        )
        val updated = current.copy(squad = current.squad.map { if (it.id == playerId) committed else it })
        return when (val saved = clubRepo.save(updated)) {
            is ClubSaveResult.Saved -> PreContractResult.Signed(saved.club, committed)
            is ClubSaveResult.Conflict -> PreContractResult.Conflict(saved.clubId)
        }
    }

    /**
     * Muda de clube quem chegou à data. Lê tudo do estado gravado, então é
     * seguro repetir: quem não conseguiu mudar neste encaixe (conflito que
     * sobreviveu ao retry) muda no seguinte.
     */
    override suspend fun complete(today: LocalDate) {
        val due = clubRepo.findAll().flatMap { club ->
            club.squad.filter { it.isDue(today) }.map { club.id to it.id }
        }
        for ((clubId, playerId) in due) {
            val result = retryOnConflict(isConflict = { it is ClubSaveResult.Conflict }) { move(clubId, playerId, today) }
            if (result is ClubSaveResult.Conflict) {
                log.warn("Pré-contrato do jogador {} em conflito; segue no próximo encaixe", playerId.value)
            }
        }
    }

    /** A mudança de um jogador, ou `null` se não há mais o que mudar. */
    private suspend fun move(fromId: ClubId, playerId: PlayerId, today: LocalDate): ClubSaveResult? {
        val from = clubRepo.findById(fromId) ?: return null
        val player = from.squad.firstOrNull { it.id == playerId && it.isDue(today) } ?: return null
        val preContract = player.preContract ?: return null
        val to = clubRepo.findById(preContract.toClubId) ?: return null

        val arriving = leagueRepo.signAccepted(player, to, preContract.terms, today)
        val result = preContracts.complete(
            from = from.copy(squad = from.squad.filterNot { it.id == playerId }),
            to = to.copy(squad = to.squad + arriving),
        )
        // Conta para o limite de registros da janela (issue #137), como a compra.
        if (result is ClubSaveResult.Saved) windows.recordRegistration(playerId, to.id)
        return result
    }

    private fun Player.isDue(today: LocalDate): Boolean =
        preContract?.let { !it.effectiveFrom.isAfter(today) } ?: false
}
