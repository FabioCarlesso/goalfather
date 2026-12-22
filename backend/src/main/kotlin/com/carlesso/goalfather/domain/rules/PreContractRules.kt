package com.carlesso.goalfather.domain.rules

import com.carlesso.goalfather.domain.model.Club
import com.carlesso.goalfather.domain.model.ClubId
import com.carlesso.goalfather.domain.model.CountryCode
import com.carlesso.goalfather.domain.model.Employment
import com.carlesso.goalfather.domain.model.Player
import com.carlesso.goalfather.domain.model.PlayerId
import com.carlesso.goalfather.domain.model.world.TransferWindow
import com.carlesso.goalfather.domain.result.PreContractResult
import java.time.LocalDate

/*
 * Pré-contrato (issue #141): nos últimos seis meses do vínculo o jogador pode
 * acertar com outro clube e sair de graça no fim dele. Funções PURAS — a data
 * de hoje é a do jogo, e as janelas chegam por parâmetro.
 */

/** Faltando estes dias (ou menos) para o término, o jogador pode assinar. */
const val PRE_CONTRACT_DAYS: Long = 180

/** O primeiro dia em que quem tem [contract] pode assinar um pré-contrato. */
fun preContractEligibleFrom(contract: Employment.UnderContract): LocalDate = contract.end.minusDays(PRE_CONTRACT_DAYS)

/**
 * Quem tem [contract] pode assinar um pré-contrato em [today]? Só o PRAZO: se
 * ele já assinou com alguém é outra pergunta (`contract.preContract`). `in` com
 * `..` funciona em qualquer `Comparable` — aqui, um intervalo fechado de datas.
 */
fun canSignPreContract(contract: Employment.UnderContract, today: LocalDate): Boolean =
    today in preContractEligibleFrom(contract)..contract.end

/**
 * Quando o jogador muda de clube: o primeiro dia, DEPOIS de [contractEnd], em
 * que a janela de [buyer] aceita um registro vindo de [origin] — a data de
 * início cai sempre numa janela do comprador, por construção. A assinatura, ao
 * contrário, não depende de janela. `null` = federação sem calendário nenhum.
 */
fun preContractStart(
    contractEnd: LocalDate,
    buyer: CountryCode,
    origin: CountryCode,
    windows: List<TransferWindow>,
): LocalDate? {
    val free = contractEnd.plusDays(1)
    // Bloqueado: a própria regra da janela diz a próxima abertura que serve
    // (a internacional, se o jogador vem de fora).
    val blocked = windowBlocker(buyer, origin, free, windows) ?: return free
    return blocked.nextOpens
}

/**
 * Primeiro motivo de negócio que impede [buyer] de assinar um pré-contrato com
 * [playerId], do elenco de [current], em [today] — ou `null`. [incoming] é
 * quantos pré-contratos o comprador já tem assinados.
 *
 * O elenco do comprador é PROJETADO para a data da mudança: saem os contratos
 * que vencem até o término do jogador e quem já assinou com outro clube, entram
 * os [incoming]. Sem isso, um clube cheio em junho não poderia planejar janeiro
 * — e um sem limite nenhum contrataria trinta de graça.
 *
 * O elenco mínimo só protege o clube da IA: ela não repõe quem perde (isso é da
 * #143), e ficaria sem time. O técnico humano responde pelo próprio elenco, como
 * já acontece com contrato que vence.
 */
fun preContractBlocker(
    buyer: Club,
    current: Club,
    playerId: PlayerId,
    incoming: Int,
    today: LocalDate,
    maxSquadSize: Int = MAX_SQUAD_SIZE,
): PreContractResult? {
    val player = current.squad.firstOrNull { it.id == playerId }
    val contract = player?.contract
    if (contract == null || buyer.id == current.id) return PreContractResult.PlayerNotAvailable(playerId)
    // Vale a idade na ASSINATURA (issue #142), mesmo que ele faça 18 até a chegada.
    if (isMinorInternationalTransfer(player, current, buyer)) {
        return PreContractResult.MinorInternationalTransfer(playerId, ADULT_AGE)
    }
    contract.preContract?.let { return PreContractResult.PreContractSigned(playerId, it) }
    if (!canSignPreContract(contract, today)) {
        return PreContractResult.TooEarly(playerId, preContractEligibleFrom(contract))
    }
    val staying = buyer.squad.count { it.preContract == null && !it.contractExpiresBy(contract.end) }
    if (staying + incoming >= maxSquadSize) return PreContractResult.SquadFull(maxSquadSize)

    val committed = current.squad.filter { it.preContract == null }
    return squadViolationAfterSale(committed, playerId)
        ?.takeIf { current.ownerId == null }
        ?.let { PreContractResult.SellerSquadInvalid(it, MIN_SQUAD_SIZE) }
}

/** Os jogadores destes clubes com pré-contrato assinado com [clubId]. */
fun List<Club>.incomingPreContracts(clubId: ClubId): List<Player> =
    flatMap { it.squad }.filter { it.preContract?.toClubId == clubId }
