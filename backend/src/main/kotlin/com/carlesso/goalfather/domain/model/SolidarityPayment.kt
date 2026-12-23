package com.carlesso.goalfather.domain.model

import java.time.LocalDate

/**
 * Um repasse de solidariedade (issue #142): [amount] sai do que o vendedor
 * recebeu e vai para [receiverClubId], que formou o jogador. Os nomes são uma
 * foto do momento, como na `TransferOffer`: o extrato segue legível depois.
 */
data class SolidarityPayment(
    val receiverClubId: ClubId,
    val receiverClubName: String,
    val playerId: PlayerId,
    val playerName: String,
    val sellerClubId: ClubId,
    val sellerClubName: String,
    val buyerClubId: ClubId,
    val buyerClubName: String,
    val amount: Money,
    val paidOn: LocalDate,
)
