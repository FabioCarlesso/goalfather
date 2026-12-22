package com.carlesso.goalfather.adapter.`in`.web.dto

import com.carlesso.goalfather.domain.model.SolidarityPayment
import kotlinx.serialization.Serializable

/** Um repasse de solidariedade (issue #142) — schema `SolidarityPayment` do contrato. */
@Serializable
data class SolidarityPaymentDto(
    val receiverClubId: Long,
    val receiverClubName: String,
    val playerId: Long,
    val playerName: String,
    val sellerClubId: Long,
    val sellerClubName: String,
    val buyerClubId: Long,
    val buyerClubName: String,
    val amount: Long,
    val paidOn: String,
)

fun SolidarityPayment.toDto(): SolidarityPaymentDto = SolidarityPaymentDto(
    receiverClubId = receiverClubId.value,
    receiverClubName = receiverClubName,
    playerId = playerId.value,
    playerName = playerName,
    sellerClubId = sellerClubId.value,
    sellerClubName = sellerClubName,
    buyerClubId = buyerClubId.value,
    buyerClubName = buyerClubName,
    amount = amount.cents,
    paidOn = paidOn.toString(),
)
