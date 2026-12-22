import { expect, GENEROUS_CONTRACT, myClubId, offerContract, registerRival, test } from './helpers'
import type { Page } from '@playwright/test'

// Propostas entre técnicos humanos (issue #63) e a clubes da IA (issue #140).
// Roda contra MSW (`npm run e2e`) e contra o backend Spring (`npm run e2e:real`).
//
// O segundo técnico (o "rival") age pela API, de dentro da página: o `fetch`
// do `page.evaluate` passa pelo service worker do MSW no modo mock e pelo
// proxy do Vite no modo real — o mesmo caminho do app, nos dois modos. A
// sessão do técnico da UI não muda: o rival manda o próprio token no header.
//
// Toda navegação do técnico da UI depois do setup é CLIENT-SIDE (cliques no
// menu): no modo mock, um reload devolveria o estado do mock ao seed e
// apagaria a compra e a proposta feitas no meio do teste.

/** Compra pela UI o primeiro jogador do mercado. `false` se o mercado estiver vazio. */
async function buyFromMarket(page: Page): Promise<boolean> {
  await page.getByRole('navigation').getByRole('link', { name: 'Mercado' }).click()
  await expect(page.getByRole('heading', { name: 'Mercado' })).toBeVisible()
  const buy = page.getByRole('button', { name: 'Comprar' })
  await expect(buy.first().or(page.getByText('Nenhum jogador disponível'))).toBeVisible()
  if ((await buy.count()) === 0) return false
  await offerContract(page, buy.first())
  await expect(page.getByText(/contratado!/)).toBeVisible({ timeout: 10_000 })
  return true
}

test.describe('Offers flow', () => {
  test('proposta recebida é aceita e o jogador muda de clube', async ({ page }) => {
    // Com 11 jogadores o clube não pode vender (elenco mínimo): compra um antes.
    test.skip(!(await buyFromMarket(page)), 'mercado vazio (estado já consumido em e2e:real)')
    const rival = await registerRival(page)
    test.skip(rival == null, 'nenhum clube livre para o rival (estado já consumido em e2e:real)')

    // O rival propõe por um jogador de linha do elenco do técnico da UI.
    const sellerId = await myClubId(page)
    const created = await page.evaluate(async ({ rival, sellerId, contract }) => {
      const club = (await (await fetch(`/api/clubs/${sellerId}`, {
        headers: { Authorization: `Bearer ${rival.token}` },
      })).json()) as { squad: { id: number; position: string }[] }
      // Do elenco ORIGINAL (o último de linha): o recém-comprado do mercado já
      // foi registrado nesta janela e esbarraria no limite de 1 por janela (#137).
      const target = club.squad.filter((p) => p.position !== 'GK').at(-1)!
      const res = await fetch('/api/offers', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${rival.token}` },
        body: JSON.stringify({ buyerClubId: rival.clubId, sellerClubId: sellerId, playerId: target.id, amount: 100_000_00, contract }),
      })
      return ((await res.json()) as { type: string }).type
    }, { rival: rival!, sellerId, contract: GENEROUS_CONTRACT })
    expect(created).toBe('Success')

    // O badge do cabeçalho leva à visão geral, onde ficam as propostas; o elenco
    // é contado na aba Elenco antes e depois do aceite (issue #107).
    const clubTabs = page.getByRole('navigation', { name: 'Seções do clube' })
    const sellButtons = page.getByRole('button', { name: /^Vender / })
    await page.getByRole('navigation', { name: 'Principal' }).getByRole('link', { name: /^Clube/ }).click()
    await clubTabs.getByRole('link', { name: 'Elenco' }).click()
    await expect(sellButtons.first()).toBeVisible()
    const before = await sellButtons.count()

    await clubTabs.getByRole('link', { name: 'Visão geral' }).click()
    const panel = page.getByRole('region', { name: /Propostas/ })
    await expect(panel.getByText(rival!.clubName)).toBeVisible({ timeout: 20_000 })
    await panel.getByRole('button', { name: 'Aceitar' }).click()
    await expect(panel.getByText('Aceita')).toBeVisible({ timeout: 10_000 })

    await clubTabs.getByRole('link', { name: 'Elenco' }).click()
    await expect(sellButtons).toHaveCount(before - 1)
  })

  test('proposta enviada pela página do rival e depois retirada', async ({ page }) => {
    const rival = await registerRival(page)
    test.skip(rival == null, 'nenhum clube livre para o rival (estado já consumido em e2e:real)')

    // O rival compra um jogador para poder vender sem ficar abaixo do mínimo.
    const bought = await page.evaluate(async ({ rival, contract }) => {
      const auth = { Authorization: `Bearer ${rival.token}` }
      // Um goleiro (issue #139): a proposta vai ao 1º de linha do rival, e o
      // recém-comprado (já registrado na janela) não pode ser ele.
      const market = ((await (await fetch('/api/market?position=GK', { headers: auth })).json()) as { items: { player: { id: number } }[] }).items
      if (market.length === 0) return false
      const res = await fetch('/api/market/buy', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...auth },
        body: JSON.stringify({ clubId: rival.clubId, playerId: market[0]!.player.id, contract }),
      })
      return ((await res.json()) as { type: string }).type === 'Success'
    }, { rival: rival!, contract: GENEROUS_CONTRACT })
    test.skip(!bought, 'mercado vazio (estado já consumido em e2e:real)')

    // Tabela → clube do rival → proposta por um jogador de linha.
    await page.getByRole('navigation').getByRole('link', { name: 'Tabela' }).click()
    await page.getByRole('link', { name: rival!.clubName }).first().click()
    await expect(page.getByRole('heading', { name: rival!.clubName })).toBeVisible()
    await expect(page.getByText('Técnico humano — responde às propostas quando quiser')).toBeVisible()

    const outfield = page.getByRole('listitem').filter({ hasNotText: 'GK ·' })
    await outfield.first().getByRole('button', { name: 'Propor' }).click()
    await page.getByLabel('Valor da proposta (US$)').fill('10000')
    // Termos pessoais (issue #138): o jogador responde já na criação.
    await page.getByLabel(/Salário mensal/).fill('1000000')
    await page.getByLabel('Duração').selectOption('2')
    await page.getByRole('button', { name: 'Enviar proposta' }).click()
    await expect(page.getByText(/Proposta enviada por/)).toBeVisible({ timeout: 10_000 })

    // A proposta aparece nas enviadas da Dashboard; retirar a encerra.
    await page.getByRole('navigation').getByRole('link', { name: /^Clube/ }).click()
    const panel = page.getByRole('region', { name: /Propostas/ })
    await panel.getByRole('button', { name: 'Retirar' }).click()
    await expect(panel.getByText('Retirada')).toBeVisible({ timeout: 10_000 })
  })

  test('pagar a multa de um jogador de clube da IA contrata na hora (issue 140)', async ({ page }) => {
    // Na liga do técnico (a tabela que a página Tabela mostra), o jogador de
    // linha de clube da IA com a menor multa que cabe no caixa — de preferência
    // num elenco com sobra. No mock os elencos têm 11: aí a multa paga esbarra
    // no elenco mínimo, e o teste confere que a IA não fica com elenco inválido.
    const mine = await myClubId(page)
    const pick = await page.evaluate(async (mine) => {
      const auth = { Authorization: `Bearer ${localStorage.getItem('gf:token')}` }
      type Squad = { id: number; name: string; position: string; contract?: { releaseClause?: number } }[]
      type ClubView = { name: string; cash: number; ownerId?: number | null; squad: Squad }
      const clubOf = async (id: number) => (await (await fetch(`/api/clubs/${id}`, { headers: auth })).json()) as ClubView
      const tables = (await (await fetch('/api/league/standings', { headers: auth })).json()) as
        { rows: { clubId: number }[] }[]
      const league = tables.find((t) => t.rows.some((r) => r.clubId === mine))
      const cash = (await clubOf(mine)).cash
      let best: { club: string; player: string; clause: number; spare: boolean } | null = null
      for (const row of league?.rows ?? []) {
        if (row.clubId === mine) continue
        const club = await clubOf(row.clubId)
        if (club.ownerId != null) continue
        const spare = club.squad.length > 11
        for (const p of club.squad) {
          const clause = p.contract?.releaseClause
          if (p.position === 'GK' || clause == null || clause > cash) continue
          const better = best == null || (spare && !best.spare) || (spare === best.spare && clause < best.clause)
          if (better) best = { club: club.name, player: p.name, clause, spare }
        }
      }
      return best
    }, mine)
    test.skip(pick == null, 'nenhuma multa de clube da IA cabe no caixa (estado já consumido em e2e:real)')

    await page.getByRole('navigation').getByRole('link', { name: 'Tabela' }).click()
    await page.getByRole('link', { name: pick!.club }).first().click()
    await expect(page.getByRole('heading', { name: pick!.club })).toBeVisible()
    await expect(page.getByText('Controlado pela IA — responde às propostas na virada do encaixe')).toBeVisible()

    const target = page.getByRole('listitem').filter({ hasText: pick!.player })
    await target.getByRole('button', { name: 'Propor' }).click()
    await expect(page.getByText(/Cláusula de rescisão no/)).toBeVisible()
    await page.getByRole('button', { name: 'Pagar a multa' }).click()
    await expect(page.getByLabel('Valor da proposta (US$)')).toHaveValue(String(pick!.clause / 100))
    await page.getByLabel(/Salário mensal/).fill('1000000')
    await page.getByLabel('Duração').selectOption('2')
    await page.getByRole('button', { name: 'Enviar proposta' }).click()

    if (pick!.spare) {
      await expect(page.getByText(/Multa paga: .* é do seu clube!/)).toBeVisible({ timeout: 10_000 })
      // O jogador saiu do elenco do clube da IA.
      await expect(page.getByRole('listitem').filter({ hasText: pick!.player })).toHaveCount(0)
    } else {
      await expect(page.getByText('O vendedor não pode ficar com menos de 11 jogadores.')).toBeVisible({ timeout: 10_000 })
      await expect(page.getByRole('listitem').filter({ hasText: pick!.player })).toHaveCount(1)
    }
  })
})
