package com.carlesso.goalfather.adapter.out.persistence

import com.carlesso.goalfather.adapter.out.persistence.entity.SolidarityPaymentEntity
import com.carlesso.goalfather.adapter.out.persistence.repository.SolidarityPaymentJpaRepository
import com.carlesso.goalfather.application.port.out.SolidarityRepository
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.SolidarityPayment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Repository

/** Extrato de solidariedade (issue #142) — a mesma ponte coroutine → JPA dos outros adapters. */
@Repository
class SolidarityPersistenceAdapter(private val repo: SolidarityPaymentJpaRepository) : SolidarityRepository {

    override suspend fun findByClub(clubId: ClubId): List<SolidarityPayment> = withContext(Dispatchers.IO) {
        repo.findRecentByClub(clubId.value, PageRequest.of(0, RECENT_PAYMENTS_LIMIT)).map { it.toDomain() }
    }
}

/** Quantos repasses o extrato de um clube traz. */
private const val RECENT_PAYMENTS_LIMIT: Int = 50

internal fun SolidarityPayment.toEntity(): SolidarityPaymentEntity = SolidarityPaymentEntity(
    receiverClubId = receiverClubId.value,
    receiverClubName = receiverClubName,
    playerId = playerId.value,
    playerName = playerName,
    sellerClubId = sellerClubId.value,
    sellerClubName = sellerClubName,
    buyerClubId = buyerClubId.value,
    buyerClubName = buyerClubName,
    amount = amount.cents,
    paidOn = paidOn,
)

private fun SolidarityPaymentEntity.toDomain(): SolidarityPayment = SolidarityPayment(
    receiverClubId = ClubId(receiverClubId),
    receiverClubName = receiverClubName,
    playerId = PlayerId(playerId),
    playerName = playerName,
    sellerClubId = ClubId(sellerClubId),
    sellerClubName = sellerClubName,
    buyerClubId = ClubId(buyerClubId),
    buyerClubName = buyerClubName,
    amount = Money(amount),
    paidOn = paidOn,
)
