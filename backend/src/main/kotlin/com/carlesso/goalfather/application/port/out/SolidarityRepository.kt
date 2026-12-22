package com.carlesso.goalfather.application.port.out

import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.SolidarityPayment

/**
 * Leitura do extrato de solidariedade (issue #142). Só leitura: o registro nasce
 * na transação da transferência ([TransferOfferRepository.completeTransfer]).
 */
fun interface SolidarityRepository {
    /** Repasses recebidos por [clubId] ou descontados das vendas dele, do mais novo ao mais antigo (limitado). */
    suspend fun findByClub(clubId: ClubId): List<SolidarityPayment>
}
