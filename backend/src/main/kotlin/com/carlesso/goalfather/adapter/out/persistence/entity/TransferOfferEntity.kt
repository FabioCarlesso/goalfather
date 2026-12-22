package com.carlesso.goalfather.adapter.out.persistence.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table

/**
 * Entidade JPA da proposta de transferência (issue #63). Separada do
 * `TransferOffer` de domínio pela regra de ouro do CLAUDE.md.
 *
 * `status` + `expiryReason` são o `sealed OfferStatus` achatado em duas
 * colunas de texto (o banco não tem soma de tipos); o mapper reconstrói o
 * `sealed`, como o `injuredForRounds` do jogador vira `Availability`.
 *
 * Sem `@Version`: toda transição é um UPDATE condicional ao status ainda
 * aberto — `PENDING` ou `COUNTERED` (ver `TransferOfferJpaRepository.saveIfPending`)
 * —, e como os demais estados são terminais, o status JÁ é a versão que importa.
 * O valor da contraproposta (issue #140) vai em `counter_amount`, preenchido só
 * em `COUNTERED`, como o `expiry_reason` em `EXPIRED`.
 */
@Entity
@Table(name = "transfer_offers")
class TransferOfferEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long = 0,

    @Column(name = "buyer_club_id", nullable = false)
    var buyerClubId: Long = 0,

    @Column(name = "buyer_club_name", nullable = false)
    var buyerClubName: String = "",

    @Column(name = "seller_club_id", nullable = false)
    var sellerClubId: Long = 0,

    @Column(name = "seller_club_name", nullable = false)
    var sellerClubName: String = "",

    @Column(name = "player_id", nullable = false)
    var playerId: Long = 0,

    @Column(name = "player_name", nullable = false)
    var playerName: String = "",

    @Column(name = "amount", nullable = false)
    var amount: Long = 0,

    @Column(name = "slots_left", nullable = false)
    var slotsLeft: Int = 0,

    @Column(name = "status", nullable = false, length = 16)
    var status: String = PENDING,

    @Column(name = "expiry_reason", length = 24)
    var expiryReason: String? = null,

    // Termos pessoais aceitos pelo jogador (issue #138, V26). Nulos em
    // proposta anterior à issue.
    @Column(name = "contract_salary")
    var contractSalary: Long? = null,

    @Column(name = "contract_years")
    var contractYears: Int? = null,

    @Column(name = "contract_release_clause")
    var contractReleaseClause: Long? = null,

    // Valor pedido pelo clube da IA (issue #140, V28). Só em COUNTERED.
    @Column(name = "counter_amount")
    var counterAmount: Long? = null,
) {
    companion object {
        /** Aguardando o vendedor. */
        const val PENDING: String = "PENDING"

        /** Aguardando o comprador responder à contraproposta (issue #140). */
        const val COUNTERED: String = "COUNTERED"

        /**
         * Os dois status com saída, como texto de JPQL — a condição de todo
         * UPDATE de transição e das leituras de "propostas vivas".
         */
        const val OPEN_STATUSES: String = "('$PENDING', '$COUNTERED')"
    }
}
