import { useQuery } from '@tanstack/react-query'
import { api } from '../client'
import type { SolidarityPayment } from '../../domain/types'

/**
 * Extrato de solidariedade do clube (issue #142). `staleTime: 0`: o repasse
 * nasce de uma venda entre OUTROS clubes, então nada do que o técnico faz aqui
 * invalidaria a query — abrir a aba é que busca de novo.
 */
export function useSolidarityPayments(clubId: number) {
  return useQuery({
    queryKey: ['solidarity-payments', clubId] as const,
    queryFn: () => api.get<SolidarityPayment[]>(`/api/clubs/${clubId}/solidarity-payments`),
    staleTime: 0,
    enabled: clubId > 0,
  })
}
