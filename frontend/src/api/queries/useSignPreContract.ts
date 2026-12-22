import { useMutation, useQueryClient } from '@tanstack/react-query'
import toast from 'react-hot-toast'
import { api } from '../client'
import { preContractErrorMessage } from '../errorMessages'
import { formatGameDate } from '../../domain/calendar'
import type { PreContractRequest, PreContractResult } from '../../domain/types'
import { clubKey } from './useClub'

const PRE_CONTRACT_TOAST = 'pre-contract-result'

/**
 * Oferecer pré-contrato a um jogador de outro clube (issue #141). O desfecho
 * vem no 200 (`PreContractResult`): a recusa do jogador aparece no modal, que a
 * recebe pelo `onSuccess` do chamador; o resto é aviso.
 */
export function useSignPreContract(buyerClubId: number) {
  const qc = useQueryClient()
  return useMutation({
    mutationFn: (request: PreContractRequest) =>
      api.post<PreContractResult>(`/api/clubs/${buyerClubId}/pre-contracts`, request),
    onSuccess: (result, { currentClubId }) => {
      if (result.type === 'PlayerRefused') return
      if (result.type === 'Signed') {
        const from = result.player.contract?.preContract?.effectiveFrom
        toast.success(
          `${result.player.name} assinou pré-contrato${from ? ` e chega em ${formatGameDate(from)}` : ''}!`,
          { id: PRE_CONTRACT_TOAST },
        )
      } else {
        toast.error(preContractErrorMessage(result), { id: PRE_CONTRACT_TOAST })
      }
      // O elenco atual dele mudou — ou o que tínhamos em cache estava velho.
      qc.invalidateQueries({ queryKey: clubKey(currentClubId) })
    },
  })
}
