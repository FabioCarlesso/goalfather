import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MutationCache, QueryClient } from '@tanstack/react-query'
import toast from 'react-hot-toast'
import { useLocation } from 'react-router-dom'
import { MarketPage } from './MarketPage'
import { errorMessage } from '../api/errorMessages'
import { marketEntries, state } from '../mocks/seed'
import { formatMoney } from '../domain/formatters'
import { renderWithProviders } from '../test/render'
import { server } from '../test/setup'
import type { TransferResult } from '../domain/types'

// O <Toaster /> vive no App, fora desta árvore; o que interessa aqui é o que foi
// disparado. Mock (e não Toaster real) porque a store de toasts é global ao módulo
// e vazaria mensagens de um teste para o outro.
vi.mock('react-hot-toast', () => ({
  default: { success: vi.fn(), error: vi.fn(), dismiss: vi.fn() },
}))

const VIDIGAL = 'Lucas Vidigal'   // AT, OVR 81, 25a, US$ 90 mil, salário 6,4 mil
const PACHECO = 'André Pacheco'   // MC, OVR 77, 24a, US$ 44 mil, salário 4,6 mil
const APARICIO = 'Bruno Aparício' // ZG, OVR 79, 27a, US$ 60 mil, salário 5 mil
const RAMIRES = 'Eduardo Ramires' // GL, OVR 76, 28a, US$ 36 mil, salário 4,2 mil

function LocationProbe() {
  const { search } = useLocation()
  return <output data-testid="search">{search}</output>
}

const renderMarket = (initialEntry = '/market', queryClient?: QueryClient) =>
  renderWithProviders(
    <>
      <MarketPage />
      <LocationProbe />
    </>,
    { initialEntries: [initialEntry], queryClient },
  )

const shownNames = () =>
  screen
    .getAllByRole('button', { name: /^Comprar / })
    .map((button) => button.getAttribute('aria-label')?.replace('Comprar ', ''))

const buyButton = (name: string) => screen.getByRole('button', { name: `Comprar ${name}` })

/**
 * Comprar agora abre a oferta de contrato (issue #138): preenche o salário
 * (generoso por padrão, para o livre aceitar) e envia.
 */
async function offerTo(user: ReturnType<typeof userEvent.setup>, name: string, salaryDollars = 100_000) {
  await user.click(buyButton(name))
  const dialog = await screen.findByRole('dialog')
  const salary = within(dialog).getByLabelText(/Salário mensal/)
  await user.clear(salary)
  await user.type(salary, String(salaryDollars))
  await user.click(within(dialog).getByRole('button', { name: 'Oferecer contrato' }))
}

const rowOf = (name: string) => {
  const row = buyButton(name).closest('li')
  if (!row) throw new Error(`linha de ${name} não encontrada`)
  return row
}

const search = () => screen.getByTestId('search').textContent

// O RTL normaliza o espaço não separável do texto da tela, mas não o do texto buscado.
const money = (cents: number) => formatMoney(cents).replace(/\s/g, ' ')

describe('MarketPage (issue #111)', () => {
  const originalClub = state.clubs[1]!

  beforeEach(() => {
    vi.mocked(toast.success).mockClear()
    vi.mocked(toast.error).mockClear()
  })

  afterEach(() => {
    state.market = [...marketEntries]
    state.clubs[1] = originalClub
    // A compra registra o jogador (issue #137): sem zerar, a do teste seguinte
    // pelo mesmo jogador esbarraria no limite de 1 por janela.
    state.registrations = {}
  })

  describe('filtro por posição', () => {
    it('mostra só os jogadores da posição, com a posição abreviada', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)

      await user.click(screen.getByRole('button', { name: 'AT' }))

      await waitFor(() => expect(shownNames()).toEqual([VIDIGAL]))
      expect(screen.getByRole('button', { name: 'AT' })).toHaveAttribute('aria-pressed', 'true')
      expect(screen.getByRole('button', { name: 'Todos' })).toHaveAttribute('aria-pressed', 'false')
      expect(within(rowOf(VIDIGAL)).getByText('AT · 25a · OVR 81')).toBeInTheDocument()
      expect(search()).toBe('?pos=FW')

      await user.click(screen.getByRole('button', { name: 'Todos' }))
      await waitFor(() => expect(shownNames()).toHaveLength(4))
      expect(search()).toBe('')
    })
  })

  describe('ordenação', () => {
    it.each([
      ['Taxa', [RAMIRES, PACHECO, APARICIO, VIDIGAL]],
      ['OVR', [RAMIRES, PACHECO, APARICIO, VIDIGAL]],
      ['Idade', [PACHECO, VIDIGAL, APARICIO, RAMIRES]],
    ])('ordena por %s nos dois sentidos', async (label, ascending) => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)

      await user.selectOptions(screen.getByLabelText('Ordenar por'), label)
      await waitFor(() => expect(shownNames()).toEqual(ascending))

      await user.click(screen.getByRole('button', { name: 'Ordem: crescente' }))
      await screen.findByRole('button', { name: 'Ordem: decrescente' })
      // A ordem vem do servidor (issue #139): espera a página nova chegar.
      await waitFor(() => expect(shownNames()).toEqual([...ascending].reverse()))
    })

    it('grava ordenação e sentido na URL, omitindo os padrões', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)

      await user.selectOptions(screen.getByLabelText('Ordenar por'), 'Idade')
      await waitFor(() => expect(search()).toBe('?sort=age'))
      await user.click(screen.getByRole('button', { name: 'Ordem: crescente' }))
      await waitFor(() => expect(search()).toBe('?sort=age&dir=desc'))
    })
  })

  describe('busca', () => {
    it.each(['APARICIO', 'aparício', 'runo apar'])(
      '"%s" encontra pelo nome sem diferenciar maiúsculas e acentos',
      async (typed) => {
        const user = userEvent.setup()
        renderMarket()
        await screen.findByText(VIDIGAL)

        await user.type(screen.getByLabelText('Buscar por nome'), typed)

        await waitFor(() => expect(shownNames()).toEqual([APARICIO]))
        expect(screen.getByLabelText('Buscar por nome')).toHaveValue(typed)
      },
    )
  })

  describe('query string', () => {
    it('restaura ordenação, sentido e busca a partir da URL', async () => {
      renderMarket('/market?sort=age&dir=desc&q=a')

      await screen.findByText(VIDIGAL)
      expect(shownNames()).toEqual([RAMIRES, APARICIO, VIDIGAL, PACHECO])
      expect(screen.getByLabelText('Ordenar por')).toHaveValue('age')
      expect(screen.getByRole('button', { name: 'Ordem: decrescente' })).toBeInTheDocument()
      expect(screen.getByLabelText('Buscar por nome')).toHaveValue('a')
    })

    it('restaura a posição a partir da URL', async () => {
      renderMarket('/market?pos=GK')

      await screen.findByText(RAMIRES)
      expect(shownNames()).toEqual([RAMIRES])
      expect(screen.getByRole('button', { name: 'GL' })).toHaveAttribute('aria-pressed', 'true')
    })

    it('valores inválidos caem no padrão sem quebrar a tela', async () => {
      renderMarket('/market?pos=XX&sort=altura&dir=lateral')

      await screen.findByText(VIDIGAL)
      expect(shownNames()).toEqual([RAMIRES, PACHECO, APARICIO, VIDIGAL])
      expect(screen.getByRole('button', { name: 'Todos' })).toHaveAttribute('aria-pressed', 'true')
      expect(screen.getByLabelText('Ordenar por')).toHaveValue('price')
      expect(screen.getByRole('button', { name: 'Ordem: crescente' })).toBeInTheDocument()
    })
  })

  describe('mudanças antes de a URL anterior ser aplicada', () => {
    // O router aplica cada navegação numa transição, então `searchParams` pode
    // estar atrás da última mudança pedida. Foi o que derrubou o E2E no CI.
    it('digitar logo depois de mudar a ordem mantém os dois', async () => {
      renderMarket()
      await screen.findByText(VIDIGAL)

      act(() => {
        fireEvent.click(screen.getByRole('button', { name: 'Ordem: crescente' }))
        fireEvent.change(screen.getByLabelText('Buscar por nome'), { target: { value: 'vi' } })
      })

      await waitFor(() => expect(search()).toContain('q=vi'))
      expect(search()).toContain('dir=desc')
    })

    it('escolher uma posição logo depois de digitar não deixa o campo fora de sincronia', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)
      const field = screen.getByLabelText('Buscar por nome')

      act(() => {
        fireEvent.change(field, { target: { value: 'vi' } })
        fireEvent.click(screen.getByRole('button', { name: 'AT', exact: true }))
      })

      await waitFor(() => expect(search()).toContain('pos=FW'))
      expect(search()).toContain('q=vi')
      await waitFor(() => expect(shownNames()).toEqual([VIDIGAL]))

      await user.clear(field)
      await waitFor(() => expect(search()).not.toContain('q='))
      expect(field).toHaveValue('')
    })
  })

  describe('lista vazia', () => {
    it('sem resultado, explica e limpa os filtros mantendo a ordenação', async () => {
      const user = userEvent.setup()
      renderMarket('/market?pos=GK&q=zzz&sort=age')

      expect(await screen.findByText('Nenhum jogador encontrado.')).toBeInTheDocument()

      await user.click(screen.getByRole('button', { name: 'Limpar filtros' }))

      await waitFor(() => expect(shownNames()).toEqual([PACHECO, VIDIGAL, APARICIO, RAMIRES]))
      expect(search()).toBe('?sort=age')
      expect(screen.getByLabelText('Buscar por nome')).toHaveValue('')
    })

    it('mercado vazio mantém a mensagem própria, sem controles', async () => {
      server.use(
        http.get('/api/market', () => HttpResponse.json({ items: [], page: 0, size: 20, totalItems: 0, totalPages: 1 })),
      )
      renderMarket()

      expect(await screen.findByText('Nenhum jogador disponível no momento.')).toBeInTheDocument()
      expect(screen.queryByLabelText('Buscar por nome')).not.toBeInTheDocument()
    })
  })

  describe('busca do servidor (issue #139)', () => {
    it('nacionalidade, idade e valor viram parâmetros da busca e voltam à 1ª página', async () => {
      const user = userEvent.setup()
      const requests: URLSearchParams[] = []
      server.events.on('request:start', ({ request }) => {
        const url = new URL(request.url)
        if (url.pathname === '/api/market') requests.push(url.searchParams)
      })
      // Página além do fim: a busca vem vazia, e a tela oferece limpar os filtros.
      renderMarket('/market?p=2')
      await screen.findByText('Nenhum jogador encontrado.')
      expect(requests.at(-1)?.get('page')).toBe('1')

      await user.selectOptions(screen.getByLabelText('Idade'), 'Até 21')
      await waitFor(() => expect(search()).toBe('?age=sub21'))
      await user.selectOptions(screen.getByLabelText('Valor de mercado'), 'Acima de US$ 250 mil')
      await waitFor(() => expect(search()).toBe('?age=sub21&val=acima250k'))

      const last = requests.at(-1)
      expect(last?.get('maxAge')).toBe('21')
      expect(last?.get('minValue')).toBe(String(250_000_00))
      expect(last?.get('page')).toBe('0')
      expect(await screen.findByText('Nenhum jogador encontrado.')).toBeInTheDocument()
      server.events.removeAllListeners()
    })

    it('filtra pela nacionalidade escolhida entre os países do mundo', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)

      const nationality = screen.getByLabelText('Nacionalidade')
      await waitFor(() => expect(within(nationality).getByRole('option', { name: 'Inglaterra' })).toBeInTheDocument())
      await user.selectOptions(nationality, 'Inglaterra')

      await waitFor(() => expect(search()).toBe('?nat=ENG'))
      expect(await screen.findByText('Nenhum jogador encontrado.')).toBeInTheDocument()
    })

    it('navega entre as páginas que o servidor devolve', async () => {
      const user = userEvent.setup()
      const pages = [
        { items: state.market.slice(0, 2), page: 0, size: 2, totalItems: 4, totalPages: 2 },
        { items: state.market.slice(2, 4), page: 1, size: 2, totalItems: 4, totalPages: 2 },
      ]
      server.use(
        http.get('/api/market', ({ request }) => {
          const page = Number(new URL(request.url).searchParams.get('page'))
          return HttpResponse.json(pages[page])
        }),
      )
      renderMarket()

      expect(await screen.findByText('Página 1 de 2 · 4 jogadores')).toBeInTheDocument()
      expect(screen.getByRole('button', { name: 'Anterior' })).toBeDisabled()
      await user.click(screen.getByRole('button', { name: 'Próxima' }))

      expect(await screen.findByText('Página 2 de 2 · 4 jogadores')).toBeInTheDocument()
      expect(search()).toBe('?p=2')
      expect(screen.getByRole('button', { name: 'Próxima' })).toBeDisabled()
    })
  })

  describe('caixa', () => {
    it('aparece no topo e atualiza depois de uma compra', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(RAMIRES)

      const cash = await screen.findByText(money(160_000_00))
      expect(cash.closest('p')).toHaveTextContent(/^Caixa:/)

      await offerTo(user, RAMIRES)

      expect(await screen.findByText(money(124_000_00))).toBeInTheDocument()
      await waitFor(() => expect(screen.queryByText(RAMIRES)).not.toBeInTheDocument())
    })

    it('marca quem está acima do caixa e mantém a compra possível; o erro vem do backend', async () => {
      const user = userEvent.setup()
      state.clubs[1] = { ...originalClub, cash: 40_000_00 }
      renderMarket()
      await screen.findByText(money(40_000_00))

      expect(within(rowOf(RAMIRES)).queryByText('acima do seu caixa')).not.toBeInTheDocument()
      expect(within(rowOf(VIDIGAL)).getByText('acima do seu caixa')).toBeInTheDocument()

      expect(buyButton(VIDIGAL)).toBeEnabled()
      await offerTo(user, VIDIGAL)

      await waitFor(() =>
        expect(toast.error).toHaveBeenCalledWith(
          `Caixa insuficiente: necessário ${formatMoney(90_000_00)}, disponível ${formatMoney(40_000_00)}.`,
          { id: 'buy-result' },
        ),
      )
      expect(screen.getByText(VIDIGAL)).toBeInTheDocument()
    })
  })

  describe('resultado da compra', () => {
    it('sucesso vira toast verde, sem banner no topo', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(RAMIRES)

      await offerTo(user, RAMIRES)

      await waitFor(() => expect(toast.success).toHaveBeenCalledWith(`${RAMIRES} contratado!`, { id: 'buy-result' }))
      expect(toast.error).not.toHaveBeenCalled()
      expect(screen.queryByText('Contratação concluída')).not.toBeInTheDocument()
    })

    it('recusa do livre aparece no modal com o pedido, e oferecer o pedido contrata (issue 138)', async () => {
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(RAMIRES)

      await offerTo(user, RAMIRES, 500)

      const dialog = screen.getByRole('dialog')
      expect(await within(dialog).findByRole('alert')).toHaveTextContent(/salário abaixo do que ele pede/)
      // A recusa não vira toast: o modal já a mostra.
      expect(toast.error).not.toHaveBeenCalled()

      await user.click(within(dialog).getByRole('button', { name: 'Oferecer o que ele pede' }))
      await user.click(within(dialog).getByRole('button', { name: 'Oferecer contrato' }))

      await waitFor(() => expect(toast.success).toHaveBeenCalledWith(`${RAMIRES} contratado!`, { id: 'buy-result' }))
    })

    it.each<[TransferResult['type'], TransferResult, RegExp]>([
      ['InsufficientFunds', { type: 'InsufficientFunds', required: 100_00, available: 50_00 }, /^Caixa insuficiente/],
      ['SquadFull', { type: 'SquadFull', maxSize: 25 }, /^Elenco cheio/],
      ['PlayerNotAvailable', { type: 'PlayerNotAvailable', playerId: 104 }, /indisponível/],
      ['Conflict', { type: 'Conflict' }, /alterado por outra operação/],
    ])('%s vira toast vermelho com mensagem própria', async (_type, result, message) => {
      const user = userEvent.setup()
      server.use(http.post('/api/market/buy', () => HttpResponse.json(result)))
      renderMarket()
      await screen.findByText(RAMIRES)

      await offerTo(user, RAMIRES)

      await waitFor(() => expect(toast.error).toHaveBeenCalledTimes(1))
      expect(toast.error).toHaveBeenCalledWith(expect.stringMatching(message), { id: 'buy-result' })
      expect(toast.success).not.toHaveBeenCalled()
    })

    it('estrangeiro acima do limite do elenco avisa no modal, sem impedir a compra (issue 142)', async () => {
      const ARG = { code: 'ARG', name: 'Argentina', confederation: 'CONMEBOL' as const, flag: '🇦🇷' }
      state.market = state.market.map((e) =>
        e.player.name === VIDIGAL ? { ...e, player: { ...e.player, nationality: ARG } } : e)
      state.clubs[1] = {
        ...originalClub,
        squad: originalClub.squad.map((p, i) => (i < 9 ? { ...p, nationality: ARG, secondNationality: undefined } : p)),
      }
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)

      await user.click(buyButton(VIDIGAL))
      const dialog = await screen.findByRole('dialog')
      expect(await within(dialog).findByText(/terá \d+ estrangeiros, e só 9 podem ser escalados/)).toBeInTheDocument()
      expect(within(dialog).getByRole('button', { name: 'Oferecer contrato' })).toBeEnabled()
    })

    it('menor livre de outro país é recusado com a idade mínima (issue 142)', async () => {
      const ARG = { code: 'ARG', name: 'Argentina', confederation: 'CONMEBOL' as const, flag: '🇦🇷' }
      state.market = state.market.map((e) =>
        e.player.name === VIDIGAL
          ? { ...e, player: { ...e.player, nationality: ARG, secondNationality: undefined, age: 17 } }
          : e)
      const user = userEvent.setup()
      renderMarket()
      await screen.findByText(VIDIGAL)
      await offerTo(user, VIDIGAL)
      await waitFor(() => expect(toast.error).toHaveBeenCalledWith(
        'Menores de 18 anos não podem se transferir para outro país.', expect.anything(),
      ))
    })

    it('erro HTTP notifica uma vez só, pelo MutationCache global', async () => {
      const user = userEvent.setup()
      server.use(
        http.post('/api/market/buy', () =>
          HttpResponse.json({ code: 'INTERNAL_ERROR', message: 'boom' }, { status: 500 }),
        ),
      )
      // Mesma ligação de `main.tsx`: é ela quem transforma erro de mutation em toast.
      const queryClient = new QueryClient({
        defaultOptions: { queries: { retry: false, staleTime: 0, gcTime: 0 }, mutations: { retry: false } },
        mutationCache: new MutationCache({
          onError: (error) => {
            toast.error(errorMessage(error))
          },
        }),
      })
      renderMarket('/market', queryClient)
      await screen.findByText(RAMIRES)

      await offerTo(user, RAMIRES)

      await waitFor(() =>
        expect(toast.error).toHaveBeenCalledWith('Erro no servidor. Tente novamente em instantes.'),
      )
      expect(toast.error).toHaveBeenCalledTimes(1)
    })
  })

  it('falha ao carregar mostra mensagem amigável, sem o erro cru', async () => {
    server.use(
      http.get('/api/market', () =>
        HttpResponse.json({ code: 'INTERNAL_ERROR', message: 'boom' }, { status: 500 }),
      ),
    )
    renderMarket()

    expect(await screen.findByText('Erro no servidor. Tente novamente em instantes.')).toBeInTheDocument()
    expect(screen.queryByText(/ApiError|boom/)).not.toBeInTheDocument()
  })
})

describe('MarketPage — nacionalidade (issue #123)', () => {
  it('mostra a bandeira com o nome do país de cada jogador', async () => {
    renderMarket()
    await screen.findByRole('button', { name: `Comprar ${APARICIO}` })

    expect(within(rowOf(APARICIO)).getByRole('img', { name: 'Argentina' })).toHaveTextContent('🇦🇷')
    expect(within(rowOf(VIDIGAL)).getByRole('img', { name: 'Brasil' })).toBeInTheDocument()
  })
})
