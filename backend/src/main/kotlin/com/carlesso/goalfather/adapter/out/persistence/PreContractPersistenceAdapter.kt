package com.carlesso.goalfather.adapter.out.persistence

import com.carlesso.goalfather.application.port.out.ClubSaveResult
import com.carlesso.goalfather.application.port.out.PreContractRepository
import com.carlesso.goalfather.domain.model.Club
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport

/** Implementação de [PreContractRepository] — a mesma ponte dos outros adapters (issue #63). */
@Repository
class PreContractPersistenceAdapter(private val tx: PreContractTransaction) : PreContractRepository {

    override suspend fun complete(from: Club, to: Club): ClubSaveResult = withContext(Dispatchers.IO) {
        try {
            tx.complete(from, to)
        } catch (_: ConcurrencyFailureException) {
            ClubSaveResult.Conflict(from.id)
        }
    }
}

/** Bean separado para `@Transactional` passar pelo proxy do Spring. */
@Component
class PreContractTransaction(private val clubSaveTx: ClubSaveTransaction) {

    /**
     * Clubes travados em ordem crescente de id, como no `completeTransfer` das
     * propostas: duas operações que se cruzam não se esperam em círculo.
     */
    @Transactional
    fun complete(from: Club, to: Club): ClubSaveResult {
        val saved = listOf(from, to).sortedBy { it.id.value }.map { club ->
            // `return` dentro da lambda do `map` sai de `complete`: `map` é `inline`.
            when (val result = clubSaveTx.save(club)) {
                is ClubSaveResult.Saved -> result
                is ClubSaveResult.Conflict -> {
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
                    return result
                }
            }
        }
        return saved.first { it.club.id == to.id }
    }
}
