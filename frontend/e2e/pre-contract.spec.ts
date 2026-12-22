import { expect, myClubId, registerRival, test, GENEROUS_CONTRACT } from './helpers'

// Pré-contrato (issue #141). Roda contra MSW (`npm run e2e`) e contra o backend
// Spring (`npm run e2e:real`). O mundo começa em janeiro, com os contratos
// brasileiros terminando em 31/12: aqui se prova a recusa de quem ainda está
// longe dos 180 dias. A assinatura e a mudança de clube pediriam meses de
// encaixes — ficam nos testes de integração do backend.

test('jogador longe do fim do contrato não assina pré-contrato, e a recusa diz a partir de quando', async ({ page }) => {
  const rival = await registerRival(page)
  test.skip(rival === null, 'sem segundo clube na liga')
  const mine = await myClubId(page)

  await page.goto(`/clubs/${rival!.clubId}`)
  await expect(page.getByRole('heading', { level: 1, name: rival!.clubName })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Propor' }).first()).toBeEnabled()
  // Quem decide a elegibilidade é o servidor (`canSignPreContract`): a tela só não oferece.
  await expect(page.getByRole('button', { name: /^Oferecer pré-contrato a/ })).toHaveCount(0)
  await expect(page.getByText('Pode assinar pré-contrato')).toHaveCount(0)

  const answer = await page.evaluate(async ({ mine, currentClubId, contract }) => {
    const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${localStorage.getItem('gf:token')}` }
    const club = (await (await fetch(`/api/clubs/${currentClubId}`, { headers })).json()) as
      { squad: { id: number; contract?: { end: string } }[] }
    const player = club.squad.find((p) => p.contract)!
    const res = await fetch(`/api/clubs/${mine}/pre-contracts`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ currentClubId, playerId: player.id, contract }),
    })
    return { end: player.contract!.end, status: res.status, body: (await res.json()) as { type: string; eligibleFrom?: string } }
  }, { mine, currentClubId: rival!.clubId, contract: GENEROUS_CONTRACT })

  expect(answer.status).toBe(200)
  expect(answer.body.type).toBe('TooEarly')
  const days = (Date.parse(answer.end) - Date.parse(answer.body.eligibleFrom!)) / 86_400_000
  expect(days).toBe(180)
})
