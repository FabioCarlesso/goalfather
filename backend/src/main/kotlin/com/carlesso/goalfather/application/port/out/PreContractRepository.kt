package com.carlesso.goalfather.application.port.out

import com.carlesso.goalfather.domain.model.Club

/**
 * Port de saída da mudança de clube por pré-contrato (issue #141): os dois
 * elencos gravados JUNTOS, sob o lock otimista de cada um. Em dois `save`
 * separados, uma falha no meio deixaria o jogador sem clube nenhum. A
 * assinatura não passa por aqui — é um `save` comum do clube atual.
 */
fun interface PreContractRepository {
    /** Grava [from] (já sem o jogador) e [to] (já com ele), ou nenhum dos dois. */
    suspend fun complete(from: Club, to: Club): ClubSaveResult
}
