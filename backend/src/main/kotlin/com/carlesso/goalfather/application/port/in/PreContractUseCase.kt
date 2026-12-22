package com.carlesso.goalfather.application.port.`in`

import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.result.PreContractResult
import java.time.LocalDate

/**
 * Oferecer um pré-contrato a um jogador de outro clube em fim de contrato
 * (issue #141). O clube atual não opina; quem decide é o jogador. A posse do
 * clube comprador é checada no controller, como na renovação.
 */
interface PreContractUseCase {
    suspend fun sign(buyerClubId: ClubId, currentClubId: ClubId, playerId: PlayerId, offer: ContractOffer): PreContractResult
}

/**
 * O relógio dos pré-contratos: o `PlayRoundService` o chama a cada encaixe
 * encerrado, com a data em que o jogo entra, e quem já chegou à data do
 * pré-contrato muda de clube. Mesmo desenho do [AiSellerDesk].
 */
fun interface PreContractClock {
    suspend fun complete(today: LocalDate)

    companion object {
        /** Ninguém muda: o default do `PlayRoundService` montado à mão nos testes. */
        val NONE: PreContractClock = PreContractClock { }
    }
}
