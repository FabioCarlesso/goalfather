package com.carlesso.goalfather.adapter.out.persistence.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDate

/** Uma linha do extrato de solidariedade (issue #142). Só INSERT: um repasse feito não muda. */
@Entity
@Table(name = "solidarity_payments")
class SolidarityPaymentEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long = 0,

    @Column(name = "receiver_club_id", nullable = false)
    var receiverClubId: Long = 0,

    @Column(name = "receiver_club_name", nullable = false)
    var receiverClubName: String = "",

    @Column(name = "player_id", nullable = false)
    var playerId: Long = 0,

    @Column(name = "player_name", nullable = false)
    var playerName: String = "",

    @Column(name = "seller_club_id", nullable = false)
    var sellerClubId: Long = 0,

    @Column(name = "seller_club_name", nullable = false)
    var sellerClubName: String = "",

    @Column(name = "buyer_club_id", nullable = false)
    var buyerClubId: Long = 0,

    @Column(name = "buyer_club_name", nullable = false)
    var buyerClubName: String = "",

    @Column(name = "amount", nullable = false)
    var amount: Long = 0,

    @Column(name = "paid_on", nullable = false)
    var paidOn: LocalDate = LocalDate.EPOCH,
)
