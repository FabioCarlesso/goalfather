package com.carlesso.goalfather.domain.result

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.PreContract
import com.carlesso.goalfather.domain.rules.PlayerResponse
import com.carlesso.goalfather.domain.rules.SquadViolation
import java.time.LocalDate

/**
 * Desfecho de uma oferta de pré-contrato (issue #141). Erros de negócio como
 * VALOR; posse e existência dos clubes viram status HTTP no controller, como na
 * renovação.
 */
sealed interface PreContractResult {

    /** Assinado: [player] segue em [currentClub] até a data do pré-contrato. */
    data class Signed(val currentClub: Club, val player: Player) : PreContractResult

    /** Faltam mais de 180 dias para o término: só a partir de [eligibleFrom]. */
    data class TooEarly(val playerId: PlayerId, val eligibleFrom: LocalDate) : PreContractResult

    /** Ele já assinou — com quem ofereceu ou com outro. */
    data class PreContractSigned(val playerId: PlayerId, val preContract: PreContract) : PreContractResult

    /** O jogador recusou os termos (mesma regra da compra, issue #138). */
    data class PlayerRefused(val playerId: PlayerId, val refusal: PlayerResponse.Refuses) : PreContractResult

    /** Não está no elenco informado — ou é do próprio clube que oferece. */
    data class PlayerNotAvailable(val playerId: PlayerId) : PreContractResult

    /** O elenco projetado do comprador já está no limite. */
    data class SquadFull(val maxSize: Int) : PreContractResult

    /** O clube da IA ficaria sem elenco jogável. */
    data class SellerSquadInvalid(val violation: SquadViolation, val minSquadSize: Int) : PreContractResult

    /** A federação do comprador não tem janela em que registrá-lo. */
    data object NoTransferWindow : PreContractResult

    /** Lock otimista do clube atual (issue #89) que sobreviveu ao retry: nada foi aplicado. */
    data class Conflict(val clubId: ClubId) : PreContractResult
}
