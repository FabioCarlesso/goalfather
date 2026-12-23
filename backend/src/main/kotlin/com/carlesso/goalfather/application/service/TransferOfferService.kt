package com.carlesso.goalfather.application.service

import com.carlesso.goalfather.application.port.`in`.AiSellerDesk
import com.carlesso.goalfather.application.port.`in`.TransferOfferUseCase
import com.carlesso.goalfather.application.port.out.ClubRepository
import com.carlesso.goalfather.application.port.out.CompetitionCatalogRepository
import com.carlesso.goalfather.application.port.out.LeagueRepository
import com.carlesso.goalfather.application.port.out.TransferCompletion
import com.carlesso.goalfather.application.port.out.TransferOfferRepository
import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.ContractOffer
import com.carlesso.goalfather.domain.model.ExpiryReason
import com.carlesso.goalfather.domain.model.GameCompetition
import com.carlesso.goalfather.domain.model.Matchday
import com.carlesso.goalfather.domain.model.Money
import com.carlesso.goalfather.domain.model.OfferId
import com.carlesso.goalfather.domain.model.OfferStatus
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.RoundStatus
import com.carlesso.goalfather.domain.model.SolidarityPayment
import com.carlesso.goalfather.domain.model.TransferOffer
import com.carlesso.goalfather.domain.model.sumOfMoney
import com.carlesso.goalfather.domain.result.OfferResult
import com.carlesso.goalfather.domain.rules.AiDecision
import com.carlesso.goalfather.domain.rules.OFFER_DEADLINE_SLOTS
import com.carlesso.goalfather.domain.rules.PlayerResponse
import com.carlesso.goalfather.domain.rules.aiSellerDecision
import com.carlesso.goalfather.domain.rules.leagueStrengthOf
import com.carlesso.goalfather.domain.rules.offerBlocker
import com.carlesso.goalfather.domain.rules.playerResponse
import com.carlesso.goalfather.domain.rules.releaseClauseOf
import com.carlesso.goalfather.domain.rules.solidarityShares
import com.carlesso.goalfather.domain.rules.squadMarketValue
import com.carlesso.goalfather.domain.rules.stature
import com.carlesso.goalfather.domain.rules.transferredTo
import java.time.LocalDate
import kotlin.random.Random

/**
 * Implementação de [TransferOfferUseCase] (issue #63) e da mesa do vendedor da
 * IA, [AiSellerDesk] (issue #140). As regras — o que bloqueia uma
 * transferência, quais transições existem, quanto a IA pede — são do domínio
 * (`offerBlocker`, `TransferOffer.accept()`, `aiSellerDecision`...); aqui só
 * se orquestra leitura, posse e gravação.
 *
 * Todo acordo fechado passa por [closeDeal], venha ele do vendedor humano
 * (aceite), do comprador (contraproposta aceita), da multa paga na criação ou
 * do clube da IA na virada do encaixe. Uma transferência, um caminho.
 */
class TransferOfferService(
    private val offerRepo: TransferOfferRepository,
    private val clubRepo: ClubRepository,
    private val leagueRepo: LeagueRepository,
    // Força das ligas do comprador e do vendedor (issue #138): pesam na
    // exigência salarial e no degrau para baixo dos termos pessoais.
    private val catalogRepo: CompetitionCatalogRepository,
    // Janela do comprador e limite de registros (issue #137).
    private val windows: TransferWindowGuard = TransferWindowGuard.UNRESTRICTED,
) : TransferOfferUseCase, AiSellerDesk {

    override suspend fun offersOf(clubId: ClubId): List<TransferOffer> = offerRepo.findByClub(clubId)

    override suspend fun create(
        buyerClubId: ClubId,
        sellerClubId: ClubId,
        playerId: PlayerId,
        amount: Money,
        terms: ContractOffer,
        requesterId: Long,
    ): OfferResult {
        val buyer = clubRepo.findById(buyerClubId) ?: return OfferResult.ClubNotFound(buyerClubId)
        if (buyer.ownerId != requesterId) return OfferResult.NotOwner
        val seller = clubRepo.findById(sellerClubId) ?: return OfferResult.ClubNotFound(sellerClubId)

        // Mesmas regras do aceite, rodadas já na criação: o comprador fica
        // sabendo agora que o vendedor não pode abrir mão do goleiro, em vez de
        // descobrir rodadas depois, quando o vendedor tentar aceitar.
        offerBlocker(buyer, seller, playerId, amount)?.let { return it }
        // Janela do COMPRADOR, com o país do vendedor como origem (issue #137):
        // a proposta nem nasce se o aceite não poderia registrar o jogador.
        windows.registrationBlocker(buyer, seller.country.code, playerId)
            ?.let { return it.toOfferRejection(playerId) }
        // Uma pendente por comprador × jogador (revisão do PR #94). É checagem
        // de leitura: dois cliques simultâneos ainda podem gravar duas — o que
        // não corrompe nada (o aceite de uma expira a outra como rival).
        offerRepo.findPendingForPlayer(playerId)
            .firstOrNull { it.buyerClubId == buyer.id }
            ?.let { return OfferResult.OfferAlreadyPending(it.id) }
        // `offerBlocker` garante que o jogador está no elenco do vendedor.
        val player = seller.squad.first { it.id == playerId }

        // Termos pessoais (issue #138): o jogador responde já na criação, por
        // regra determinística — a proposta só nasce com o "sim" dele, e o
        // aceite do vendedor assina exatamente esses termos. Sair de um clube
        // (ou de uma liga) muito mais forte cobra o degrau.
        val catalog = catalogRepo.findAll()
        val response = playerResponse(
            player,
            terms,
            buyer = buyer.stature(catalog.leagueStrengthOf(buyer)),
            current = seller.stature(catalog.leagueStrengthOf(seller)),
        )
        if (response is PlayerResponse.Refuses) return OfferResult.PlayerRefused(player.id, response)

        // Multa paga (issue #140): o clube não decide, é obrigado a liberar. O
        // jogador já disse "sim" aos termos acima, então o acordo fecha agora.
        // Durante a simulação, nem nasce: o jogador não troca de clube no meio
        // do encaixe, e o comprador tenta de novo depois.
        val clause = releaseClauseOf(player, seller, catalog.leagueStrengthOf(seller))
        val paysClause = clause != null && amount >= clause
        if (paysClause) roundInProgress()?.let { return it }

        val offer = offerRepo.create(
            TransferOffer(
                id = NEW_OFFER,
                buyerClubId = buyer.id,
                buyerClubName = buyer.name,
                sellerClubId = seller.id,
                sellerClubName = seller.name,
                playerId = player.id,
                playerName = player.name,
                amount = amount,
                slotsLeft = OFFER_DEADLINE_SLOTS,
                terms = terms,
            ),
        )
        if (!paysClause) return OfferResult.Success(offer)
        // Se o fechamento falhar (caixa, janela, lock), a proposta segue
        // pendente: o clube da IA a aceita na virada (a multa decide por ele),
        // e o técnico humano vendedor ainda pode aceitá-la.
        return retryOnConflict(isConflict = { it is OfferResult.Conflict }) {
            val current = offerRepo.findById(offer.id) ?: return@retryOnConflict OfferResult.OfferNotFound(offer.id)
            val accepted = current.accept() ?: return@retryOnConflict closed(current)
            closeDeal(current, accepted, seller = clubRepo.findById(current.sellerClubId) ?: seller)
        }
    }

    /**
     * Aceite = a transferência de fato. Repetido do zero no conflito de lock
     * otimista de um dos clubes (issue #89), como a escalação: cada tentativa
     * relê proposta e clubes e revalida TUDO — a escrita concorrente pode ter
     * sido outro aceite pelo mesmo jogador, e aí a releitura encontra esta
     * proposta já expirada (`OfferExpired`), que é o desfecho certo do perdedor.
     */
    override suspend fun accept(offerId: OfferId, requesterId: Long): OfferResult =
        retryOnConflict(isConflict = { it is OfferResult.Conflict }) {
            attemptAccept(offerId, requesterId)
        }

    private suspend fun attemptAccept(offerId: OfferId, requesterId: Long): OfferResult {
        val offer = offerRepo.findById(offerId) ?: return OfferResult.OfferNotFound(offerId)
        val seller = clubRepo.findById(offer.sellerClubId) ?: return OfferResult.ClubNotFound(offer.sellerClubId)
        if (seller.ownerId != requesterId) return OfferResult.NotOwner
        val accepted = offer.accept() ?: return closed(offer)
        roundInProgress()?.let { return it }
        return closeDeal(offer, accepted, seller)
    }

    /**
     * O comprador aceita a contraproposta do clube da IA (issue #140): o
     * acordo sai pelo valor pedido. Mesmo retry do aceite do vendedor.
     */
    override suspend fun acceptCounter(offerId: OfferId, requesterId: Long): OfferResult =
        retryOnConflict(isConflict = { it is OfferResult.Conflict }) {
            attemptAcceptCounter(offerId, requesterId)
        }

    private suspend fun attemptAcceptCounter(offerId: OfferId, requesterId: Long): OfferResult {
        val offer = offerRepo.findById(offerId) ?: return OfferResult.OfferNotFound(offerId)
        val buyer = clubRepo.findById(offer.buyerClubId) ?: return OfferResult.ClubNotFound(offer.buyerClubId)
        if (buyer.ownerId != requesterId) return OfferResult.NotOwner
        val accepted = offer.acceptCounter() ?: return closed(offer)
        roundInProgress()?.let { return it }
        val seller = clubRepo.findById(offer.sellerClubId) ?: return OfferResult.ClubNotFound(offer.sellerClubId)
        return closeDeal(offer, accepted, seller)
    }

    /**
     * Guarda da rodada (issue #63): durante a simulação o jogador não troca de
     * clube. É uma checagem de leitura, não um lock — se a rodada começar
     * entre ela e o commit, o lock otimista dos clubes ainda impede que a
     * finalização da rodada e a transferência se pisem (a rodada relê e
     * reaplica, issue #89); o que a guarda evita é o caso comum, o técnico
     * agindo com a rodada já rolando na tela dele.
     */
    private suspend fun roundInProgress(): OfferResult.RoundInProgress? =
        leagueRepo.findLatest()
            ?.takeIf { it.status == RoundStatus.InProgress }
            ?.let { OfferResult.RoundInProgress(it.matchday) }

    /**
     * Fecha o acordo [accepted] (a proposta [offer] já no estado `Accepted`,
     * com o valor final em `amount`) e faz a transferência numa transação só.
     * Revalida TUDO, porque entre a proposta e o acordo o caixa do comprador e
     * os elencos podem ter mudado. O valor que vale é o de [accepted]: numa
     * contraproposta aceita, é o pedido pela IA, não o oferecido.
     */
    private suspend fun closeDeal(offer: TransferOffer, accepted: TransferOffer, seller: Club): OfferResult {
        val buyer = clubRepo.findById(offer.buyerClubId) ?: return OfferResult.ClubNotFound(offer.buyerClubId)
        val amount = accepted.amount
        when (val blocker = offerBlocker(buyer, seller, offer.playerId, amount)) {
            null -> Unit
            // O jogador saiu do elenco do vendedor desde a proposta (venda ao
            // mercado, aposentadoria): nenhum aceite futuro daria certo, então
            // a proposta morre agora em vez de seguir pendente com um "Aceitar"
            // fadado a falhar (revisão do PR #94).
            is OfferResult.PlayerNotAvailable -> return expireOrphan(offer)
            // Os demais podem mudar (caixa do comprador, elenco do vendedor):
            // a proposta segue aberta e quem decide pode tentar de novo.
            else -> return blocker
        }
        // Janela e limite de registros (issue #137). A proposta segue aberta:
        // a virada do encaixe é quem a expira quando a janela fecha.
        windows.registrationBlocker(buyer, seller.country.code, offer.playerId)
            ?.let { return it.toOfferRejection(offer.playerId) }

        // Trocar de clube é trocar de contrato: assina os termos que o jogador
        // aceitou na proposta (issue #138), a partir da data do jogo. Proposta
        // gravada antes da issue (sem termos) mantém o comportamento da #136: o
        // comprador assume o contrato antigo, realinhado à liga dele.
        val selling = seller.squad.first { it.id == offer.playerId }
        val player = offer.terms
            ?.let { leagueRepo.signAccepted(selling, buyer, it, leagueRepo.today()) }
            ?: selling.transferredTo(buyer, today = leagueRepo.findLatest()?.matchday?.date ?: selling.contract?.start)

        // Quem disputava o mesmo jogador expira junto, na mesma transação.
        // `mapNotNull`: a transição devolve `null` para quem já não estava
        // aberta — e essa não precisa mudar.
        val rivals = offerRepo.findPendingForPlayer(offer.playerId)
            .filter { it.id != offer.id }
            .mapNotNull { it.expire(ExpiryReason.PLAYER_TRANSFERRED) }

        val solidarity = solidarityPayments(selling, seller, buyer, amount)
        // O que cada lado paga ou recebe além do valor do acordo.
        val handedOver = solidarity.sumOfMoney { it.amount }
        val backToBuyer = solidarity.filter { it.receiverClubId == buyer.id }.sumOfMoney { it.amount }

        val completion = offerRepo.completeTransfer(
            accepted = accepted,
            seller = seller.copy(
                cash = seller.cash + amount - handedOver,
                squad = seller.squad.filterNot { it.id == player.id },
            ),
            buyer = buyer.copy(
                cash = buyer.cash - amount + backToBuyer,
                squad = buyer.squad + player,
            ),
            rivals = rivals,
            solidarity = solidarity,
        )
        return when (completion) {
            TransferCompletion.Completed -> {
                windows.recordRegistration(player.id, buyer.id)
                OfferResult.Success(accepted)
            }
            // Recusada/retirada/expirada entre a leitura e o commit: relê para
            // contar o que de fato aconteceu com ela.
            TransferCompletion.OfferNoLongerPending -> current(offer.id)
            is TransferCompletion.Conflict -> OfferResult.Conflict(completion.clubId)
        }
    }

    /**
     * Os repasses de solidariedade que SAEM do vendedor (issue #142). A parte do
     * próprio vendedor, quando ele também formou o jogador, fica no caixa dele e
     * não vira repasse. Um formador que não existe mais no mundo também não: o
     * dinheiro fica com o vendedor em vez de sumir.
     */
    private suspend fun solidarityPayments(player: Player, seller: Club, buyer: Club, fee: Money): List<SolidarityPayment> {
        val shares = solidarityShares(player, seller, buyer, fee).filter { it.clubId != seller.id }
        if (shares.isEmpty()) return emptyList()
        val today = leagueRepo.today()
        return shares.mapNotNull { share ->
            val receiver = clubRepo.findById(share.clubId) ?: return@mapNotNull null
            SolidarityPayment(
                receiverClubId = receiver.id,
                receiverClubName = receiver.name,
                playerId = player.id,
                playerName = player.name,
                sellerClubId = seller.id,
                sellerClubName = seller.name,
                buyerClubId = buyer.id,
                buyerClubName = buyer.name,
                amount = share.amount,
                paidOn = today,
            )
        }
    }

    // ─── Vendedor da IA (issue #140) ─────────────────────────────────────

    /**
     * Cada proposta ainda sem resposta a um clube da IA recebe a decisão dele.
     * Só [OfferStatus.Pending]: a contraproposta já respondida espera o
     * comprador. Uma falha numa proposta não impede as outras (cada uma grava
     * sozinha, condicional ao status), e o `PlayRoundService` roda isto como
     * efeito secundário: no pior caso, a decisão sai na virada seguinte.
     */
    override suspend fun decide(matchday: Matchday) {
        val waiting = offerRepo.findPending().filter { it.isPending }
        if (waiting.isEmpty()) return
        val catalog = catalogRepo.findAll()
        val today = leagueRepo.today()
        for (offer in waiting) {
            val seller = clubRepo.findById(offer.sellerClubId) ?: continue
            if (seller.ownerId == null) decideAsAi(offer, seller, catalog, today, matchday)
        }
    }

    private suspend fun decideAsAi(
        offer: TransferOffer,
        seller: Club,
        catalog: List<GameCompetition>,
        today: LocalDate,
        matchday: Matchday,
    ) {
        val player = seller.squad.firstOrNull { it.id == offer.playerId } ?: run {
            expireOrphan(offer)
            return
        }
        val decision = aiSellerDecision(
            seller = seller,
            player = player,
            amount = offer.amount,
            value = squadMarketValue(player, seller, catalog, today),
            releaseClause = releaseClauseOf(player, seller, catalog.leagueStrengthOf(seller)),
            rng = Random(aiDecisionSeed(offer.id, matchday)),
        )
        // `when` sobre o `sealed AiDecision`, exaustivo e sem `else`.
        when (decision) {
            AiDecision.Accept -> acceptAsAi(offer.id)
            is AiDecision.Counter -> offer.counter(decision.amount)?.let { offerRepo.saveIfPending(it) }
            AiDecision.Reject -> offer.reject()?.let { offerRepo.saveIfPending(it) }
        }
    }

    /**
     * O clube da IA aceitou: fecha o acordo com o mesmo retry do aceite
     * humano. Se o acordo esbarrar numa regra (o comprador ficou sem caixa,
     * encheu o elenco, a janela fechou), a IA não espera: recusa. Conflito que
     * sobreviveu ao retry deixa a proposta pendente para a virada seguinte.
     */
    private suspend fun acceptAsAi(offerId: OfferId) {
        val result = retryOnConflict(isConflict = { it is OfferResult.Conflict }) {
            val offer = offerRepo.findById(offerId) ?: return@retryOnConflict OfferResult.OfferNotFound(offerId)
            val seller = clubRepo.findById(offer.sellerClubId)
                ?: return@retryOnConflict OfferResult.ClubNotFound(offer.sellerClubId)
            val accepted = offer.accept() ?: return@retryOnConflict closed(offer)
            closeDeal(offer, accepted, seller)
        }
        val blockedByRule = result is OfferResult.Rejection &&
            result !is OfferResult.Conflict && result !is OfferResult.OfferExpired && result !is OfferResult.OfferNotPending
        if (blockedByRule) offerRepo.findById(offerId)?.reject()?.let { offerRepo.saveIfPending(it) }
    }

    override suspend fun reject(offerId: OfferId, requesterId: Long): OfferResult =
        resolve(offerId, requesterId, side = { it.sellerClubId }, transition = TransferOffer::reject)

    override suspend fun withdraw(offerId: OfferId, requesterId: Long): OfferResult =
        resolve(offerId, requesterId, side = { it.buyerClubId }, transition = TransferOffer::withdraw)

    /**
     * Recusa e retirada: só a proposta muda, nenhum clube. [side] diz qual
     * clube o usuário precisa possuir; [transition] é a transição do domínio —
     * passada como *function reference* (`TransferOffer::reject`), o idioma
     * Kotlin para "estratégia" sem interface de uma função só.
     */
    private suspend fun resolve(
        offerId: OfferId,
        requesterId: Long,
        side: (TransferOffer) -> ClubId,
        transition: (TransferOffer) -> TransferOffer?,
    ): OfferResult {
        val offer = offerRepo.findById(offerId) ?: return OfferResult.OfferNotFound(offerId)
        val club = clubRepo.findById(side(offer)) ?: return OfferResult.ClubNotFound(side(offer))
        if (club.ownerId != requesterId) return OfferResult.NotOwner
        val next = transition(offer) ?: return closed(offer)
        return if (offerRepo.saveIfPending(next)) OfferResult.Success(next) else current(offerId)
    }

    /** Expira [offer] por jogador transferido e conta isso ao vendedor. */
    private suspend fun expireOrphan(offer: TransferOffer): OfferResult {
        val expired = offer.expire(ExpiryReason.PLAYER_TRANSFERRED) ?: return closed(offer)
        return if (offerRepo.saveIfPending(expired)) closed(expired) else current(offer.id)
    }

    /** Relê a proposta que deixou de estar pendente e explica por quê. */
    private suspend fun current(offerId: OfferId): OfferResult =
        offerRepo.findById(offerId)?.let(::closed) ?: OfferResult.OfferNotFound(offerId)

    /**
     * Erro de quem tentou agir sobre uma proposta que já não está pendente.
     * `Pending` só chega aqui se a releitura correu com outra escrita que ainda
     * não comitou — "não está mais pendente" continua sendo o que o comando
     * encontrou, então vai junto do status lido.
     */
    private fun closed(offer: TransferOffer): OfferResult.Rejection = when (val status = offer.status) {
        is OfferStatus.Expired -> OfferResult.OfferExpired(offer.id, status.reason)
        OfferStatus.Pending, is OfferStatus.Countered, OfferStatus.Accepted, OfferStatus.Rejected,
        OfferStatus.Withdrawn -> OfferResult.OfferNotPending(offer.id, status)
    }

    private companion object {
        /** Id de proposta ainda não gravada — o repositório gera o real. */
        val NEW_OFFER = OfferId(0)

        /**
         * Seed da decisão da IA: a proposta e o encaixe que acabou. `String.hashCode`
         * é definido pela especificação da JVM, então a seed é estável entre
         * execuções — a mesma virada decide sempre igual.
         */
        fun aiDecisionSeed(offerId: OfferId, matchday: Matchday): Long =
            offerId.value * 1_000_003L + matchday.key.hashCode()
    }
}
