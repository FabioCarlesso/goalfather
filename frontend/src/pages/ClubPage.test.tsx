import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import toast from 'react-hot-toast'
import { Route, Routes } from 'react-router-dom'
import { ClubPage } from './ClubPage'
import { renderWithProviders } from '../test/render'
import { server } from '../test/setup'
import type { Club, Contract, Player, PreContractRequest, PreContractResult } from '../domain/types'

// Pré-contrato na página do clube (issue #141). A data do mock começa em
// janeiro, longe dos 180 dias: o elenco vem de um handler com os campos que o
// backend mandaria em julho.

vi.mock('react-hot-toast', () => ({
  default: { success: vi.fn(), error: vi.fn(), dismiss: vi.fn() },
}))

const player = (id: number, name: string, contract: Partial<Contract> = {}): Player => ({
  id, name, position: 'MF', overall: 70, pace: 70, shooting: 70, passing: 70, defending: 70,
  stamina: 100, salary: 5_000_00, age: 25, goals: 0, yellowCards: 0, redCards: 0,
  availability: { type: 'Available' }, suspensions: [], star: false,
  nationality: { code: 'BRA', name: 'Brasil', confederation: 'CONMEBOL', flag: '🇧🇷' },
  contract: { start: '2026-01-01', end: '2026-12-31', finalSeason: true, canSignPreContract: false, ...contract },
})

const signedPlayer = player(3, 'Caio Comprometido', {
  preContract: { clubId: 9, clubName: 'Santos', effectiveFrom: '2027-01-04' },
})
const free = player(2, 'Beto Livre', { canSignPreContract: true })
const committedToMe = player(2, 'Beto Livre', {
  preContract: { clubId: 1, clubName: 'Flamengo', effectiveFrom: '2027-01-04' },
})

let squad: Player[]
let sent: PreContractRequest[]

const answerWith = (...results: PreContractResult[]) =>
  server.use(http.post('/api/clubs/1/pre-contracts', async ({ request }) => {
    sent.push((await request.json()) as PreContractRequest)
    const result = results.shift()!
    if (result.type === 'Signed') squad = squad.map((p) => (p.id === result.player.id ? result.player : p))
    return HttpResponse.json(result)
  }))

const row = (name: string) => within(screen.getByText(name).closest('li')!)

describe('ClubPage — pré-contrato (issue #141)', () => {
  beforeEach(() => {
    squad = [player(1, 'Ari Longo'), free, signedPlayer]
    sent = []
    server.use(http.get('/api/clubs/2', () => HttpResponse.json({
      id: 2, name: 'Palmeiras', cash: 0, stadiumCapacity: 1000, squad, ownerId: null,
      country: { code: 'BRA', name: 'Brasil', confederation: 'CONMEBOL', flag: '🇧🇷' },
    } as unknown as Club)))
  })
  afterEach(() => vi.clearAllMocks())

  const open = async () => {
    renderWithProviders(<Routes><Route path="/clubs/:id" element={<ClubPage />} /></Routes>, { initialEntries: ['/clubs/2'] })
    await screen.findByText('Beto Livre')
  }

  it('mostra quem pode assinar e quem já assinou, e só oferece a quem pode', async () => {
    await open()
    expect(row('Beto Livre').getByText('Pode assinar pré-contrato')).toBeInTheDocument()
    expect(row('Caio Comprometido').getByText('Pré-contrato com Santos a partir de 04/01/2027')).toBeInTheDocument()
    expect(screen.getAllByRole('button', { name: /^Oferecer pré-contrato a/ })).toHaveLength(1)
    // Comprometido com um terceiro clube: nem proposta ao clube adianta.
    expect(row('Caio Comprometido').getByRole('button', { name: 'Propor' })).toBeDisabled()
    expect(row('Ari Longo').getByRole('button', { name: 'Propor' })).toBeEnabled()
  })

  it('recusa aparece no modal; oferecendo o pedido, ele assina e o elenco atualiza', async () => {
    const user = userEvent.setup()
    answerWith(
      { type: 'PlayerRefused', playerId: 2, reason: 'LOW_SALARY', demandedSalary: 9_000_00, minYears: 1, maxYears: 4 },
      { type: 'Signed', player: committedToMe },
    )
    await open()
    await user.click(screen.getByRole('button', { name: 'Oferecer pré-contrato a Beto Livre' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Pré-contrato com Beto Livre' }))
    await user.click(dialog.getByRole('button', { name: 'Oferecer pré-contrato' }))
    expect(await dialog.findByRole('alert')).toHaveTextContent('salário abaixo do que ele pede')

    await user.click(dialog.getByRole('button', { name: 'Oferecer o que ele pede' }))
    await user.click(dialog.getByRole('button', { name: 'Oferecer pré-contrato' }))

    expect(await screen.findByText('Pré-contrato com Flamengo a partir de 04/01/2027')).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(sent.map((r) => [r.currentClubId, r.playerId, r.contract.salary])).toEqual([[2, 2, 5_000_00], [2, 2, 9_000_00]])
    expect(toast.success).toHaveBeenCalledWith('Beto Livre assinou pré-contrato e chega em 04/01/2027!', expect.anything())
    // Já é nosso: ainda dá para pagar a taxa e antecipar a chegada.
    expect(row('Beto Livre').getByRole('button', { name: 'Propor' })).toBeEnabled()
  })

  it('erro de negócio fecha o modal e vira aviso', async () => {
    const user = userEvent.setup()
    answerWith({ type: 'SquadFull', maxSize: 25 })
    await open()
    await user.click(screen.getByRole('button', { name: 'Oferecer pré-contrato a Beto Livre' }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Oferecer pré-contrato' }))
    await waitFor(() => expect(toast.error).toHaveBeenCalledWith(
      'Seu elenco já estará cheio na chegada dele — limite de 25 jogadores.', expect.anything(),
    ))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })
})
