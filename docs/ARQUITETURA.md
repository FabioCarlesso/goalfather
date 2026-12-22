# ⚽ GoalFather — Plano de Arquitetura

> Manager de futebol estilo Elifoot. Backend em **Kotlin + Spring Boot**, frontend em **React + TypeScript** (Vite).
> Projeto pessoal de Fabio Carlesso para estudar Kotlin no backend. Sigla: **GF**.

**Stack escolhida:** Spring Boot + Kotlin · Frontend React/TS mock-first · Single-player agora, multiplayer depois
**Prioridades de aprendizado:** (1) Idiomas Kotlin · (2) Arquitetura limpa/DDD · (3) Engine de simulação · (4) DevOps

> **Frontend:** o plano detalhado vive em [`FRONTEND.md`](FRONTEND.md). Estratégia mock-first com OpenAPI como contrato compartilhado — frontend evolui contra MSW enquanto o backend Kotlin é construído.

---

## 1. Visão geral

GoalFather é um jogo de gerenciamento de futebol onde o usuário acumula os papéis de técnico e presidente de um clube: escala o time, define táticas, compra e vende jogadores, administra finanças e estádio, e disputa um campeonato simulado rodada a rodada.

A arquitetura é desenhada para **começar single-player** (1 técnico vs. IA), mas com as fronteiras de domínio já preparadas para multiplayer (várias pessoas na mesma liga) sem reescrita estrutural — apenas adicionando contexto de identidade/sessão e concorrência.

### Princípio norteador

O coração do sistema é o **domínio de simulação**, e ele deve ser independente de framework. Spring Boot, JPA e REST são detalhes de infraestrutura na borda. Essa separação é exatamente o que torna o projeto bom para estudar arquitetura limpa — e o que permite que a engine seja testada sem subir contexto Spring.

---

## 2. Por que Kotlin brilha neste domínio

Um manager de futebol é um caso de uso quase ideal para exercitar os recursos que diferenciam Kotlin de Java. Abaixo, o mapeamento entre conceito de domínio e idioma da linguagem:

| Conceito do jogo | Recurso Kotlin | Por quê |
|---|---|---|
| Atributos imutáveis de jogador | `data class` + `val` | Igualdade estrutural e `copy()` de graça |
| Eventos de partida (gol, cartão, lesão) | `sealed class` / `sealed interface` | `when` exaustivo sem `else`, modelagem fechada |
| Posições, formações, status | `enum class` com propriedades | Comportamento junto do valor |
| Resultado de operações (compra, escalação) | `sealed class Result` ou `kotlin.Result` | Erros como valores, sem exceptions de controle de fluxo |
| Simulação assíncrona de várias partidas | `coroutines` + `Flow` | Concorrência estruturada, streaming de eventos |
| Configuração de squad / liga | type-safe builders (**DSL**) | Construção legível e validada de cenários |
| Ausência de jogador / valor opcional | null-safety (`?`, `?:`, `?.let`) | Elimina classe inteira de NPEs |
| Cálculos de força/atributo | extension functions | `lineup.teamStrength()` lê como linguagem natural |

> **Nota de transição (vindo de Java/Spring):** você vai reconhecer 80% imediatamente. Os 20% que valem estudo são: `sealed` + `when` exaustivo, coroutines vs. `@Async`/`CompletableFuture`, e DSLs com lambdas-with-receiver. Foque tempo de estudo aí.

---

## 3. Arquitetura em camadas (Clean / Hexagonal)

```
┌─────────────────────────────────────────────────────────────┐
│  ADAPTERS (infra de entrada/saída)                            │
│  ├─ web/        REST controllers, DTOs, WebSocket             │
│  ├─ persistence/  JPA entities, repositórios Spring Data      │
│  └─ config/     Spring beans, segurança, OpenAPI              │
├─────────────────────────────────────────────────────────────┤
│  APPLICATION (casos de uso / orquestração)                    │
│  ├─ services/   PlayMatchUseCase, BuyPlayerUseCase, ...        │
│  └─ ports/      interfaces (ClubRepository, MatchEngine)       │
├─────────────────────────────────────────────────────────────┤
│  DOMAIN (núcleo puro — ZERO Spring, ZERO JPA)                 │
│  ├─ model/      Club, Player, Lineup, Formation, League        │
│  ├─ event/      MatchEvent (sealed), TransferEvent             │
│  ├─ engine/     MatchSimulator, StrengthCalculator             │
│  └─ rules/      regras de negócio puras e testáveis            │
└─────────────────────────────────────────────────────────────┘
```

**Regra de dependência:** as setas apontam sempre para dentro. `domain` não conhece `application`; `application` não conhece `adapters`. A inversão acontece via *ports* (interfaces declaradas em `application`, implementadas em `adapters`).

### Estrutura de pacotes sugerida

```
com.carlesso.goalfather
├── domain
│   ├── model         // Club, Player, Lineup, Formation, Stadium, League, Standing
│   ├── event         // sealed MatchEvent, sealed TransferResult
│   ├── engine        // MatchSimulator, StrengthCalculator (puro)
│   └── rules         // TransferRules, LineupRules
├── application
│   ├── port
│   │   ├── in         // PlayMatchUseCase, ManageSquadUseCase (interfaces)
│   │   └── out        // ClubRepository, LeagueRepository (interfaces)
│   └── service        // implementações dos use cases
├── adapter
│   ├── in.web         // controllers, DTO, mappers, WebSocket handlers
│   └── out.persistence // *Entity (JPA), *JpaRepository, *PersistenceAdapter
└── config             // SpringConfig, SecurityConfig, OpenApiConfig
```

---

## 4. Modelo de domínio (Kotlin)

Esboço das principais classes. Tudo imutável por padrão; mutações produzem novas instâncias via `copy()`.

```kotlin
// ---- Value types ----
enum class Position(val abbr: String) { GK("GL"), CB("ZG"), MF("MC"), FW("AT") }

enum class Formation(val slots: List<Position>) {
    F_4_4_2(listOf(GK, CB, CB, CB, CB, MF, MF, MF, MF, FW, FW)),
    F_4_3_3(listOf(GK, CB, CB, CB, CB, MF, MF, MF, FW, FW, FW)),
    F_3_5_2(listOf(GK, CB, CB, CB, MF, MF, MF, MF, MF, FW, FW));
}

@JvmInline
value class PlayerId(val value: Long)          // value class: zero overhead

// Dinheiro (issue #122): centavos de DÓLAR, com operadores (`a + b`, `a * 3`)
// e `Comparable` (`..`, `coerceAtLeast`). Pode ser negativo (saldo, déficit);
// "caixa ≥ 0" é invariante do Club. No JSON sai como inteiro cru.
@JvmInline
value class Money(val cents: Long) : Comparable<Money>
val Int.cents: Money get() = Money(toLong())   // literal → Money: `500_000_00.cents`

// ---- Entities ----
// Disponibilidade como soma de tipos: a duração da lesão só existe DENTRO
// de Injured, então "lesionado sem duração" é irrepresentável (issue #54).
sealed interface Availability {
    data object Available : Availability
    data class Injured(val roundsOut: Int) : Availability
}

data class Player(
    val id: PlayerId,
    val name: String,
    val position: Position,
    val overall: Int,
    val pace: Int, val shooting: Int, val passing: Int, val defending: Int,
    val stamina: Int = 100,
    val salary: Int,
    val age: Int,
    val goals: Int = 0,
    val availability: Availability = Availability.Available,
) {
    val isStar: Boolean get() = overall >= 82
    val injured: Boolean get() = availability is Availability.Injured
}

// Postura da partida (issue #56). Os modificadores são PROPRIEDADES do valor
// do enum: `attackMod` escala a chance de gol do próprio time, `defenseMod` a
// do adversário. Sem `when` espalhado pela engine — o comportamento mora junto
// do valor, e uma postura nova não obriga a caçar branches pelo código.
enum class Posture(val attackMod: Double, val defenseMod: Double) {
    DEFENSIVE(0.82, 0.88), BALANCED(1.0, 1.0), OFFENSIVE(1.20, 1.12)
}

data class Tactics(val posture: Posture = Posture.BALANCED)

data class Lineup(
    val players: List<Player>,
    val formation: Formation,
    val tactics: Tactics = Tactics(),   // decisão da partida, salva com a escalação
) {
    init { require(players.size <= 11) { "Escalação não pode ter mais que 11 jogadores" } }
    val isComplete: Boolean get() = players.size == 11
}

data class Club(
    val id: Long,
    val name: String,
    val cash: Long,
    val stadiumCapacity: Int,
    val squad: List<Player>,
    val ownerId: UserId? = null,   // null = controlado pela IA (preparado p/ multiplayer)
)
```

### Eventos de partida como `sealed` (o destaque Kotlin)

```kotlin
sealed interface MatchEvent {
    val minute: Int

    data class KickOff(override val minute: Int = 0) : MatchEvent
    data class Goal(override val minute: Int, val scorer: PlayerId, val home: Boolean) : MatchEvent
    data class Miss(override val minute: Int, val player: PlayerId, val home: Boolean) : MatchEvent
    data class Card(override val minute: Int, val player: PlayerId, val red: Boolean, val home: Boolean) : MatchEvent
    data class Injury(override val minute: Int, val player: PlayerId) : MatchEvent
    data class Save(override val minute: Int, val goalkeeperId: PlayerId?, val home: Boolean) : MatchEvent
    data class FullTime(
        override val minute: Int = 90,
        val homeGoals: Int,
        val awayGoals: Int,
        val stats: MatchStats,      // sumário derivado dos próprios eventos (issue #57)
    ) : MatchEvent
}

// consumo com when exaustivo — sem else, o compilador garante cobertura
fun describe(e: MatchEvent): String = when (e) {
    is MatchEvent.KickOff  -> "⚡ Bola rolando!"
    is MatchEvent.Goal     -> "⚽ GOL no minuto ${e.minute}!"
    is MatchEvent.Miss     -> "💨 Chute para fora"
    is MatchEvent.Card     -> if (e.red) "🟥 Vermelho!" else "🟨 Amarelo"
    is MatchEvent.Injury   -> "🚑 Lesão no minuto ${e.minute}"
    is MatchEvent.Save     -> "🧤 Defesa difícil"
    is MatchEvent.FullTime -> "🏁 Fim: ${e.homeGoals} × ${e.awayGoals}"
}
```

> **O valor prático do `sealed` apareceu na issue #57:** ao entrar a variante
> `Miss`, TODO `when` exaustivo do projeto parou de compilar de uma vez —
> engine, agregação de estatísticas e `PlayRoundService`. Nenhum ponto de
> consumo ficou para trás em silêncio, que é exatamente o que um `else`
> genérico (ou um `switch` com `default`) teria escondido.

### Resultados de operação sem exceptions

```kotlin
sealed interface TransferResult {
    data class Success(val club: Club, val player: Player) : TransferResult
    data object InsufficientFunds : TransferResult
    data object SquadFull : TransferResult
}
```

---

## 5. Engine de simulação

A engine é uma função pura: recebe duas escalações + uma semente de aleatoriedade e devolve um fluxo de eventos. Nada de I/O, nada de Spring — 100% testável com `runTest`.

```kotlin
class MatchSimulator(private val rng: Random = Random.Default) {

    fun simulate(home: Lineup, away: Lineup): Flow<MatchEvent> = flow {
        emit(MatchEvent.KickOff())
        var hg = 0; var ag = 0
        val homeStr = home.teamStrength()    // extension function
        val awayStr = away.teamStrength()

        for (minute in 1..90) {
            if (rng.nextDouble() < CHANCE_RATE) {
                val event = resolveChance(minute, homeStr, awayStr, home, away)
                if (event is MatchEvent.Goal) { if (event.home) hg++ else ag++ }
                emit(event)
            }
            if (minute == 45) emit(/* meio-tempo */ MatchEvent.Save(45))
            delay(STREAM_DELAY) // p/ streaming em tempo real via WebSocket; remova em testes
        }
        emit(MatchEvent.FullTime(homeGoals = hg, awayGoals = ag))
    }

    companion object {
        const val CHANCE_RATE = 0.12
        val STREAM_DELAY = 280.milliseconds
    }
}

// extension function — lê como domínio
fun Lineup.teamStrength(): Double =
    if (players.isEmpty()) 60.0 else players.sumOf { it.overall } / players.size.toDouble()
```

> **Conceitos exercitados aqui:** `Flow` (cold stream), coroutines (`delay`, `suspend`), extension functions, `companion object`, e injeção de `Random` para testes determinísticos (passe uma seed fixa).

**Tática entra como modificador, não como novo caminho de código (issue #56).** As constantes de probabilidade viraram uma BASE que cada partida escala:

```kotlin
// Peso de gol de um lado = quanto ELE ataca × quanto o adversário DEIXA atacar.
// É o produto que faz a postura do rival pesar: atacar contra um time fechado
// rende menos que contra um time aberto.
val homeGoalWeight = setup.home.attackFactor() * setup.away.defenseFactor()
val awayGoalWeight = setup.away.attackFactor() * setup.home.defenseFactor()

val goalP = (P_GOAL * (homeGoalWeight + awayGoalWeight) / 2).coerceIn(0.0, P_GOAL + P_SAVE)
val saveP = P_GOAL + P_SAVE - goalP   // o que sai do gol vira defesa, não some

// extension functions compondo postura + formação, cada uma com seus mods
fun Lineup.attackFactor(): Double = tactics.posture.attackMod * formation.attackMod
fun Lineup.defenseFactor(): Double = tactics.posture.defenseMod * formation.defenseMod
```

**Quem finaliza é sorteado por peso de posição (issue #57).** Antes, o autor do
gol saía de um sorteio uniforme sobre o elenco — o goleiro marcava tanto quanto
o centroavante. O peso é uma propriedade do próprio enum, então a regra fica em
um lugar só e o teste consegue verificar a distribuição:

```kotlin
enum class Position(val abbr: String, val scoringWeight: Double) {
    GK("GL", 0.0), CB("ZG", 1.0), MF("MC", 3.0), FW("AT", 6.0)
}

// roleta ponderada — consome UM nextDouble(), null quando ninguém pode finalizar
fun List<Player>.drawShooter(rng: Random): Player? { /* domain/rules/ScoringRules.kt */ }
```

**Estatísticas são projeção, não estado.** O `FullTime` carrega `MatchStats`
(finalizações, chutes no gol, defesas e cartões por time), calculado por
`Iterable<MatchEvent>.matchStats()` sobre os eventos que a própria partida
emitiu. Nada é contado em paralelo, então o sumário não tem como divergir do
feed — e a propriedade "recalcular a partir do stream dá o mesmo resultado" é
verificável em teste. Uma defesa conta para os dois lados: defesa de quem pegou,
finalização no gol de quem chutou.

Duas propriedades caem de graça dessa formulação: cartão e lesão mantêm a frequência de sempre (só gol e defesa trocam massa entre si), e o eixo neutro — `BALANCED` em 4-4-2, fatores 1.0 — reproduz byte a byte a engine de antes da tática, o que vira um teste de regressão em `MatchSimulatorTest`.

### DSL para montar cenários de teste/seed

```kotlin
// type-safe builder — lambda-with-receiver
val time = club("Meu Time") {
    cash = 800_000
    stadium = 15_000
    player("Renato Silva")   { position = FW; overall = 88; salary = 55_000 }
    player("Felipe Costa")   { position = MF; overall = 80; salary = 28_000 }
    player("Marcos Figueiredo") { position = GK; overall = 78; salary = 25_000 }
}
```

Implementar essa DSL é um dos exercícios Kotlin mais ricos do projeto (escopo via `@DslMarker`, builders mutáveis que produzem objetos imutáveis).

---

## 6. Camada de aplicação (use cases)

Cada caso de uso é uma classe com responsabilidade única, dependendo apenas de *ports* (interfaces).

```kotlin
interface PlayMatchUseCase {
    suspend fun execute(clubId: Long, round: Int): MatchSummary
}

class PlayMatchService(
    private val clubRepo: ClubRepository,       // port out
    private val leagueRepo: LeagueRepository,    // port out
    private val simulator: MatchSimulator,       // domínio
) : PlayMatchUseCase {

    override suspend fun execute(clubId: Long, round: Int): MatchSummary {
        val club = clubRepo.findById(clubId) ?: error("Clube não encontrado")
        val opponent = leagueRepo.opponentFor(clubId, round)
        val events = simulator.simulate(club.startingLineup(), opponent.lineup()).toList()
        // aplica resultado: gols, stamina, finanças, tabela...
        return MatchSummary.from(events)
    }
}
```

---

## 7. Adapters

### Web (REST + WebSocket)

| Método | Rota | Descrição |
|---|---|---|
| `GET` | `/api/clubs/{id}` | Estado do clube |
| `POST` | `/api/clubs/{id}/lineup` | Salvar escalação e formação |
| ~~`POST`~~ | ~~`/api/clubs/{id}/matches?round=N`~~ | Removido do contrato (issue #82): partidas são jogadas por rodada (`POST /api/league/round/play`) |
| `GET` | `/ws/matches/{id}?speed=` | **WebSocket**: stream de eventos ao vivo (ritmo `SLOW`/`NORMAL`/`FAST`/`INSTANT` — issue #115) |
| `GET` | `/api/market` | Jogadores disponíveis |
| `POST` | `/api/market/buy` | Contratar jogador |
| `POST` | `/api/market/sell` | Vender jogador |
| `POST` | `/api/clubs/{id}/stadium/expand` | Ampliar estádio |
| `POST` | `/api/clubs/{id}/medical` | Departamento médico: recupera stamina e encurta lesões — issue #54 |
| `POST` | `/api/clubs/{id}/training` | Foco de treino da semana (`ATAQUE`/`DEFESA`/`FISICO`/`DESCANSO`) — issue #58 |
| `PUT` | `/api/clubs/{id}/ticket-price` | Preço do ingresso (US$ 2–40, em centavos de USD) — issues #59 e #122 |
| `GET` | `/api/clubs/{id}/board` | Painel da diretoria: meta da temporada, posição e confiança no técnico — issue #62 |
| `GET` | `/api/clubs/{id}/offers` | Propostas recebidas e enviadas pelo clube (só o dono) — issue #63 |
| `POST` | `/api/offers` | Proposta em dinheiro por jogador de outro técnico humano — issue #63 |
| `POST` | `/api/offers/{id}/accept` | Vendedor aceita: transferência atômica, rivais expiram — issue #63 |
| `POST` | `/api/offers/{id}/reject` | Vendedor recusa — issue #63 |
| `POST` | `/api/offers/{id}/withdraw` | Comprador retira — issue #63 |
| `GET` | `/api/league/standings` | Tabela de classificação |
| `GET` | `/api/league/cup?season=` | Chave da copa mata-mata (sem `season` = a mais recente) — issue #61 |
| `GET` | `/api/league/calendar?clubId=` | Encaixe corrente (semana + meio/fim de semana) e próximo jogo do clube com a competição — issue #125 |
| `GET` | `/api/league/round/current` | Jogos do encaixe corrente, de todas as competições — issue #125 |
| `GET` | `/api/league/round/readiness` | Prontidão do encaixe compartilhado (lobby) — issues #20 e #125 |
| `POST` | `/api/league/round/ready` | Técnico sinaliza "estou pronto" — issue #20 |
| `POST` | `/api/league/round/play` | Inicia o encaixe e devolve a `matchday` (409 `ROUND_NOT_READY` se faltar técnico) |
| `GET` | `/ws/slot/{key}?speed=` | **WebSocket**: stream multiplexado do encaixe (`2026-W05-WEEKEND`); antes `/ws/round/{n}` — issue #125 |

> **Velocidade da transmissão (issue #115).** `/ws/slot/{key}` (antes `/ws/round/{n}`) e `/ws/matches/{id}` aceitam `?speed=SLOW|NORMAL|FAST|INSTANT` (160/80/20/0 ms por minuto simulado). Ausente ou inválido → `NORMAL`, sem recusar o handshake. O ritmo é do adapter (`StreamSpeed` + extension `WebSocketSession.streamSpeed()` em `adapter/in/web/ws`), nunca do domínio; a espera é injetável no construtor dos handlers (`pause: suspend (Long) -> Unit`), então os testes conferem o ritmo pedido sem cronometrar. Como o stream é gerado **por conexão** e é determinístico (seed = `matchId`), a velocidade é por cliente e os eventos são idênticos em qualquer ritmo. "Pular para o fim" não tem mensagem cliente → servidor: o frontend abre outra conexão `INSTANT` e só fecha a antiga quando a nova termina — fechar antes deixaria o stream órfão (que segue sem pacing) vencer o claim `finishRound`, e a conexão nova receberia só o replay (`RoundFinished` sem finanças/treino, sem `SeasonFinished`).
>
> **Prontidão também no WebSocket (issue #151).** O gate de prontidão (#20/#45) era imposto só no `POST /round/play`; o WS simulava qualquer encaixe não `Finished`, inclusive `Scheduled` — um cliente que abrisse `/ws/slot/{key}` direto jogava o encaixe sem esperar os outros técnicos. Agora `PlayRoundService.stream` decide por `Round.isReleased` (status ≠ `Scheduled`) antes de simular: `Scheduled` → emite só `RoundEvent.RoundNotStarted` (um `data object`, desfecho como valor) e termina sem efeito nenhum; `InProgress` → simula e disputa o claim `finishRound`; `Finished` → replay. O handler repassa o evento (`{"type":"RoundNotStarted"}`) e fecha com `1000`/`Encaixe nao liberado`, logando em `WARN`. Não há claim novo: `RoundReadinessService.start()` grava `InProgress` antes de responder ao `play`, então o WS que abre depois sempre lê o status certo.

> **Drill-down também (revisão da #152).** O `/ws/matches/{id}` simulava a partida do encaixe corrente mesmo `Scheduled`; como a seed é o `matchId`, isso era uma **prévia do resultado** (trocar a escalação até ver vitória, e só então marcar pronto). O port virou `suspend fun open(matchId): MatchStream` — `sealed` `Live(events: Flow)` / `NotStarted` — e o `MatchWebSocketHandler` traduz `NotStarted` em close `4409` (`Encaixe nao liberado`; faixa 4000–4999 de aplicação, já que o canal só leva `MatchEvent`). A partida passou a ser buscada no encaixe DELA (`Matchday.ofMatchId`: `matchId = serial × MATCH_IDS_PER_MATCHDAY + n`, inverso de `serial` em `Matchday.fromSerial`), não em `findLatest()`: sem isso, o drill-down ficava indisponível no backend real, porque sair da /round deixa a rodada terminar sem pacing e `findLatest()` pula para o encaixe seguinte. **Ressalva:** em encaixe `Finished` o drill-down é uma re-simulação com os elencos de agora e pode divergir do placar gravado se o elenco mudou depois (a mesma ressalva do replay da rodada).

> Limitação conhecida (anterior à #115, ficou mais visível com ela): numa liga com vários técnicos assistindo, só o stream que encerra a rodada leva o `RoundFinished` completo; os outros recebem o replay. Com velocidades diferentes, quem usa `INSTANT`/pula tende a ser esse stream.

DTOs separados das entidades de domínio (mapeamento explícito) — evita vazar o modelo interno na API e desacopla versionamento do contrato REST.

> **Isto foi débito real até a issue #56.** Os controllers devolviam os tipos de domínio direto, e o argumento para aceitar o atalho era que "o frontend gera os tipos do MESMO contrato, então o acoplamento já é implícito". Estava exatamente ao contrário: o frontend seguia o contrato, o backend seguia o domínio, e os dois divergiram em silêncio.
>
> Duas divergências viviam nessa fresta: `Lineup` saía como `{players, formation, tactics:{posture}}` (forma do domínio) onde o contrato dizia `{playerIds, formation, posture}`; e `Player.star`, sendo *computed property*, nunca era serializado — o campo existia no contrato, a UI o lia, e nunca chegava. Nenhuma das duas aparecia no CI, porque o E2E roda contra o MSW, que implementa o **contrato**, não o backend.
>
> Hoje os DTOs de resposta vivem em `adapter/in/web/dto/Responses.kt` (`ClubDto`/`LineupDto`/`PlayerDto`/`MarketEntryDto`/`TransferResultDto`), e `ResponsesTest` compara o **JSON literal** com o que o spec declara. Enums e sealed types do domínio cuja forma JSON já é a do contrato (`Position`, `Formation`, `Posture`, `Availability`) são reusados de propósito — duplicá-los criaria duas fontes de verdade para o mesmo conjunto fechado de valores.
>
> A issue #72 estendeu a fronteira ao **WebSocket**: o `RoundWebSocketHandler` serializa `RoundEventDto` (em `RoundEventDtos.kt`), não o `RoundEvent` de domínio — que embutia `Player` em `retirements` e nos eventos de treino, e por isso perdia `star` no WS enquanto o REST já o emitia. `RoundEventDtosTest` cobre o JSON literal de cada variante. `MatchEvent` (`/ws/matches/{id}`) segue saindo do domínio por decisão consciente: só carrega ids e sua forma já é a do contrato. A issue #96 fechou a porta de volta: `RoundEvent`, `TrainingEvent`/`TrainingReport`, `Retirement` e `BoardReview` deixaram de ser `@Serializable`, então serializar o domínio direto no WS virou erro de compilação em vez de regressão silenciosa.
>
> A issue #97 fechou o último controller: o `LeagueController` devolvia `Standings`, `SeasonRecord`, `ClubCareer`, `Round` e `ReadinessStatus` direto. Hoje todo corpo de sucesso dele passa por um DTO de `LeagueDtos.kt` (onde também passaram a morar `StandingsDto`/`StandingRowDto`, compartilhados com o WS) e sai pelo kotlinx (`okJson`), com `LeagueDtosTest` comparando o JSON literal com o schema. Efeito colateral visível: `GET /round/readiness` e `POST /round/ready` saíam pelo Jackson, que serializa getters, e por isso emitiam `allReady`/`canStart` fora do contrato. Esses campos sumiram do payload (o frontend já não os lia).
>
> A issue #98 trouxe os dois de volta, agora **pelo contrato**: `ReadinessStatus` declara `allReady`/`canStart` como obrigatórios e o `ReadinessStatusDto` os materializa a partir das computed properties do domínio (mesmo padrão do `star` em `PlayerDto`). O frontend deixou de recalcular o gate: `RoundPage` usa `readiness.canStart` e o `ReadinessCard` recebe `allReady` por prop. No MSW a regra vive só em `readinessStatus` (`src/mocks/seed.ts`), que o `playRound` mockado também consulta.
>
> **Lição para o resto do projeto:** um contrato só é fonte de verdade se algo o comparar com as DUAS implementações. Mock que implementa o spec testa o spec, não o backend.

### Persistência

- **Banco:** PostgreSQL
- **ORM:** Spring Data JPA (entidades `@Entity` distintas das `data class` de domínio; `PersistenceAdapter` faz a tradução)
- **Cache:** Caffeine para tabela de classificação e lista de mercado (você já usou no projeto Cartola — mesma abordagem)
- **Migrations:** Flyway

> Padrão recomendado: **não** anote as `data class` de domínio com `@Entity`. Mantê-las puras custa um mapper a mais, mas preserva a regra de dependência e deixa o domínio testável sem JPA no classpath.

### Dados do mundo (anticorruption layer, issue #126)

O mundo do jogo vem de um pack versionado em `data/world/v1/`, lido **como se fosse uma API externa** (um arquivo por "endpoint", com o envelope `{schemaVersion, generatedAt, source, data}`). É o exemplo didático de **anticorruption layer**: o formato externo (DTOs em `adapter/out/worlddata/dto`) nunca entra no domínio. O `PackMapper` traduz para `WorldPack`/`ClubProfile`/`PlayerProfile` (`domain/model/world`), converte o vocabulário da fonte (`DF` → `CB`) e transforma o `require` violado por dado externo em erro como valor (`PackLoadResult.Invalid` com `PackLoadError` sealed). O port `WorldDataProvider` (`suspend`) é a fronteira. Trocar o arquivo por HTTP é outro adapter do mesmo port, que pode reaproveitar o `WorldPackLoader`, porque ele recebe a leitura como função (`suspend (String) -> String?`). O pack só traz fatos reais. Atributos são simulados pelo `AttributeGenerator` (puro, `Random` injetado). Salário, valor e caixa ficam com as regras do jogo. O `ArchitectureBoundaryTest` checa, pelos imports, que `domain/` e `application/` não enxergam adapters. Schema, política de direitos e como trocar o adapter: [`docs/WORLD_DATA.md`](WORLD_DATA.md).

---

## 8. Roadmap em fases

### Fase 1 — Fundação do domínio (sem Spring) ✅
- [x] Setup do projeto Gradle Kotlin DSL (`build.gradle.kts`)
- [x] Modelo de domínio: `Player`, `Club`, `Lineup`, `Formation`, `League`
- [x] `MatchEvent` sealed + `StrengthCalculator`
- [x] `MatchSimulator` com `Random` injetável (passou para parâmetro de chamada)
- [x] Testes unitários com seed fixa (JUnit 5 + `kotlin.test`)
- **Foco de estudo:** data/sealed classes, enums com propriedades, null-safety

### Fase 2 — Casos de uso + persistência ✅
- [x] Ports (in/out) e use cases (`PlayRound`, `BuyPlayer`, `SellPlayer`, `SaveLineup`)
- [x] JPA entities + PersistenceAdapters + Flyway (V1__init.sql)
- [x] Caffeine cache na tabela/mercado — feito na Fase 4 (issue #13)
- **Foco de estudo:** coroutines em use cases, `sealed Result` para erros

### Fase 3 — API REST + frontend (mock-first) ✅
- [x] Definir `contract/openapi.yaml` cobrindo os 9 endpoints (compartilhado com frontend)
- [x] Controllers REST + DTOs de request (responses reusam domínio @Serializable)
- [x] kotlinx.serialization com `@JsonClassDiscriminator("type")` para todos os `sealed` que cruzam o fio (MatchEvent, RoundEventDto, TransferResult, LineupResult)
- [x] WebSocket `/ws/round/{n}` multiplexado para rodada ao vivo (stream de `Flow<RoundEvent>` → cliente) — hoje `/ws/slot/{key}`, por encaixe (issue #125)
- [x] Frontend Vite+TS+MSW consumindo o mesmo contrato (ver [`FRONTEND.md`](FRONTEND.md))
- [x] Swap incremental: cada endpoint pronto desliga seu handler MSW; **E2E Playwright `npm run e2e:real` passa contra o backend Spring**
- **Foco de estudo:** `Flow` → WebSocket, serialização (kotlinx.serialization), contrato OpenAPI bidirecional

#### Fase 3.5 / 3.6 — jogabilidade e polimento ✅
- [x] **3.5.1** Geração automática da próxima rodada (Berger) após `RoundFinished` — joga N rodadas em sequência
- [x] **3.5.2** Estatísticas de jogador persistidas entre partidas (gols, cartões, lesão)
- [x] **3.5.3** H2 file-based (`./data/`) — estado sobrevive a reinícios; testes seguem in-memory
- [x] **3.5.4** Bilheteria do mandante + folha salarial aplicadas ao caixa (`RoundFinance` no `RoundFinished`)
- [x] **3.6.1** UI de ampliação de estádio na Dashboard
- [x] **3.6.2** Tratamento global de erros via toast (react-hot-toast)
- [x] **3.6.3** Nome do jogador no feed da partida (lookup do elenco do usuário)
- [x] **3.6.4** Tela de onboarding/primeiro acesso (`/welcome` + flag localStorage)
- [x] **3.6.5** Drill-down de partidas via WebSocket `/ws/matches/{id}`

### Fase 4 — DSL + polimento single-player ✅
- [x] **4.1** DSL de seed de ligas/clubes (`@DslMarker`) — issue #10
- [x] **4.2** Fim de temporada com campeão + virada automática de temporada — issue #11
- [x] **4.3** Cobertura E2E ampliada (mercado, escalação) — issue #12
- [x] **4.4** Caffeine cache em standings/mercado — issue #13
- [x] **4.6** Múltiplas divisões com promoção/rebaixamento — issue #47
  (clubes têm `division`; fixtures Berger e tabela por divisão; na virada de
  temporada os últimos N da divisão de cima trocam com os primeiros N da de
  baixo — desde a issue #128, um caso das regras de vaga em
  `domain/rules/QualificationRules.kt` (`pyramidRules`). O contrato expõe
  `promotionSpots`/`relegationSpots` por tabela e, desde a #128, a `zone` de
  cada linha, para a UI pintar as zonas sem duplicar a regra.)
- [ ] Mercado dinâmico — *futuro* (habilitado pelas divisões da 4.6)

### Fase 4.5 — DevOps / empacotamento ✅
- [x] **4.5.1** Dockerfile multi-stage do backend — issue #14
- [x] **4.5.2** docker-compose (Postgres + backend + frontend nginx) — issue #15
- [x] **4.5.3** Profile prod PostgreSQL — migrations portáveis + runbook — issue #16
- [x] **4.5.4** GitHub Actions CI (backend + frontend unit + e2e mock) — issue #17

### Fase 5 — Multiplayer (futuro)
- [x] `UserId` / autenticação (Spring Security + JWT) — issues #18/#19
- [x] Liga compartilhada, concorrência de mercado (lock otimista) — issue #21
  (`@Version` em `market_entries`; o `claim` da entrada é o passo decisivo da
  compra, feito ANTES de mexer no clube, então o perdedor da corrida recebe
  `PlayerNotAvailable` sem debitar caixa. Decisão **otimista vs. pessimista**
  abaixo.)
- [x] Sincronização de rodadas entre técnicos humanos — issue #20
  (`round_readiness` + gate "todos prontos → joga"; a simulação não roda 2× sob
  WS concorrentes graças ao claim de rodada da issue #46, abaixo)
- [x] **Escape hatch para técnico ausente** (follow-up #20 → issue #45):
  timeout que libera o início (não inicia sozinho — alguém ainda clica
  "Jogar rodada"; ver issue #86). Assim que o PRIMEIRO técnico sinaliza pronto começa a
  correr `app.round-readiness.timeout` (default 2min); ao expirar, o gate
  `start()` passa de "todos prontos" para "todos prontos OU timeout", e a
  rodada joga com os ausentes usando a última escalação salva
  (`club.startingLineup()`, sem "escalar por eles"). Tempo entra via `Clock`
  injetável — testável sem `sleep`. `ReadinessStatus` ganhou
  `secondsRemaining`/`timedOut` para o countdown na UI. (Expulsão permanente /
  bot persistente segue fora de escopo.)
- [x] **Atomicidade multi-instância** (follow-up #20 → issue #46): os `Mutex`
  in-JVM de readiness/finish saíram. `RoundEntity` ganhou `@Version` (migração
  V6) e a `LeagueRepository` expõe duas transições atômicas — `startRound`
  (`Scheduled → InProgress`) e `finishRound` (`→ Finished`, gravando os
  placares). Ambas rodam no bean **não-suspend** `RoundTransition`, e a
  `OptimisticLockingFailureException` do commit perdedor vira `false` no adapter
  (contado na métrica `goalfather.round.claim.conflicts`). `finishRound` é o
  **ponto de serialização** do encerramento: só quem recebe `true` aplica caixa,
  estatísticas, tabela e próxima rodada; o perdedor faz apenas replay dos
  eventos. Vale entre JVMs, então 2+ réplicas contra o mesmo Postgres não dobram
  efeitos. O guard de `finishRound` compara **status E `season`**: a PK de
  `rounds` é só `number`, e a virada de temporada reescreve a rodada 1, então um
  claim atrasado da temporada anterior é rejeitado (senão sobrescreveria a
  temporada nova). *Desde a issue #125 a PK é o encaixe (ano ISO + semana +
  slot), que não se repete entre temporadas, e o guard voltou a ser só status.*
  - *Simulação em dobro (consciente):* cada conexão WS simula a rodada inteira,
    logo 2 nós/2 abas simulam em paralelo. A seed é `Random(matchId)`
    (determinística), então os eventos coincidem e **só os efeitos** são
    serializados pelo claim. Diverge apenas num replay tardio, após lesões
    mudarem `startingLineup()` — cosmético, não corrompe dados.
  - *Leitura suja (janela curta):* enquanto o vencedor grava os efeitos
    (`persistRoundEffects` faz 1 `save` por clube, cada um em sua transação,
    ~dezenas de ms; centenas na virada de temporada), um leitor concorrente vê a
    tabela sem os pontos desta rodada. Uma reconexão posterior já traz a
    definitiva. Fechar de vez exigiria efeitos + claim na MESMA transação — hoje
    inviável com os ports `suspend` por agregado.
  - *Durabilidade — resíduo em aberto:* a ordem é claim (marca `Finished`) →
    efeitos, ou seja *at-most-once* (nunca dobra; podia dobrar antes). O bloco de
    efeitos roda em `withContext(NonCancellable)`, e o `RoundWebSocketHandler`
    não cancela o stream quando o cliente sai: com a aba fechada a qualquer
    momento, a rodada termina no servidor sem pacing (antes ficava `InProgress`
    até alguém reconectar, e o cancelamento ainda era logado como `ERROR`). O que **não** está
    coberto é um **crash de processo** entre o claim e o fim dos efeitos: deixaria
    a rodada `Finished` com efeitos parciais e sem sucessora, e todo stream
    seguinte cairia no replay (a liga travaria). Recuperação (rodada `Finished`
    sem sucessora → reconciliar) fica como follow-up.
- [x] **Lock otimista no save de clube** (issue #89): o `save` recarregava a
  `ClubEntity` e copiava o domínio por cima, então o `@Version` comparava contra
  a versão recém-lida, não contra a que o use case leu — *lost update*
  silencioso (ex.: ampliar estádio × virada da rodada creditando bilheteria).
  Agora `Club.version` (um `Long` puro, sem JPA) viaja da leitura até o `save`,
  e o port devolve `ClubSaveResult` (`Saved` | `Conflict`). Detalhes na decisão
  "lock otimista do clube" abaixo.
- [x] **Transferências diretas entre técnicos** (proposta e aceite) — issue #63
  (a primeira mecânica social: o técnico A oferece dinheiro por um jogador do
  elenco do técnico B, e B aceita ou recusa. Sem contraoferta na v1.)

  **Máquina de estados como `sealed`.** O agregado novo `TransferOffer` carrega
  um `OfferStatus` `sealed` — `Pending`, `Accepted`, `Rejected`, `Withdrawn` e
  `Expired(reason)` —, e as transições (`accept()`, `reject()`, `withdraw()`,
  `expire()`, `afterRound()`) são funções puras com `when` exaustivo: só
  `Pending` tem saída, e transição a partir de estado terminal devolve `null`.
  O motivo da expiração (`DEADLINE` ou `PLAYER_TRANSFERRED`) só existe DENTRO de
  `Expired`. O prazo é um contador de rodadas (`roundsLeft`, 3 por padrão), e
  não "rodada de vencimento": o número da rodada recomeça a cada temporada.

  **Regras puras** em `domain/rules/TransferOfferRules.kt`: `offerBlocker`
  (valor mínimo, jogador no elenco do vendedor, vendedor humano — regra que a
  #140 tirou, ver 9.6 —, caixa do comprador, elenco cheio) e
  `squadViolationAfterSale` — o vendedor não fica
  com menos de 11 nem entrega o último goleiro. Rodam na criação (feedback
  imediato) e de novo no aceite, que é a checagem que vale.

  **Erros como valor em dois níveis.** `OfferResult` tem uma sub-hierarquia
  `sealed interface Rejection` com os erros de NEGÓCIO (vão no 200, contrato
  `TransferOfferResult`), separada de `NotOwner`/`ClubNotFound`/`OfferNotFound`
  (403/404). O controller faz `when` com `is Rejection` e segue exaustivo.

  **Aceite atômico.** `TransferOfferRepository.completeTransfer` grava vendedor
  e comprador (sob o compare-and-set de versão da issue #89), marca a proposta
  como aceita e expira as rivais pelo mesmo jogador — numa transação só, no bean
  não-suspend `TransferOfferTransaction`; falha vira `setRollbackOnly` + valor.
  Os clubes são travados **em ordem crescente de id e antes das propostas**:
  dois aceites pelo mesmo jogador disputam primeiro a linha do vendedor (o
  segundo perde com `Conflict`, relê e encontra a própria proposta expirada →
  `OfferExpired`), e A vendendo para B enquanto B vende para A não fazem
  deadlock. Toda gravação de proposta é `UPDATE ... WHERE status = 'PENDING'`:
  como os outros estados são terminais, o status já é a versão — sem
  `@Version` na tabela (migration V14). `TransferOfferConcurrencyIntegrationTest`
  cobre as duas corridas contra o H2.

  **Rodada.** O aceite é bloqueado com a rodada `InProgress` (`RoundInProgress`)
  — guarda de leitura; a consistência sob a corrida rodada × aceite continua
  vindo do lock otimista dos clubes. O `PlayRoundService` anda o prazo das
  pendentes uma vez por rodada encerrada, depois do claim da #46.

  **UI.** Painel "Propostas" na Dashboard (aceitar/recusar/retirar), badge no
  menu e página `/clubs/{id}` com o elenco do rival, a partir da Tabela.
  Notificação por polling (15s); WebSocket fica para a v2, junto de contraoferta,
  troca de jogadores e empréstimos.

  **Ajustes da revisão do PR #94.** O prazo das propostas passou para DEPOIS
  do agendamento da próxima rodada: é efeito secundário, e uma falha nele antes
  de `scheduleRound` deixaria a rodada `Finished` sem sucessora (o travamento
  de liga da #46). A varredura também expira (`PLAYER_TRANSFERRED`) a proposta
  cujo jogador já saiu do elenco do vendedor — vendido ao mercado ou aposentado
  —, regra pura em `TransferOffer.advance`; o aceite que encontra o jogador fora
  faz o mesmo na hora, em vez de deixar um "Aceitar" fadado a falhar. Proposta
  barrada por regra que pode mudar (caixa, elenco mínimo) segue pendente. A
  lista do clube traz TODAS as pendentes + as 50 resolvidas mais recentes
  (antes um `Top50` único escondia pendente antiga atrás do histórico). Uma
  pendente por comprador × jogador (`OfferAlreadyPending`), checagem de leitura
  — duas criações simultâneas ainda passam, sem corromper nada. Métrica
  `goalfather.transfer.offers{action,result}`.

  **Troca de técnico (2ª revisão do PR #94).** A proposta é do técnico, não do
  clube: quando a diretoria demite alguém (#62), as pendentes em que o clube
  dele é comprador OU vendedor expiram por `MANAGER_LEFT`, logo após o
  `release`, na mesma virada. Assim o clube (agora da IA) não paga a proposta do
  demitido e quem o reivindicar depois não herda negociação alheia. Como rede de
  segurança — a expiração não está na transação do `release` —, `offerBlocker`
  também exige comprador humano (`BuyerNotHuman`), além do vendedor.
- **Foco de estudo:** coroutines + concorrência, transações otimistas

### Fase 6 — Profundidade de gestão
- [x] **6.1** Fadiga, lesões com duração e departamento médico — issue #54
  (regra pura em `domain/rules/FitnessRules.kt`: titulares perdem 10–25 de
  stamina por rodada com piso em 40, reservas recuperam 12, e a `stamina`
  passa a escalar o `overall` efetivo abaixo de 70 — é o que dá sentido a
  rodar o elenco. A lesão deixou de ser um booleano eterno: virou o `sealed
  interface Availability` com `Injured(roundsOut)`, decrementado a cada
  rodada, e `SaveLineupService` recusa escalar lesionado com
  `LineupResult.InjuredPlayers`. `POST /api/clubs/{id}/medical` cobra
  R$ 30.000 e devolve +30 de stamina / −1 rodada de lesão, com caixa
  insuficiente modelado como valor (`MedicalResult.InsufficientFunds`), não
  exception. Migration V8 troca a coluna `injured` por `injured_for_rounds`.)
- [x] **6.2** Evolução e regressão de atributos por idade — issue #55
  (regra pura em `domain/rules/AgingRules.kt`, aplicada na virada de temporada
  dentro de `startNextSeasonClubs`: todo jogador ganha um ano, e a faixa etária
  da idade NOVA decide o sorteio — jovem até 23 (`-1..3`), auge de 24 a 29
  (`-1..1`), veterano dos 30 em diante (`-3..1`). O delta move `overall` e os
  quatro atributos juntos. Veterano de 36+ com `overall < 70` se aposenta e sai
  do elenco, liberando a folha; aos 41 a aposentadoria é compulsória — é ela que
  protege o invariante `age in 15..50` do `Player` de uma carreira infinita. A
  seed é `agingSeed(temporada, clube)`, com o mesmo empacotamento disjunto de
  `fitnessSeed` mais um salt, para que temporada 7 e rodada 7 não sorteiem a
  mesma sequência. **Reposição pela base:** quem se aposenta era substituído 1:1
  por um garoto de 17–19 anos na mesma posição, 8–18 pontos de `overall` abaixo
  do veterano — sem isso o elenco só encolhe e o clube da IA, que não compra
  ninguém, chegaria a zero jogador em poucas temporadas. *Desde a #139 a
  reposição 1:1 deu lugar à entrada anual de 2 a 4 garotos por clube (ver
  9.5).* O id do garoto sai de `youthPlayerId(clube, temporada, vaga)`,
  determinístico e numa faixa disjunta da do seed. As aposentadorias viajam no
  `RoundEvent.SeasonFinished` (`retirements`), então a UI conta a notícia. Quem
  está no mercado também envelhece — com seed própria — e sai da lista ao se
  aposentar; o aposentado é APAGADO do banco pelo novo port `PlayerRepository`,
  em vez de virar linha órfã com `club_id = null`.)
- [x] **6.3** Instruções táticas afetando a engine — issue #56
  (nova `Posture` — `DEFENSIVE`/`BALANCED`/`OFFENSIVE` — em
  `domain/model/Tactics.kt`, com os multiplicadores como propriedades do enum.
  `attackMod` escala a chance de gol do PRÓPRIO time, `defenseMod` a do
  adversário: ofensiva sobe as duas (jogo aberto faz e toma gol), defensiva
  baixa as duas cedendo menos do que deixa de criar — é esse desequilíbrio, e
  não o valor absoluto, que torna "fechar o time" racional contra adversário
  mais forte. A `Formation` ganhou os mesmos dois modificadores, com peso
  menor: a formação inclina, a postura decide. O `MatchSimulator` deriva as
  probabilidades por partida — o peso de gol de cada lado é `ataque dele ×
  defesa do rival`, e o que sai da chance de gol volta para a defesa, então
  cartão e lesão mantêm a frequência de sempre e o eixo neutro
  (EQUILIBRADA + 4-4-2) reproduz EXATAMENTE a engine anterior. Determinismo
  preservado: mesma seed + mesma tática = mesmos eventos.)

  **Por que a tática mora na `Lineup` e não no `Club`.** É a mesma decisão —
  quem joga, em que desenho, com que postura — e sai numa gravação só do
  `SaveLineupService`. Como a escalação já é persistida como JSON na coluna
  `clubs.lineup_json`, a postura viaja junto: nenhuma migração Flyway, e o
  estado fica completo ANTES da rodada começar, que é o que a issue #46 exige
  para réplicas simularem com os mesmos inputs. Escalação gravada antes da
  tática existir desserializa no default (`BALANCED`), sem backfill —
  coberto por `LineupSerializationTest`. O clube da IA, que nunca escala,
  cai no mesmo default.
- [x] **6.4** Engine mais rica e fiel ao protótipo — issue #57
  (artilheiro ponderado por `Position.scoringWeight` — FW 6, MF 3, CB 1, GK 0 —
  sorteado em `domain/rules/ScoringRules.kt`; novo evento `Miss` (chute para
  fora) e `Save` identificando o goleiro que defendeu; `Card` ganhou `home`
  para as estatísticas separarem os times; e o `FullTime` passou a carregar
  `MatchStats`, projeção dos próprios eventos via `Iterable<MatchEvent>.matchStats()`.
  A fatia de probabilidade do `Miss` saiu da do `Save` — cartão e lesão
  mantiveram a frequência de sempre. **Seeds antigas produzem partidas
  diferentes**: o sorteio ponderado consome o RNG de outra forma; nenhum teste
  dependia de placares fixos, só de propriedades, então o ajuste foi só de
  expectativas de posição/autoria.)
- [x] **6.5** Treino semanal com foco escolhido pelo técnico — issue #58
  (regra pura em `domain/rules/TrainingRules.kt`, aplicada na virada da rodada
  dentro de `persistRoundEffects`: o técnico escolhe um foco por semana —
  `ATAQUE`, `DEFESA`, `FISICO` ou `DESCANSO` — e o `enum class TrainingFocus`
  carrega os efeitos como propriedades do valor, no mesmo idioma de `Posture` e
  `AgeBand`. Foco técnico dá a cada jogador APTO uma chance de +1 no atributo
  correspondente — 25% para quem está na faixa `YOUNG`, 12% no auge, 5% no
  veterano, via a *extension property* `AgeBand.trainingUpgradeChance`, que
  reusa a faixa etária da issue #55 sem acoplar o enum dela a constantes de
  treino. O ganho move o atributo E o `overall`, porque é o `overall` que a
  engine lê: um +1 só no `shooting` seria decorativo, e o critério da issue é
  que o efeito chegue à partida SEM mexer na engine. Quem está lesionado não
  treina — a semana dele é de recuperação —, e o contador de lesão continua
  sendo movido só por `applyRoundFitness`, para a rodada não descontar duas
  vezes.

  **Calibragem, nas duas pontas** (a segunda saiu da review do PR #74): a
  recuperação de todo foco fica no intervalo `1..9` — `DESCANSO` devolve 8,
  `FISICO` 6, `ATAQUE`/`DEFESA` 3. No teto, nada alcança o desgaste MÍNIMO de
  um titular (`STARTER_STAMINA_LOSS.first`, 10): se uma semana de descanso
  zerasse o cansaço de quem jogou, a issue #54 deixaria de existir junto com o
  sentido de rodar o elenco e de pagar o departamento médico. No piso, nada
  recupera ZERO — com 0 (como os focos técnicos nasceram) o titular ficava
  preso exatamente em `STAMINA_MATCH_FLOOR` rodada após rodada enquanto todo
  clube da IA, sempre em `DESCANSO`, se estabilizava em 48: escolher `ATAQUE`
  significava jogar ~17% mais fraco em `effectiveOverall` pelo resto da
  temporada, o que é autossabotagem e não trade-off. `TrainingRulesTest` guarda
  o intervalo, não os números.

  O foco é estado do **clube** (migration V9, coluna `training_focus`), não da
  `Lineup`: vale ENTRE rodadas e para o elenco inteiro, enquanto a escalação é
  a decisão da partida. Fica valendo até o técnico trocar; quem nunca escolheu
  — e todo clube da IA — treina em `DESCANSO`. O treino roda DEPOIS do
  desgaste da rodada (a semana sucede a partida) e dentro do bloco que só o
  vencedor do claim da issue #46 executa, então é aplicado exatamente uma vez
  por rodada: o replay de uma rodada já encerrada não treina de novo. O
  extrato (`TrainingReport` com os `TrainingEvent` de quem evoluiu e de quem
  se machucou) viaja no `RoundEvent.RoundFinished`, como as finanças.
- [x] **6.6** Preço de ingresso definido pelo técnico, com demanda elástica — issue #59
  (a bilheteria era passiva: `FinanceRules` fixava o ingresso em R$ 50 e a
  ocupação dependia só da força do mandante. Agora o técnico define o preço
  — faixa `TICKET_PRICE_RANGE`, R$ 10 a R$ 200 — e a ocupação passa a ser
  `ocupação-base(força) × fator(preço / preço justo)`, com teto em 100%:
  o estádio não estica. O preço justo NÃO é constante: vai de R$ 40 (time
  fraco) a R$ 60 (time forte), então evoluir o elenco aumenta o que a torcida
  aceita pagar — sem isso o ingresso ótimo seria o mesmo número para todo
  mundo e a decisão viraria algo a decorar uma vez.)

  **Por que a cauda é hiperbólica.** Acima do justo o fator é
  `1 / (1 + k·(r−1)²)` com `k = 0.5`, e não um decaimento linear. Linear
  chegaria a ZERO dentro da faixa praticável, e dali para cima uma faixa
  inteira de preços renderia exatamente R$ 0 — receita plana onde deveria
  haver escolha. Com a hipérbole sempre sobra a torcida fiel, e a receita
  `público × preço` tem máximo único em `r = √(1 + 1/k) ≈ 1.73` vezes o preço
  justo (~R$ 69 para o time mais fraco, ~R$ 104 para o mais forte). Abaixo do
  justo o fator é linear e sobe até 1.5 — quem já lota no preço justo não
  ganha nada baratear, e é o teto de 100% que faz a receita voltar a subir
  depois de um certo desconto. `FinanceRulesTest` varre a faixa inteira e
  guarda as duas propriedades — monotonicidade (preço maior nunca aumenta
  ocupação) e máximo interior —, não os números.

  O preço é estado do **clube** (migration V10, coluna `ticket_price_cents`,
  default = os R$ 50 de antes para não mexer em save existente), como o foco
  de treino da 6.5. Fora da faixa, o comando devolve
  `TicketPriceResult.PriceOutOfRange` — VALOR, não exception: o técnico
  digitando um número fora do permitido é entrada normal de usuário, não um
  acidente. Por isso também não há `require` de faixa no `Club`: faixa é
  regra de balanceamento, não invariante estrutural do agregado, e um
  `require` derrubaria a leitura de uma linha antiga se a faixa fosse
  reapertada depois (o mapper acomoda com `coerceIn`). O endpoint é `PUT`
  `/api/clubs/{id}/ticket-price`, e não `POST` como os comandos vizinhos,
  porque é substituição idempotente de um ajuste — mandar o mesmo preço duas
  vezes deixa o mundo igual. `RoundFinance` passou a carregar `ticketPrice` e
  `attendance` além da receita: com o preço sob controle do técnico, só o
  total não diz se a rodada rendeu por estádio cheio ou por ingresso caro.
  **A engine de partida não mudou** — bilheteria é regra financeira de rodada,
  aplicada em `computeFinances`.
- [x] **6.7** Histórico de carreira do técnico e da liga — issue #60
  (a virada de temporada declarava um campeão e apagava tudo: tabela zerada,
  `goals` de cada jogador resetado, nenhuma memória. Agora ela grava antes um
  `SeasonRecord` — campeão, artilheiro da liga e a classificação final de
  todas as divisões, com o aproveitamento de cada clube —, montado pela regra
  pura `seasonRecordOf` em `domain/rules/SeasonHistoryRules.kt` e servido por
  `GET /api/league/history`, `/history/{season}` e `/history/club/{clubId}`.)

  **A ordem é a regra.** O snapshot é a PRIMEIRA coisa que `startNextSeason`
  faz, antes de `startNextSeasonClubs` zerar `goals`/`yellowCards`: montar o
  record depois daria um artilheiro sempre nulo. Os clubes passaram a ser
  lidos UMA vez no início da virada e atravessam as duas etapas — a leitura
  acontece depois de `persistRoundEffects`, então o caixa e os gols da última
  rodada já estão no estado que a história registra. `PlayRoundServiceTest`
  cobre a ordem plantando um artilheiro e exigindo que ele apareça no record
  *e* que o elenco salvo saia zerado. O artilheiro sai da liga inteira de
  graça: `persistRoundEffects` sempre acumulou `goals` para TODOS os clubes,
  IA incluída — era o gap que a issue pedia para verificar.

  **Append-only, no tipo e na tabela.** `SeasonRecord` é o único agregado do
  domínio que nunca sofre `copy()` — é história. O port
  `SeasonHistoryRepository` reflete isso: só tem `append`, sem `save` nem
  `delete`. A migration V11 dá PK a `season`, então duas réplicas disputando
  a virada (issue #46) não gravam dois campeões: o `existsById` resolve o
  retardatário comum e a colisão de PK resolve a corrida real, já que
  `existsById` + gravação não é atômico. Na prática o claim da rodada já
  garante uma execução só; a unicidade é a rede de segurança.

  **Duas armadilhas que a rede de segurança tinha (achado da review do PR
  #76).** A primeira: o `save` do Spring Data escolhe entre `persist` e
  `merge` pelo `isNew()`, e o default olha para o id — `season` é atribuído
  por nós e nunca é nulo, então a entidade parecia sempre existente e todo
  `save` virava `merge` (SELECT + UPDATE). O resultado é que a PK JAMAIS era
  violada: a segunda gravação sobrescrevia a primeira em silêncio e o `catch`
  de `DataIntegrityViolationException` era código morto — exatamente o oposto
  de append-only. Por isso `SeasonHistoryEntity` implementa `Persistable` com
  `isNew() = true`, o que é honesto para um agregado cuja única escrita é a de
  criação. A segunda: o `saveAndFlush` em vez de `save`, para o INSERT sair
  DENTRO do `try` e não no commit, onde a violação subiria como erro em vez
  de virar `false`. `SeasonHistoryIntegrationTest` guarda a primeira indo
  direto ao JPA (o caminho que duas réplicas tomam quando ambas passam pelo
  `existsById`) e exigindo a exceção; `SeasonHistoryPersistenceAdapterTest`
  guarda a tradução dela em `false`.

  **Por que `SeasonStanding` embrulha `StandingRow` em vez de repetir seus
  campos.** Copiar as dez colunas criaria dois lugares para consertar quando
  o critério de pontuação mudar. O que a história ACRESCENTA é a divisão (a
  linha sozinha não diz em que tier aquele 1º lugar valeu) e o
  `pointsPercentage` — gravado, não derivado na leitura, justamente porque é
  história: se a liga passar a dar 2 pontos por vitória, as temporadas antigas
  continuam contando a verdade da época delas.

  **`ClubCareer` é projeção, não agregado.** Temporadas disputadas, títulos e
  melhor campanha saem de `careerOf(clubId, records)` a cada leitura, em vez
  de um contador persistido que pode divergir do histórico que resume. O
  critério de "melhor" mora no backend (divisão pesa mais que posição, que
  pesa mais que pontos) para o frontend não reimplementá-lo. Clube sem
  temporada encerrada devolve 404 — quem nunca terminou um campeonato não tem
  carreira, e isso é diferente de uma carreira zerada.
- [x] **6.8** Copa mata-mata paralela ao campeonato — issue #61
  (copa da liga com os mesmos clubes, em jogo único. O sorteio é a regra pura
  `drawCup` em `domain/rules/CupRules.kt`, com `Random(cupDrawSeed(temporada))`:
  os clubes entram numa chave com a menor potência de 2 que os comporta, e as
  vagas que sobram viram folgas — 12 clubes dão oitavas com 4 folgas. As folgas
  ocupam primeiro os confrontos de índice par, porque os vencedores de `2k` e
  `2k+1` se cruzam na fase seguinte: assim quem folga estreia contra quem venceu
  um jogo, em vez de duas folgas se encontrarem. Não há novo sorteio por fase — o
  caminho até a final sai inteiro do sorteio inicial, como numa copa de verdade.
  O agregado é `Cup` → `CupStage` (fase) → `CupTie`, e o `CupTie` é `sealed`:
  `Bye` não tem adversário nem placar, `Fixture` tem; "folga com placar" é
  irrepresentável, a mesma lição de `Availability`. O `TieResult` recusa no
  `init` um empate sem pênaltis — invariante estrutural do mata-mata, não regra
  de balanceamento.)

  **Pênaltis na engine.** `MatchSetup` ganhou `knockout`; em jogo de copa
  empatado no minuto 90 a engine chama `penaltyShootout` (`PenaltyRules.kt`) com
  o MESMO `Random` da partida e emite `MatchEvent.PenaltyShootout` antes do
  `FullTime` (que segue sendo o último evento e segue com o placar dos 90'). Como
  a disputa consome o RNG depois do tempo normal, um jogo de copa é byte a byte o
  mesmo jogo de liga até o apito — e mesma seed dá a mesma disputa, inclusive no
  drill-down `/ws/matches/{id}` e no replay. Série de 5 alternada, encerrada
  quando um lado não alcança o outro, depois morte súbita; a conversão usa o
  `effectiveOverall` de batedor e goleiro, então a fadiga de um calendário
  apertado (issue #54) também erra pênalti.

  **Calendário: data × rodada de liga.** A copa não ganhou um fluxo próprio: a
  `Round` virou uma DATA do calendário, com `stage: RoundStage` — `sealed`
  `League(matchday)` / `Cup(phase)`. É o mesmo `Round.number` de sempre (PK,
  rota do WS, chave da prontidão), então prontidão (#20), escape hatch (#45) e o
  claim `finishRound` (#46) valem para a copa sem uma linha nova — o ponto de
  atenção multiplayer da issue. A sequência sai da regra pura `seasonCalendar`:
  a fase `i` entra logo depois da rodada de liga `⌊i·L/(C+1)⌋`, o que dá "a cada
  3 rodadas, 1 fase" com 15 rodadas e 4 fases, e uma fase depois de cada uma das
  4 primeiras rodadas no seed de 5. A data 1 é sempre de liga e a final cai antes
  da última rodada, então o campeão da copa chega à virada. O calendário NÃO é
  persistido: é recalculado dos clubes e da copa a cada fim de data. Sem copa ele
  é só a liga e `matchday == number`, exatamente o comportamento anterior — é
  também o que acontece com um save de antes da issue, que só ganha copa na
  próxima virada (migration V12: tabela `cups` + `rounds.stage_json`, nulo lido
  como liga). Os pontos que dependiam de "rodada" passaram por um `when` sobre o
  `sealed`: a tabela ignora data de copa e conta pela `matchday`; o Berger gira
  pela `matchday` e o `matchId` usa a data; a folha (`isSalaryDate`) segue as
  rodadas de liga, então a cadência de salário da temporada não mudou.

  **Premiação e virada.** Quem vence um confronto leva `KnockoutPhase.prizeCents`
  da fase (folga não premia). O prêmio entra no `RoundFinance.cupPrize` e no caixa
  pela mesma conta da bilheteria (`RoundFinance.cashDelta()` em `FinanceRules`),
  dentro do bloco que só o vencedor do claim executa — reaplicar a rodada não
  premia duas vezes. Na virada, o campeão da copa vai para o `SeasonFinished`
  (`cupChampion`) e para o `SeasonRecord` da issue #60, a carreira ganha
  `cupTitles`, e a copa da temporada nova é sorteada com os clubes já nas
  divisões novas. Liga com menos de 4 clubes não tem copa (`canHoldCup`).

  **Copa do Brasil (issue #131).** O motor deixou o enum `KnockoutPhase` (32→final,
  jogo único, folgas) pelo formato `Knockout` do pack: `drawCup(season,
  competition, seeded, rng)` distribui os entrantes por força (da última fase
  para a primeira, cada fase tira do topo da lista os seus `newEntrants` — no
  MVP os 24 mais fortes entram na 5ª fase e os 16 restantes jogam a 4ª), sorteia
  só a abertura e fixa uma `drawSeed` para os sorteios das fases seguintes, que
  acontecem quando a anterior fecha (vencedores + entrantes dela). `CupTie` é
  `Single` (jogo único) ou `TwoLegged` (placar de cada perna + pênaltis da
  volta, validados pelo `TwoLeggedTieResult`). `RoundStage.Cup(stageName, leg)`
  carrega a perna como `sealed CupLeg` — `Single`, `First`, `Second(firstLeg)` —
  e a engine pergunta no minuto 90 `MatchSetup.decidesOnPenalties(h, a)`, que os
  serviços preenchem com `match::decidesOnPenalties`: jogo único empatado sim,
  ida nunca, volta só com o agregado empatado (sem gol fora, como a CBF).
  `Cup.calendarRounds` soma uma perna por encaixe (10 no formato do MVP, 69
  jogos). Prêmio por ordem da fase (`cupPhasePrize`): final US$ 1 mi, semifinal
  US$ 400 mil e metade a cada fase anterior, com piso de US$ 10 mil — a
  campanha do campeão (~US$ 1,75 mi) fica em ~1,3× o caixa de um grande, a
  mesma proporção do jogo antes da #131 (revisão da PR #154).

  **Achado de infraestrutura.** `ResponseEntity<Any>` faz o Spring procurar o
  serializer do kotlinx pelo tipo DECLARADO (`Object`), não achar, e cair no
  Jackson — que ignora `@JsonClassDiscriminator`. Para tipos planos passava
  despercebido; para o `RoundStage` e o `CupTie` o `"type"` sumiria e o `oneOf`
  do contrato ficaria impossível de desambiguar. `/round/current` e `/cup`
  passaram a serializar com o `Json` do kotlinx explicitamente (`Json.okJson`,
  com `reified`), e `LeagueCupMvcTest` trava o discriminador no JSON cru. A
  review do PR #78 achou o mesmo buraco, ANTERIOR à copa, nos outros corpos com
  `sealed`: o `ClubDto` (o `availability` de cada jogador saía `{}`, então a UI
  via todo lesionado como apto) e o `TransferResultDto` de compra/venda (sem
  `type`, a UI não reconhecia o `Success`). Todos os corpos de sucesso com
  `sealed` passaram por `okJson`; `SealedPayloadMvcTest` cobre clube, comando
  que devolve o clube e venda. Para um `sealed` no topo o `reified` importa: o
  tipo inferido é a interface, então sai o serializer polimórfico, que escreve
  o `type`.

  **Rodada corrente depois da virada (achado da mesma review, anterior à
  copa).** `findLatest` ordenava só por `number`, mas a PK de `rounds` é só
  `number` e a virada reescreve apenas a linha 1: as datas 2..N da temporada
  encerrada continuam na tabela, `Finished`, e a maior delas virava a "atual"
  — `/round/current` mostrava a rodada velha e `/round/play` respondia 409,
  travando a liga depois da 1ª temporada contra o backend real (o E2E roda no
  MSW, que guarda a rodada em memória). Agora a ordenação é `season DESC,
  number DESC`; `CurrentRoundIntegrationTest` reproduz a virada contra o H2.
- [x] **6.9** Metas da diretoria: objetivo de temporada, bônus e demissão — issue #62
  (o jogo não tinha condição de derrota. Agora, no início de cada temporada, a
  diretoria fixa uma meta de posição para cada clube — regra pura
  `boardExpectations` em `domain/rules/BoardRules.kt`, determinística dada a
  composição da liga: cada clube é ranqueado pela força do ELENCO
  (`squadRating`, soma dos 11 melhores ÷ 11, sem fadiga nem escalação) contra
  os da própria divisão. Os ~15% mais fortes (3 numa liga de 20, 1 numa de 6)
  miram o título, a metade de cima mira a metade de cima e o resto, o meio da
  tabela. `BoardObjective` carrega o bônus como propriedade do valor, no idioma
  de `TrainingFocus`.)

  **Confiança por rodada.** Cada rodada de LIGA move a confiança (0..100) pela
  distância posição × meta, dentro da MESMA gravação por clube dos demais
  efeitos (`persistRoundEffects`) — por isso a tabela da rodada passou a ser
  calculada antes dos efeitos. Sobe devagar e cai rápido, com teto por rodada
  para uma rodada só não decidir a temporada. Data de copa não mexe na tabela
  e, pelo mesmo `when` sobre o `sealed` `RoundStage`, não mexe na confiança.
  Só as divisões que JOGARAM a data são avaliadas: com divisões de tamanhos
  diferentes, a menor folga no fim do calendário, e reavaliar a tabela parada
  dela empurraria a confiança (até a demissão) sem jogo. Quem assume um clube
  no meio da temporada (claim) herda a meta, mas a confiança volta ao valor
  inicial: o técnico novo não responde pelo que veio antes dele.

  **Veredito como valor.** Na virada, `BoardVerdict` é `sealed`: `TargetMet`
  (bônus do objetivo no caixa, como delta), `TargetMissed` (fica, sem bônus)
  ou `Fired` — meta perdida com a confiança em `FIRING_CONFIDENCE` ou abaixo.
  Usar a confiança, e não só a posição final, separa "afundou a temporada
  inteira" de "tropeçou na última rodada com a diretoria satisfeita". O
  balanço de todos os clubes viaja no `SeasonFinished` (`boardReviews`), e a
  meta da temporada nova é fixada DEPOIS do envelhecimento e da troca de
  divisão.

  **Demissão = claim ao contrário.** `ClubClaimRepository.release` devolve o
  clube ao pool da IA e tira o clube do usuário na MESMA transação, registrando
  a `Dismissal` (migration V13: colunas `board_*` em `clubs` e
  `users.dismissal_json`). O UPDATE do clube é condicional ao DONO e incrementa
  a versão, então não disputa lock com ninguém e invalida um `save` baseado na
  leitura antiga. A `Dismissal` só é gravada se o usuário ainda aponta para o
  clube (`BoardReview.toDismissal()` monta o registro no domínio). Clube da IA
  "demitido" não tem efeito. Na v1 isso é o game over: o `AuthUser` passa a
  carregar `dismissal` — a `RoundPage` rebusca `/me` sozinha quando chega o
  `Fired` do próprio clube —, a UI mostra a tela de demissão com o histórico do
  clube (#60) e o técnico recomeça escolhendo outro clube — o claim apaga a
  demissão. No multiplayer, o mesmo `release` já
  devolve o clube do humano demitido à IA.

  **Saves anteriores à issue.** Clube sem meta (colunas nulas) recebe a meta na
  boot (`DataInitializer.backfillBoards`, pela mesma regra e uma vez só); a
  primeira rodada e o `GET /api/clubs/{id}/board` ainda derivam a meta como rede
  de segurança, se o backfill perder uma corrida de lock. Liga nova já nasce com
  as metas no seed (`DataInitializer`). O `BoardStatus` traz `onTarget` pronto,
  para a UI não recomparar posições. A engine
  de partida não mudou.
- [ ] Mercado dinâmico / variação de preços — *futuro*

##### Por que `AgingOutcome` e não `Player?`

A issue sugeria `fun Player.ageOneSeason(rng: Random): Player?`, com `null` para
o aposentado. Funciona, mas o `null` só diz "sumiu": não distingue quem evoluiu
de quem regrediu, e obriga cada caller a recalcular a diferença de `overall`
para contar a história. O `sealed interface AgingOutcome`
(`Evolved`/`Steady`/`Regressed`/`Retired`) devolve o desfecho **já
interpretado**, o `when` que separa quem fica de quem sai é exaustivo sem
`else`, e um desfecho novo (empréstimo, promoção da base) vira erro de compilação
em cada ponto de uso em vez de um `null` mal tratado. Mesma lição de
`Availability` na 6.1: quando o domínio tem N desfechos, o tipo diz quais são.

##### Por que a base repõe o aposentado (e por que as idades do seed foram espalhadas)

A primeira versão deixava o elenco apenas encolher. Simulando a regra sobre um
elenco da IA — 11 jogadores, **todos com 25 anos**, como o seed criava —, o
resultado era brusco: como a idade era uniforme, os onze cruzavam a barreira dos
36 na MESMA virada e o clube ia de 11 jogadores a zero por volta da temporada
11 (com `strength` 60; até os de 80 zeravam na 16ª). O jogo não quebrava — o
`MatchSimulator` ignora elenco vazio —, mas a liga perdia sentido, e o técnico
humano travava antes disso: com menos de 11 jogadores, `SaveLineupService`
devolve `IncompleteLineup` para sempre.

Duas correções, ambas baratas:

1. **Promoção da base 1:1** na própria virada — o elenco nunca encolhe, e a
   renovação vira parte do jogo (o garoto entra pior, mas na faixa que mais
   evolui);
2. **Idades espalhadas no seed** da IA (21–32 em vez de 25 para todos), o que
   troca a aposentadoria em bloco por uma ou duas saídas por temporada.

O teste `vinte temporadas seguidas nao esvaziam o elenco` (e o gêmeo no mock) é
a regressão disso.

*Follow-up:* a IA não compra nem vende — a base repunha o número, não a
qualidade, então um elenco de IA tendia a se estabilizar num nível mais baixo
ao longo de muitas temporadas. A #139 trocou a reposição 1:1 pela base anual
gerada pelo potencial e pôs um teste de 10 temporadas sobre o nível de cada
liga (9.5); comprar e vender ativamente segue com a IA ativa (#143).

##### Por que `Availability` e não `injuredForRounds: Int`

O par `injured: Boolean` + duração admitiria estados sem sentido —
`injured = false` com 3 rodadas de afastamento. Um `Int` sozinho resolve isso,
mas ainda deixa o "0 = apto" como convenção implícita que todo caller precisa
lembrar. Com o `sealed interface`, a duração só é representável **dentro** de
`Injured`, o `when` sobre as variantes é exaustivo sem `else`, e o compilador
avisa em cada ponto de uso quando uma variante nova aparecer (ex.: suspensão
por cartão). É o exercício de "torne estados inválidos irrepresentáveis" que a
issue pedia. O `Int` continua existindo — mas só na coluna do banco, onde não
há soma de tipos, reconstruído no `PlayerMapper`.

##### Nota: escalação salva vs. estado do jogador

`Club.lineup` é persistido como um `Lineup` serializado, ou seja, uma **foto**
dos jogadores no momento em que o técnico escalou. Essa foto envelhece a cada
rodada. Antes da issue #54 isso era só cosmético (gols/cartões desatualizados
no JSON); com fadiga e lesão passou a ser bug de regra. Por isso
`Club.startingLineup()` **revalida a escalação salva no apito inicial**, em
duas frentes:

1. **Reidrata os titulares pelo id a partir do `squad`**, única fonte de verdade
   do estado do jogador — sem isso o time entraria em campo com a stamina do dia
   da escalação e a fadiga nunca chegaria à força do time.
2. **Descarta lesionados e completa com reservas aptos.** `SaveLineupService`
   recusa *salvar* escalação com lesionado, mas quem se machuca DEPOIS seguiria
   titular na rodada seguinte — o guard de salvamento não alcança a escalação já
   persistida. Sem reservas aptos o time entra desfalcado, com menos de 11, que
   é o resultado correto para um elenco dizimado.

A substituição é simples e determinística (ordem do elenco), não uma
auto-escalação inteligente, e não tenta casar posição — validação posicional
segue fora do domínio, como no `SaveLineupService`.

#### Decisão: lock otimista vs. pessimista no mercado (issue #21)

Dois compradores podem disputar o mesmo jogador. Escolhemos **lock otimista**
(`@Version`), mesma estratégia do claim de clube (#19):

- **Otimista (escolhido):** nenhuma trava no banco no caminho feliz; o conflito
  só "custa" quando há corrida real (raro). O `DELETE ... WHERE player_id = ?
  AND version = ?` afeta 0 linhas para o segundo a commitar → `OptimisticLock...`,
  traduzido em `PlayerNotAvailable` no `MarketPersistenceAdapter`. **Mais
  escalável** (sem locks segurados), idiomático em JPA e coerente com o resto do
  projeto.
- **Pessimista (alternativa):** `SELECT ... FOR UPDATE`
  (`@Lock(PESSIMISTIC_WRITE)`) serializa os compradores no banco. **Mais simples**
  de raciocinar (sem retry/tradução de exceção), mas segura locks e não escala
  bem sob contenção alta. Preterido.

A unidade transacional vive num bean **não-suspend** (`MarketClaimTransaction`),
porque `@Transactional` sobre função `suspend` é frágil — o `withContext` troca
de thread e a transação é thread-bound (vide nota no claim de clube).

#### Decisão: lock otimista do clube — versão lida + compare-and-set (issue #89)

Todo comando sobre o clube é um *read-modify-write* em duas transações (o
`findById` do use case e, depois, o `save`). Para o lock proteger alguma coisa,
o `save` precisa comparar com a versão **da leitura do use case**:

- **`Club.version`** é dado puro do agregado (regra de ouro: nada de `@Version`
  no domínio). O mapper a sobe da `ClubEntity` e cada `copy()` a carrega até o
  `save`.
- **Compare-and-set explícito** na `ClubSaveTransaction` (bean não-suspend, como
  os claims): `UPDATE clubs SET version = version + 1 WHERE id = ? AND version = ?`.
  Zero linhas = alguém gravou depois da leitura → `ClubSaveResult.Conflict`, sem
  gravar clube nem elenco. Por que não só o `@Version`: o Hibernate só incrementa
  a versão quando a LINHA do clube muda, e o desgaste/treino da rodada mexe só no
  elenco — duas escritas assim não se enxergariam. O UPDATE também segura o lock
  de linha até o commit, então duas gravações sobrepostas se serializam ali.
  `@Version` continua como rede de segurança; qualquer `ConcurrencyFailureException`
  vira o mesmo `Conflict` no adapter — nenhum controller vê exception de lock.
- **Quem reaplica e quem devolve conflito:**
  - *Ajuste de uma coluna* (preço do ingresso, foco de treino): nem passa pelo
    read-modify-write. `updateTicketPrice`/`updateTrainingFocus` são UPDATEs
    atômicos só daquela coluna, que também sobem a versão. **Nunca conflitam**,
    não pisam nas outras colunas, e uma escrita concorrente baseada em leitura
    anterior (ampliar, comprar) ainda recebe `Conflict`. Na revisão do PR #92,
    a versão com retry ainda devolvia 409 em ~4% das requisições sob 4
    escritores contínuos no mesmo clube.
  - *Escalação*: substitui o ajuste, mas é validada contra o elenco (lesões,
    vendas). Usa retry automático (`retryOnConflict`, até 4 tentativas com
    backoff exponencial + *jitter*, para o perdedor não recolidir na hora com o
    mesmo escritor): relê, **revalida** e reaplica.
  - *Efeito acumulado sobre o caixa* (ampliar estádio, departamento médico,
    compra, venda): devolve `Conflict` → 409 `CLUB_WRITE_CONFLICT` (ou a
    variante `Conflict` do `TransferResult` no mercado). O técnico decidiu com o
    caixa que viu; reaplicar em silêncio decidiria por ele. Na compra, o
    jogador já saiu do mercado no claim (#21), então o conflito o **devolve ao
    mercado** (compensação); na venda o clube é gravado antes do anúncio, então
    basta não anunciar.
  - *Virada da rodada*: não tem a quem devolver 409. `saveReapplying` relê o
    clube e recalcula os efeitos (caixa como **delta**, elenco pelos RNGs
    semeados por rodada + clube, logo determinístico), até 5 tentativas com o
    mesmo backoff.
    Esgotar é contenção patológica — único caso que vira exception.
- **Pessimista (preterido):** `SELECT ... FOR UPDATE` serializaria tudo, mas a
  leitura do use case acontece numa transação anterior à do `save`, então o
  lock teria de atravessar o use case inteiro (ports `suspend` por agregado) —
  e mexer no fluxo da rodada (#46), fora do escopo.

### Fase 8 — Mundo do jogo (épico #148)

- [x] **8.1** Economia em dólar com `Money` no domínio — issue #122
  Todo dinheiro do domínio virou `@JvmInline value class Money(val cents: Long)`
  (`domain/model/Money.kt`), em **centavos de USD**: caixa, salário, preço de
  mercado, proposta, ingresso, bilheteria, prêmios e bônus. O compilador agora
  recusa somar caixa com id ou capacidade, e o custo em runtime é zero (a JVM
  vê o `long`). `operator fun plus/minus/times` e `Comparable` dão a sintaxe
  natural (`cash - price`, `MIN..MAX`, `coerceAtLeast(Money.ZERO)`); a extension
  property `Int.cents`/`Long.cents` lê literais (`500_000_00.cents`). Constantes
  monetárias deixaram de ser `const val` (só primitivos podem) e viraram `val`.
  **Fronteiras:** JSON sai inteiro cru via `MoneySerializer` (contrato sem
  mudança de forma); DTOs, entidades JPA e a DSL de seed continuam em `Long`
  de centavos e convertem na borda. **Rebalanceamento:** todos os valores
  foram divididos pela taxa fixa de referência R$ 5 = US$ 1 (ingresso padrão
  US$ 10, faixa US$ 2–40, assento US$ 20, departamento médico US$ 6.000), o que
  preserva todas as proporções; a migration `V15__money_usd.sql` aplica a mesma
  divisão a saves existentes (o histórico em JSON das rodadas fica como estava).
  No frontend, `formatMoney` (`src/domain/formatters.ts`) é o único ponto que
  formata dinheiro (`Intl` com `currency: 'USD'`), e a engine de mock foi
  reescalada junto.

- [x] **Formatos de competição como `sealed`** — issue #124

  `domain/model/Competition.kt` descreve uma competição por **dados**:
  `Competition(id, name, format, tiebreakers)`, com `CompetitionFormat`
  `sealed` em quatro variantes — `RoundRobin(legs)`, `Knockout(stages)` (cada
  `KnockoutStage` diz quantos clubes joga, se é jogo único ou ida e volta e
  quantos **entram** nela, como a Série A na 5ª fase da Copa do Brasil),
  `GroupsThenKnockout` e `SwissLeague`. Os `init` recusam formatos impossíveis
  (a conta de vencedores + entrantes tem que fechar fase a fase até a final).

  **Geradores puros** em `domain/rules/CompetitionScheduling.kt`: Berger com
  turno e returno espelhado e folga para nº ímpar; sorteio de mata-mata e de
  grupos por potes com `Random` injetado; fase suíça por **grafo circulante**
  (cada clube enfrenta os vizinhos a distâncias `d` cujo ciclo tem comprimento
  par, o que dá por construção 8 adversários distintos, 4 em casa, e rodadas
  em que todos jogam uma vez). `TwoLeggedTieResult` torna irrepresentável o
  confronto sem classificado: agregado empatado exige pênaltis (cobrados na
  volta), e não existe gol fora de casa.

  **Desempate configurável** em `domain/rules/TiebreakRules.kt` (`rankTable`):
  critérios absolutos consecutivos viram um `Comparator` composto
  (`thenComparing`); confronto direto e sorteio dependem de quem está empatado
  e são aplicados por refinamento recursivo — o confronto direto entre três
  clubes é um mini-campeonato só entre eles.

  **Corte deliberado (fica para a #125):** o `PlayRoundService` e a
  persistência ainda falam `Round`/`Cup`. O modelo novo já roda **por baixo**:
  `generateRound` pareia com `roundRobinMatchday`, `applyRoundToStandings`
  ordena com `rankTable` (critérios `LEAGUE_COMPETITION_TIEBREAKERS`, os mesmos
  de antes) e `cupFormat(n)` descreve como `Knockout` a chave que `drawCup`
  sorteia (folgas = entrantes da 2ª fase). O seed gera exatamente os mesmos
  jogos e a mesma tabela. O mando dentro de um turno segue a regra antiga do
  Berger; alternar o mando é trabalho do agendador da #125. Potes e "sem dois
  clubes do mesmo país" na fase suíça e nos grupos ficam para a #132/#145.

- [x] **País, confederação e nacionalidade** — issue #123
  `Country(code, name, confederation, isoAlpha2)` com `CountryCode` como
  `value class`: o código é o **trigrama FIFA** (`BRA`, `ENG`, `GER`), não o ISO
  alfa-3, porque Inglaterra, Escócia e Gales são seleções distintas sem código
  ISO próprio. `Club.country` e `Player.nationality` nunca são nulos;
  `Player.secondNationality` é opcional e só conta para a regra de estrangeiro
  (`Player.isForeignIn`/`isForeignAt`, extension functions puras em
  `domain/rules/NationalityRules.kt`). **Catálogo interino:** a lista de países
  é dado e vai para o pack do mundo (#126); até lá vive em `Countries` no
  domínio, com CONMEBOL e as cinco grandes ligas da UEFA. O default dos campos
  é o Brasil, só para o seed e os testes anteriores à issue. No banco vai só o
  código (V16, backfill `BRA`); o mapper resolve no catálogo e um código
  desconhecido cai no default, como o `trainingFocus`. A bandeira (emoji) é
  montada no adapter web (`CountryDto.flag`), então a UI só exibe.

- [x] **Suspensão por cartões e limite de estrangeiros** — issue #130
  `Player.suspensions: List<Suspension(competitionId, matchesLeft)>` e
  `Player.pendingYellows: Map<CompetitionId, Int>`: a contagem é **por
  competição**, e "suspenso por zero jogos" não é representável (mesmo idioma
  do `Availability`). A regra é dado da competição: `Competition.discipline`
  (`DisciplineRules`: amarelos para suspender, jogos por vermelho, se zera no
  mata-mata) e `Competition.foreignPlayerLimit: Int?` (`null` = sem limite),
  ambos com default. Funções puras em `domain/rules/SuspensionRules.kt`:
  `Player.afterMatchIn` (suspenso cumpre um jogo; expulsão — vermelho ou 2º
  amarelo — dá o gancho da regra e absorve os amarelos do jogo; o 3º amarelo
  vira 1 jogo e zera), `Club.startingLineupIn(competição)` (sem os suspensos
  dela e dentro do limite de estrangeiros — a escalação automática da IA
  também) e `Round.competitionByClub()`. O `PlayRoundService` só escolhe a
  competição de cada partida. Salvar escalação acima do limite da liga do clube
  devolve `LineupResult.TooManyForeignPlayers` → 400 `TOO_MANY_FOREIGN_PLAYERS`;
  suspenso **não** é recusado ao salvar (a escalação serve a todas as
  competições — quem o tira é o apito inicial). Persistência: coluna
  `players.discipline_json` (V18, `null` = ficha limpa), com um registro próprio
  do mapper. A virada de temporada limpa a ficha. **Limite:** 9 estrangeiros
  relacionados por jogo no Brasileirão 2026 (CBF; redução aprovada em set/2026
  para 8 em 2027 até 5 em 2030) — o jogo não tem banco, então vale para os 11.
  **Interino:** as regras das competições do mundo atual vivem em
  `SeasonCompetitions.disciplineOf`/`foreignPlayerLimitOf` até o pack (#131);
  `enteringKnockoutOf` (zerar amarelos no mata-mata) ainda não tem chamador,
  porque nenhuma competição atual tem fase de grupos.

- [x] **Provedor de dados do mundo** — issue #126
  Port `WorldDataProvider` com o adapter `FileWorldDataProvider`, que lê o pack
  `data/world/v1/` (property `app.world-data.path`) e o traduz por uma camada
  anticorrupção. A validação devolve `PackLoadResult` como valor: versão de
  schema desconhecida, referência a clube inexistente, elenco sem goleiro,
  país desconhecido, entre outros. O `AttributeGenerator` gera os atributos
  simulados a partir da força da liga, da reputação, da posição e da idade.
  O seed do jogo passou a usar o pack na #131 (abaixo).
  Detalhes em [`docs/WORLD_DATA.md`](WORLD_DATA.md) e na seção 7.

- [x] **Calendário semanal com dois encaixes e temporadas por país** — issue #125

  **Modelo de tempo** (`domain/model/Matchday.kt`, `CompetitionSeason.kt`), só
  `java.time` — JDK, não framework:

  | Tipo | O que é |
  |---|---|
  | `GameWeek(year, week)` | Semana ISO-8601. `year` é o ano **baseado em semana** (`IsoFields.WEEK_BASED_YEAR`): 01/01/2027 é a W53 de 2026. |
  | `Slot { MIDWEEK, WEEKEND }` | Os dois encaixes da semana: quarta e domingo. A ordem das constantes é a ordem no tempo. |
  | `Matchday(week, slot)` | A "data" de jogo. `key` (`2026-W05-WEEKEND`) é a identidade que cruza a API, a prontidão e o WebSocket; `serial` (2 por semana desde 1970) alimenta seeds e `matchId`. |
  | `CompetitionSeason(competition, year, start, end, pausesOnFifaWindows)` | Uma edição de uma competição no tempo. `SeasonSpan` dá a janela por confederação: ano civil (CONMEBOL) ou agosto–maio (UEFA, `2026/27`). `preferredSlot` sai do formato: liga no fim de semana, copa/continental no meio. |
  | `FifaWindow` | Tipo compartilhado com a #126. As datas vivem **interinas** em `interimFifaWindows(year)` (março, junho, set/out de 16 dias, novembro — padrão FIFA 2026–2030) até o pack (#131). A reserva é por semana inteira (`FifaWindow.touches(week)`). |

  **Agendador** (`domain/rules/MatchdayScheduler.kt`, puro): cada competição
  chega como lista de RODADAS, cada uma com os clubes que ela ocupa — na liga,
  os do Berger daquela rodada; no mata-mata ainda não sorteado, todos os que
  podem estar vivos (reserva pessimista: é ela que garante que o sorteio da fase
  seguinte cabe no encaixe). `scheduleSeasons` espalha as rodadas pela janela
  (a rodada `i` de `R` mira a semana `i·W/R`), prefere o encaixe do formato,
  pula as semanas FIFA de quem pausa, preserva a ordem e **nunca** põe um clube
  em dois jogos no mesmo encaixe (teste de propriedade com 20 mundos gerados).
  Uma "folga" garante que as rodadas restantes ainda cabem — senão uma liga de
  38 rodadas em 36 semanas pegaria só domingos e sobraria sem encaixe. Não
  caber é `ScheduleResult.NoRoomLeft`, valor e não exception. `Schedule.endingAt`
  diz quais competições terminam num encaixe e `Schedule.rollOver` agenda a
  edição seguinte de UMA competição por cima do que as outras ainda têm a jogar
  — a europeia vira em maio e a brasileira em dezembro, cada uma sozinha.

  **Encaixe no jogo** (`domain/rules/SeasonCalendar.kt`): `seasonPlan` monta a
  temporada do mundo atual — uma liga por divisão (ano civil, **sem** pausa FIFA,
  como o Brasileirão) e a copa (fevereiro–novembro, com pausa) — e `roundAt`
  transforma um encaixe nos jogos. O plano é função pura dos clubes e da copa,
  então não é persistido: o `PlayRoundService` o recalcula a cada encaixe
  encerrado e salta direto ao **próximo encaixe com jogo** (semana sem jogo no
  mundo não tem o que simular). Sem próximo encaixe, a temporada vira.
  `Round` ficou com o nome, mas virou "os jogos de UM encaixe": `stage` e
  competição passaram para cada `RoundMatch`, porque liga e copa podem dividir
  o encaixe — pênaltis, tabela, folha, diretoria e chave da copa decidem por
  partida.

  **Contagens que eram "por rodada":** lesão conta **jogos do clube**
  (`applyRoundFitness(clubPlayed)` só anda a lesão de quem jogou; quem folgou
  descansa o elenco), o prazo das propostas virou `slotsLeft` (encaixes
  jogados), a folha segue as rodadas de liga do clube e a diretoria só se mexe
  com rodada de liga. Prontidão multiplayer, claim `finishRound` e WebSocket
  (`/ws/slot/{key}`) são por encaixe.

  **Persistência:** a V17 recria `rounds` e `round_readiness` com PK
  `(iso_year, iso_week, slot)` — o encaixe nunca se repete, então o guard por
  `season` do `finishRound` (que existia porque a PK era só o número da rodada)
  saiu. `slot` gravado como texto: `MIDWEEK` < `WEEKEND` em ordem alfabética, que
  é a do tempo. Sem migrar dados (número de rodada não diz a semana): um banco
  com save em andamento sobe sem encaixe e o `DataInitializer` reinicia a
  temporada corrente no calendário novo.

  **Cortes deliberados:** o mundo atual tem um país só, então a virada que o
  `PlayRoundService` aplica é a da temporada inteira (história, envelhecimento,
  diretoria) quando as competições do Brasil acabam; a virada por competição
  está no agendador e entra no serviço com o mundo do MVP (#131). Suspensões
  por cartão ainda não existem (#130); convocações nas datas FIFA são da #134 —
  aqui só se reserva o tempo. O mando dentro do turno segue o Berger antigo.

- [x] **Simulação rápida para partidas sem técnico humano** — issue #129

  Um encaixe do mundo tem 50–60 jogos, e só os de clube com dono precisam do
  minuto a minuto. O `MatchdaySimulator` (`application/service`) separa o
  encaixe por `simulationModeOf(home, away)`: técnico humano em qualquer lado →
  `MatchSimulator` completo, transmitido inteiro; jogo só da IA →
  `QuickMatchSimulator` (`domain/engine`), em paralelo com
  `coroutineScope { map { async(Dispatchers.Default) { } }.awaitAll() }`.

  | | Completa | Rápida |
  |---|---|---|
  | Saída | `Flow<MatchEvent>` (~30 eventos) | `QuickMatchResult`: placar, destaques (`Goal`/`Card`/`Injury`), pênaltis, `MatchStats` |
  | Sorteio de minutos | 90 Bernoullis (`EVENT_RATE`) | geométrica por inversão — só os ~11 minutos com lance |
  | No WS da rodada | feed inteiro | só pênaltis + `FullTime` (minuto 90) |
  | Drill-down (`/ws/matches/{id}`) | re-roda a completa | `KickOff` + destaques + `FullTime` da rápida |

  **Mesma distribuição, outro consumo do RNG.** A rápida usa as mesmas fatias
  de probabilidade (`MatchOdds`, a conta força × tática que as duas engines compartilham), o
  mesmo `drawShooter`, `drawInjuryDuration` e `penaltyShootout`. Mesma seed não
  dá o mesmo jogo que a completa, mas dá sempre o mesmo jogo rápido — e a seed
  continua sendo o `matchId`, criada dentro da tarefa de cada jogo, então o
  paralelismo não muda resultado. O `QuickMatchSimulatorTest` compara 10 mil
  jogos de cada engine (tolerância documentada no teste: 0,10 gol/jogo e 3 p.p.
  de vitória do mandante, ~4 erros-padrão; medido 3,46 × 3,51 gols e 44,2 % ×
  43,7 %). 60 jogos rápidos em paralelo: ~9 ms pela métrica, na máquina de dev
  carregada). Os efeitos da rodada leem a
  "súmula" de cada jogo (`SimulatedMatch.sheet`) — o mesmo código para as duas
  engines. A engine completa não foi alterada.

  **Métrica:** `goalfather.matchday.quick.simulation` (wall time do lote rápido,
  uma amostra por encaixe); `goalfather.round.simulation` segue cobrindo o
  encaixe inteiro. **Gravação em lote:** o `ClubSaveTransaction` sincroniza o
  elenco com `saveAll` (antes, um `findById` + `save` por jogador) e o Hibernate
  agrupa os UPDATEs (`hibernate.jdbc.batch_size: 50`, `order_updates`).

  **Cortes:** a gravação continua sendo uma transação por clube (o port
  `ClubRepository` não ganhou `saveAll`, que mexeria em todos os mocks dos
  testes de serviço); o modo é decidido pela posse NA HORA, então o drill-down
  de um jogo antigo de um clube assumido depois roda a completa — mesma ressalva
  do elenco alterado depois do jogo.

- [x] **Vagas, acesso, rebaixamento e playoff** — issue #128

  `sealed interface QualificationRule` (`domain/model/QualificationRule.kt`):
  `TopN(from, n, to, entryStage)`, `Champion(from, to, entryStage)`,
  `Relegation(from, bottomN, to)`, `Promotion(from, topN, to)` e
  `Playoff(upper, upperPosition, lower, lowerPosition, format)`. As regras
  referenciam competições só por `CompetitionId` e moram **fora** de
  `Competition`: a vaga é relação entre competições.

  `applyQualificationRules` (`domain/rules/QualificationRules.kt`, puro) recebe
  as tabelas finais, os campeões das copas e os vencedores de playoff e devolve
  o `sealed SeasonTransition`: `PlayoffsPending(ties)` enquanto houver playoff
  sem vencedor (cada `PlayoffTie` gera os próprios jogos com `knockoutLegs` e
  decide o vencedor por `TieResult`/`TwoLeggedTieResult`), ou `Resolved` com a
  liga da temporada seguinte de cada clube e as vagas concedidas. **Cascata:**
  `Champion` vem antes de `TopN`, e `TopN` pega os próximos **sem vaga** — o
  campeão da Copa do Brasil no G-6 abre a vaga para o 7º. Um clube recebe no
  máximo uma vaga (destinos exclusivos no MVP).

  **Faixas:** `tableZones` dá a `TableZone` de cada posição (`QUALIFICATION`,
  `PROMOTION`, `PLAYOFF`, `RELEGATION`, `NONE`), nominal como na TV. A faixa
  viaja em `StandingRow.zone`, gravada no `rows_json` do snapshot (sem
  migration; temporada antiga mostra a faixa da época), e `applyRoundToStandings`
  a devolve à posição depois de reordenar. A UI só pinta.

  **A liga do jogo** (12 clubes, 2 divisões) passou a ser `pyramidRules`: um par
  `Relegation` + `Promotion` por degrau; `applyPromotionRelegation` manteve nome
  e contrato, então o `PlayRoundService` não mudou. **Cortes:** as regras do
  mundo do MVP estão interinas em `WorldQualificationRules` (Brasil: Copa do
  Brasil + G-4 na fase de grupos da Libertadores, 5º–6º na segunda fase, Série
  A/B trocam 4) até virarem dado do pack na #131; as **ligas europeias são
  fechadas** (sem rebaixamento, sem playoff, sem vaga) até as segundas
  divisões da #146 e as copas europeias da #145. Agendar os jogos de playoff no
  calendário entra com a primeira liga que tiver playoff (a Bundesliga, na #146);
  a vaga ganha só é consumida pela Libertadores da #132.

- [x] **Mundo do MVP a partir do pack: seed, catálogo e onboarding** — issue #131
  (frente do seed; calendário e copas das competições do mundo estão nas
  frentes paralelas da mesma issue)

  **Seed puro** (`application/seed/WorldSeed.kt`): `WorldPack.toInitialWorld()`
  monta o catálogo do save (`List<GameCompetition>`, as 8 competições nacionais
  do MVP; a Libertadores fica no pack, fora do save, até a #132), os 136 clubes
  das ligas, com ids determinísticos (clube `1..N` na ordem do pack; jogador
  `clube × 1000 + slot`), atributos do `AttributeGenerator` com um `Random` por
  jogador (seed derivada do id do pack) e um mercado inicial de 16 livres
  gerados. A economia inicial é regra de domínio (`InitialEconomyRules.kt`):
  salário exponencial no overall, caixa em folhas salariais pela reputação e
  ingresso no preço justo da curva de demanda com prêmio de reputação. Tudo é
  testado sem Spring sobre o pack real (`WorldSeedTest`).

  **Boot:** `DataInitializer` → `NewWorldFactory` (carga do pack + seed +
  `startWorld`, em memória para o reset do E2E) → `SeedWriter` (uma transação,
  `EntityManager.persist` em lote). Um pack inválido derruba o boot listando os
  erros. Um save antigo (clubes sem catálogo) também derruba o boot, com a
  instrução de zerar o banco. O `InitialLeague` e a DSL de seed viraram fixture
  de teste. A V19 cria `countries` (os países do pack, resolvidos pelo mapper
  de persistência no lugar do catálogo fixo `Countries`) e
  `competition_catalog` (adapter do `CompetitionCatalogRepository`, formato em
  JSON de um registro próprio).

  **Onboarding:** `GET /api/world/countries` (país → ligas, com contagem de
  clubes e de livres e o `seasonLabel` da liga) e `GET
  /api/clubs/available?competitionId=` (com país e liga, ordenado por força
  média). Caso de uso `WorldOnboardingUseCase`. O claim continua recusando
  clube com dono.

  **E2E:** o profile `e2e` e os testes de integração usam um pack recortado,
  gerado pelo importador (`data/world/e2e/v1`: 6+6 clubes do Brasil, a Copa do
  Brasil com eles e 4 da Premier League). Detalhes, regras e corte da Copa do
  Brasil em [`docs/WORLD_DATA.md`](WORLD_DATA.md), seção "Seed do jogo".

- [x] **Competições do mundo no calendário, tabelas por liga e virada por país** — issue #131

  O "uma liga por divisão + uma copa + uma temporada global" virou o mundo do
  **catálogo do save** (`GameCompetition`, lido pelo port
  `CompetitionCatalogRepository`): uma liga por (país, tier) com o formato, os
  desempates, a disciplina e o limite de estrangeiros do catálogo, e a copa
  nacional de cada país. O interino `SeasonCompetitions` saiu (resta só o id da
  copa que o motor atual da copa grava, até o motor da Copa do Brasil entrar).

  **Uma temporada por país** (`WorldSeasons = Map<CountryCode, Int>`, lida das
  tabelas correntes): o Brasil de 2027 convive com a Europa de 2026/27. O plano
  do mundo (`worldPlan`) é a **união dos planos de cada país** (`countryPlan`):
  como os clubes de dois países nunca se cruzam nas competições domésticas, o
  encaixe de um não depende do outro — recalcular o plano a cada encaixe (ele
  nunca é persistido) não mexe no calendário europeu quando o Brasil vira, e a
  edição nova "por cima do calendário corrente" sai de graça. As janelas de duas
  edições seguidas do mesmo país não se sobrepõem; o serviço confere que a nova
  não cai no passado. Ligas com turno e returno do formato (`RoundRobin(legs =
  2)`), no fim de semana; a copa no meio da semana, reservando todos os clubes
  das ligas do país. Datas FIFA: ainda as interinas (`interimFifaWindows`) do
  ano de início e do seguinte — o pack só traz `calendar/2026.json`. **Medido:**
  o plano do mundo inteiro (136 clubes, 258 rodadas de liga) sai em ~5 ms, sem
  memoização (índice por encaixe no `Schedule`).

  **`Round.season`** passou a ser o **ano civil** do encaixe: com várias
  temporadas no mesmo domingo, a temporada é de cada competição, não da rodada.
  `GET /api/league/calendar` devolve em `season`/`seasonLabel` a temporada da
  LIGA do clube pedido (sem clube, o ano civil e nenhum rótulo).

  **`matchId`** = `encaixe × 1000 + slot × 100 + índice`, com o slot (1..9) =
  posição da liga no catálogo — a Série A e a Premier League são ambas divisão 1.
  A copa segue com `encaixe × 1000 + índice` (< 100). Mais de 9 ligas exige
  alargar a faixa (`Matchday.MATCH_IDS_PER_MATCHDAY`).

  **Tabelas por competição** (migration V20: PK `competition_id + season`, com
  nome, país, rótulo e tier como foto, e `results_json` com os placares — o
  insumo do confronto direto; os cartões de cada clube na competição moram na
  linha). `applyRoundToStandings` aplica os desempates da liga (Brasileirão:
  vitórias, saldo, gols, confronto direto, vermelhos, amarelos, sorteio
  semeado). Zonas pelas `WorldQualificationRules` ajustadas ao mundo
  (`worldQualificationRules`): só entram regras cujas tabelas existem, e cada
  faixa cabe em um terço da tabela (G-6/Z-4 com 20 clubes; G-2/Z-2 no pack de
  E2E com 6), com acesso igual ao rebaixamento.

  **Virada por país:** quando a última rodada de TODAS as competições de um
  país é a do encaixe, aquele país vira — história (um `SeasonRecord` por
  temporada + país, PK nova na V20), acesso/rebaixamento (só Brasil),
  envelhecimento/aposentadoria/zerar estatísticas e diretoria dos clubes DELE,
  copa e tabelas novas. Um `SeasonFinished` por país, antes do `RoundFinished`.
  O resto do mundo segue jogando. **Mercado** (global): envelhece uma vez por
  ano, quando o primeiro país abre a temporada daquele ano (o Brasil em
  janeiro; a Europa abre a mesma safra em agosto e não envelhece de novo).
  **Histórico:** `/api/league/history` lista os records de todos os países
  (mais recente primeiro; Brasil primeiro na mesma temporada) e
  `/history/{season}` ganhou `?country=` (sem ele, o primeiro na mesma ordem);
  `SeasonRecord` ganhou `country`/`seasonLabel` opcionais. **Diretoria:** metas
  por liga (país + divisão), no tamanho dela.

  **Prontidão multiplayer:** só os técnicos cujo clube joga no encaixe contam;
  encaixe sem nenhum técnico em campo volta à regra antiga (todos). Alguém
  ainda precisa clicar "jogar" nos encaixes só de outro país — andar o relógio
  sozinho é trabalho futuro.

- [x] **Libertadores: fase de grupos, mata-mata e final única** — issue #132

  **No catálogo:** `CompetitionKind.Continental` (terceiro papel do `sealed`, e
  cada `when` exaustivo sobre ele — calendário, tabela, mapper, onboarding —
  teve de decidir o que fazer). O `GameCompetition.country` da continental é o
  país que **hospeda o calendário** dela (o Brasil): a Libertadores entra no
  `countryPlan` do Brasil junto com o Brasileirão e a Copa do Brasil, e é isso
  que impede um clube brasileiro de ter dois jogos no mesmo encaixe. Ela
  também fecha com a virada do Brasil. Um `CompetitionOwner` de verdade fica
  para quando duas confederações tiverem continental (#145).

  **Domínio** (`domain/model/Continental.kt`, `domain/rules/ContinentalRules.kt`,
  puro): `ContinentalCup` é a edição — os grupos sorteados, os resultados de
  grupo, o plano do mata-mata e, quando os grupos acabam, o mata-mata como uma
  `Cup` (o motor da Copa do Brasil reaproveitado: ida e volta, pênaltis,
  sorteio fase a fase, prêmio). Os jogos de cada grupo não são guardados: são
  o turno e returno dele (`roundRobinSchedule`). `RoundStage.Group(grupo,
  rodada)` é a variante nova do `sealed RoundStage` — não mexe na tabela da
  liga, não é "mês" de folha, não vai aos pênaltis.

  | Regra | Como |
  |---|---|
  | Sorteio | Potes de 8 pela ordem de cabeças de chave (campeão anterior, depois força). `drawGroupsApart` (`CompetitionScheduling.kt`) coloca pote a pote, num grupo sorteado sem compatriota, **voltando atrás** quando o último clube do pote só caberia ao lado de um compatriota. Impossível (país com mais clubes que grupos) é `GroupDraw.Impossible`, valor. |
  | Grupos | 6 rodadas, tabela por `rankTable` com os desempates do catálogo (pontos, confronto direto, saldo, gols, cartões, sorteio semeado pela edição). 1º e 2º vão às oitavas; **3º eliminado** (a Sul-Americana é da #145). |
  | Oitavas | 1º × 2º de **outro** grupo, sorteado com volta atrás; o 2º recebe a ida, o 1º decide em casa. Depois, sorteio livre fase a fase (o da `Cup`). |
  | Final | Jogo único na sede neutra da edição (`RoundMatch.neutralVenue`): ninguém fatura bilheteria. Empate vai **direto aos pênaltis** — corte: a engine joga 90 minutos, sem prorrogação. |
  | Prêmio | O dobro da escada da copa nacional (`CONTINENTAL_PRIZE_FACTOR`): final US$ 2 mi. |
  | Folha | Clube **sem liga** no save (os 26 estrangeiros) paga a folha em cada data da continental (`salaryPayers`): elas caem a cada 3–4 semanas, o ritmo do "mês". Clube com liga continua pagando só pela liga. Eliminado da continental, o estrangeiro fica parado (sem jogo, sem receita, sem folha) até a edição seguinte. |
  | `matchId` | `encaixe × 1000 + 50 + índice` — a copa nacional usa `+ 1..`, as ligas `+ 100..`. |

  **Calendário:** 13 encaixes (6 de grupo + 2+2+2+1), cada um reservando os 32
  inscritos, **só no meio de semana** — o `ScheduleRequest` ganhou `slots`
  permitidos (a preferência de encaixe não bastava: a liga apertada desce
  para a quarta). Janela de fevereiro a novembro (a mesma da copa nacional),
  com pausa nas datas FIFA. `nextMatchOf` trata o mata-mata dela como o da
  copa: só a fase corrente é conhecida. O `GET /api/league/calendar` passa a
  devolver o jogo da Libertadores do clube, com a competição na partida.

  **Virada do Brasil** (`PlayRoundService.startNextSeason`, chamadas a
  `application/service/CurrentContinentals.kt`): o título entra no
  `SeasonRecord` do Brasil (`continentalChampions`); os clubes sem liga da
  confederação **envelhecem e se renovam** pela mesma virada de elenco
  (`startNextSeasonClubs`); e a edição seguinte é sorteada. Inscritos
  (`continentalEntrants`): a cota de cada país da edição anterior; o campeão
  entra sempre e conta na cota do país dele; no Brasil, os classificados pelas
  regras de vaga da #128 na ordem da cascata (campeão da Copa do Brasil, G-4,
  5º e 6º — sem preliminar, todos nos grupos), completando com os mais fortes
  se faltarem; nos países sem liga, os de elenco mais forte (a reputação é do
  pack, não do save). Sorteio impossível ou inscritos que não fecham: sem
  edição, o Brasil joga só as nacionais.

  **Persistência e API:** V21 `continental_editions` (PK competição +
  temporada, edição em JSON, como a copa). `GET /api/libertadores?season=`
  devolve grupos (tabela ordenada com `zone: QUALIFICATION` e jogos) e o
  mata-mata no MESMO formato `Cup` da Copa do Brasil (prêmios já com o fator),
  sede e campeão; 404 `LIBERTADORES_NOT_FOUND` sem Libertadores. No frontend,
  `LibertadoresPage` (grupos + `KnockoutBracket`, rota `/libertadores`).

  **Cortes:** sem preliminares (32 direto nos grupos), sem prorrogação, sem
  Sul-Americana para o 3º; o pack do E2E não tem Libertadores (o mundo do E2E
  e os specs existentes ficam iguais) — o "jogar até a Libertadores" é coberto
  pelo `LibertadoresFlowTest`, que joga um ano do Brasil com a Libertadores
  pelo `PlayRoundService`. O mock do frontend serve um retrato estático da
  fase de grupos.

- [x] **Seleções nas datas FIFA: convocações, Eliminatórias e ranking** — issue #134

  **Convocado é um estado do jogador.** `Availability` ganhou a variante
  `OnInternationalDuty(country, until)`. Uma variante do `sealed`, e não um
  booleano ao lado da lesão, porque "convocado e lesionado" não existe, e o
  `when` exaustivo obrigou cada regra que olha a disponibilidade a decidir o que
  fazer com o convocado: a lesão não anda com os jogos do clube, o treino não
  roda e a virada de temporada não o devolve antes da hora. `Player.canPlayIn`
  passou a exigir `Available`, então `Club.startingLineup` (a escalação de
  engine, bilheteria e desgaste) tira o convocado de **todos** os jogos do
  clube. Escalação salva com convocado não é recusada (como a do suspenso): o
  apito inicial o troca pelo reserva da mesma posição. No banco são duas
  colunas novas em `players` (V22, `duty_country` e `duty_until`).

  **Regras puras** (`domain/rules/NationalTeamRules.kt`), com seed por janela
  e país (convocação) ou por janela e jogo (amistosos e placares), para que
  todo cliente veja a mesma lista:

  | Regra | O que faz |
  |---|---|
  | `callUp` / `worldCallUps` | 23 a 26 jogadores aptos por overall, com cota mínima de 3 GK, 7 ZG, 7 MC e 4 AT. O `Random` sorteia o tamanho e desempata overalls iguais (embaralha antes de uma ordenação estável). Tem seleção quem tem 11 aptos no mundo, mais as 10 da CONMEBOL. |
  | `qualifierSchedule` / `qualifierRoundsOf` | Eliminatórias da CONMEBOL: Berger em turno e returno (o gerador das ligas), 18 rodadas. Ciclo de dois anos civis a partir de 2026: a rodada `k` é o k-ésimo jogo de data FIFA do ciclo (10 por ano: 2 + 2 + 4 + 2), e os 2 últimos jogos (novembro do 2º ano) são amistosos. |
  | `windowFixtures` / `playWindow` | Em cada jogo da janela: a rodada das Eliminatórias e amistosos sorteados entre as demais seleções. Simulação rápida (#129) com o melhor 4-4-2 da lista. |
  | `returnFromDuty` | A volta reusa `FitnessRules`: cada jogo começado pela seleção custa o desgaste de um titular, e a lesão sofrida lá (sorteada pela engine) vira `Injured`. |
  | `nationalTable` / `nationalRanking` | Classificação e ranking (3/1/0, Eliminatórias com peso 2) recalculados dos placares a cada leitura. Nada de tabela persistida que possa divergir. |

  **Relógio** (`application/service/NationalTeamService.kt`, que implementa
  `NationalTeamClock` e `NationalTeamUseCase`). O `PlayRoundService` chama
  `advance(encaixe encerrado, próximo encaixe)` num ponto só, depois de agendar
  o próximo encaixe, dentro do claim (issue #46). A janela que o relógio toca é
  convocada: a lista vai para `national_windows` (V22, JSON do `sealed
  NationalWindow`, `Called` → `Played`) e os convocados saem dos clubes. A
  janela cuja última semana ficou para trás é jogada, e os convocados voltam.
  Um salto que atravesse a janela inteira faz as duas coisas na mesma virada.
  O estado gravado é a segunda trava: janela convocada não convoca de novo.

  **Clube do Brasileirão × clube europeu:** nada novo no calendário. O
  agendador (#125) já não marca jogo das ligas com `pausesOnFifaWindows` nas
  semanas que a janela toca, e o Brasileirão (sem pausa) joga nelas sem os
  convocados. O `NationalTeamRulesTest` confere as duas coisas sobre o mundo
  do MVP.

  **Datas FIFA** (`FifaCalendar.kt`): continuam interinas (o pack só traz
  março de 2026), mas agora começam na **segunda-feira** da semana do dia de
  2026 e têm a duração do calendário (9 dias; 16 em setembro/outubro). Em 2026
  nada muda; em 2027 as datas batem com o calendário publicado (22/03, 20/09,
  08/11), e junho de 2027 em diante fica a até 6 dias do real.
  `FifaWindow.matchSlots` deriva da duração: 4 jogos na janela longa, 2 nas
  demais.

  **API:** `GET /api/clubs/{id}/call-ups` (antes da janela, a prévia calculada
  com os elencos de agora; durante, a lista gravada) e `GET
  /api/national-teams` (datas FIFA do ano corrente e do seguinte com a
  situação de cada uma, últimos resultados, Eliminatórias e ranking). No
  frontend, o aviso de convocação (`CallUpNotice`) aparece na visão geral do
  clube e a página `/national-teams` mostra o resto.

  **Cortes:** seleção sem 11 aptos não convoca (o jogador fica no clube); as da
  CONMEBOL sem jogadores suficientes completam o time com reforços estimados
  (ver `docs/WORLD_DATA.md`). Jogadores livres do mercado não são convocados.
  Entre os jogos da mesma janela não há desgaste (a fadiga é cobrada uma vez,
  na volta). O ciclo das Eliminatórias não está alinhado à Copa do Mundo, e os
  torneios de seleção ficam para a #144. O mock do frontend não simula datas
  FIFA: devolve as datas, a tabela vazia e uma prévia fixa (os 3 melhores do
  elenco).

  **Efeito secundário não trava o encaixe** (revisão da PR #155). O relógio
  das datas FIFA e o prazo das propostas rodam no `secondaryEffect` do
  `PlayRoundService`: depois do agendamento do próximo encaixe, e uma falha
  deles vira log + `goalfather.round.secondary.failures{effect}` em vez de
  derrubar o `RoundFinished`. Os dois são idempotentes por estado: o efeito
  anda no encaixe seguinte. A `CancellationException` é relançada (não é erro,
  é o cancelamento das coroutines), por isso `try` explícito e não `runCatching`.

- [x] **Navegação pelo mundo: competições, calendário do clube e tabelas** — issue #133

  Leituras novas, sem tocar no `PlayRoundService`: caso de uso
  `CompetitionQueryUseCase` (`CompetitionQueryService`) e dois controllers
  novos, `CompetitionController` (`/api/competitions`, `/{id}`,
  `/{id}/standings`, `/{id}/matches`, `/{id}/scorers`, `/{id}/bracket`) e
  `ClubScheduleController` (`/api/clubs/{id}/schedule?weeks=`). O cabeçalho
  reaproveita `GET /api/league/calendar`.

  **Uma regra só para "o que vem depois".** Os jogos futuros saem do MESMO
  plano do mundo que anda o relógio (`worldPlan`) e da mesma regra de
  visibilidade do `nextMatchOf`, agora extraída como função pura em
  `domain/rules/WorldNavigation.kt` (`SeasonPlan.visibleRoundsAfter`): a liga
  é conhecida de antemão (Berger); de um mata-mata só a fase em disputa — a
  copa aparece no primeiro encaixe dela adiante e os seguintes vêm sem
  confrontos. O `when` que decide isso (`dependsOnResults`) é exaustivo sobre
  `SeasonCompetition`: o papel continental da #132 obriga a decidir ali.
  Encaixes passados vêm das rodadas gravadas (placares); o corrente, como está.

  **Erro como valor de três desfechos.** `CompetitionLookup<out T>` é
  `Found(value)`, `UnknownCompetition` (404 `COMPETITION_NOT_FOUND`) ou
  `NotAvailable` (tabela de mata-mata → `STANDINGS_NOT_FOUND`; chave de liga →
  `BRACKET_NOT_FOUND`). Os dois `data object` são `CompetitionLookup<Nothing>`:
  com a covariância (`out T`), um objeto só serve a qualquer `T`.

  **Formato achatado na borda.** O `sealed CompetitionFormat` vira o enum
  `CompetitionFormatType` (`ROUND_ROBIN`, `KNOCKOUT`, `GROUPS_THEN_KNOCKOUT`,
  `SWISS_LEAGUE`) e o `CompetitionKind` vira `CompetitionKindType` (com
  `CONTINENTAL` já no contrato); a UI escolhe as abas por ele. Os desempates
  saem como a lista de `Tiebreaker` da competição — a tabela já chega ordenada
  e com as faixas, a UI só lista os critérios.

  **Calendário do clube:** `clubScheduleWeeks` agrupa os jogos do clube por
  semana ISO a partir da semana do encaixe corrente e marca a semana que toca
  uma data FIFA (`interimFifaWindows`, as mesmas do agendador). Semanas além da
  temporada corrente de cada país vêm vazias: a edição seguinte só é agendada
  na virada.

  **Cortes:** a artilharia é dos clubes da competição pelos gols da TEMPORADA
  (`Player.goals`, todas as competições) — separar gols por competição exige
  mexer nos efeitos do encaixe (`PlayRoundService`), fora do escopo; o contrato
  e a tela dizem isso. Sem migration. O `nextMatchOf` continua com a cópia
  dele da regra de visibilidade (unificar mexeria no `SeasonCalendar.kt`, que a
  #132 também toca). O relógio ainda não anda sozinho nos encaixes sem técnico
  humano (pendência conhecida).


### Fase 9 — Mercado de transferências (épico #148)

#### 9.1 Valor de mercado — issue #135

`marketValue(player, employment, leagueStrength, today): Money`
(`domain/rules/ValuationRules.kt`), função pura em USD, é o produto de quatro
fatores independentes:

| Fator | Regra | Calibração |
|---|---|---|
| Overall | exponencial: `US$ 25 mil × 2^((ovr − 70) / 4)` | 60 ≈ US$ 4,4 mil, 80 ≈ US$ 141 mil, 90 ≈ US$ 800 mil |
| Idade | 1 dos 24 aos 27; `0,93^anos` antes, `0,82^anos` depois | 18 ≈ 0,65; 30 ≈ 0,55; 33 ≈ 0,30 |
| Contrato restante | linear 0,15 (vence hoje) → 0,70 (1 ano) → 1 (3 anos ou mais) | `Employment.FreeAgent` vale **zero** de taxa |
| Liga | `2^((força − 70) / 16)`, preso em 0,5..1,8 | Premier (78) ≈ 1,41×, Série B (62) ≈ 0,71× |

Arredondado a US$ 10, piso de US$ 100 para quem tem contrato. As constantes
são nossas, sem copiar fonte, e a escala é a da **economia do jogo**, não a do
futebol real (decisão na integração da onda 6): caixa, bilheteria e salários
do jogo são ~100× menores que os reais, e valores na escala real deixavam um
titular impagável e uma venda valendo vários caixas do clube. O formato da
curva é o que importa; trocar de escala é mexer só na base da curva e, junto,
no divisor do salário (`VALUE_PER_MONTHLY_SALARY`, 9.2).

- **Força da liga persistida:** `GameCompetition.strength` (nulo em copa e
  continental), gravado do pack no catálogo do save (migration
  `V25__league_strength.sql`, coluna `competition_catalog.league_strength`).
  `List<GameCompetition>.leagueStrengthOf(club)` cai na força de referência
  (70) para clube sem liga ou save anterior.
- **Preços derivados do valor** (`TransferRules`): a venda rápida paga **60%**
  do valor do jogador **no clube** (`squadMarketValue`: contrato e liga dele); o
  anúncio cobra **125%** do valor de **referência** do mercado
  (`marketReferenceValue`: contrato pleno, liga 70). O mercado é global, então o
  anúncio não carrega o prêmio de liga de quem vendeu. O anti-arbitragem é
  estrutural: `60% × 1,8 (teto da liga) = 108% < 125%` — comprar e revender
  perde em qualquer liga, idade, overall ou contrato (teste de propriedade em
  `TransferRulesTest`). O mercado inicial (livres gerados) usa o mesmo preço.
- **Contrato:** o deságio por contrato restante lê `player.employment` (9.2);
  o "hoje" é a data do encaixe corrente (`LeagueRepository.today()`,
  extension no port, que cai em 01/01 do ano do mundo num save sem rodada).
- **API:** `Player.marketValue` (centavos, obrigatório) no contrato e no
  `PlayerDto`: no `squad` de um clube, o valor no clube; fora de elenco
  (mercado, eventos), o de referência. A UI só exibe — no elenco, no modal de
  venda e no mercado. O mock (`src/mocks/engine.ts`) espelha a curva.

#### 9.2 Contratos com término, vencimento e jogador livre — issue #136

- **Vínculo no tipo.** `Player.employment: Employment` substitui o `salary`
  solto. `Employment` é `sealed`: `UnderContract(clubId, salary, start, end,
  releaseClause?)` ou `FreeAgent` — um livre com salário não compila. O
  `clubId` fica dentro do contrato porque o contrato é do VÍNCULO: trocar de
  clube é trocar de contrato. `Player.salary` continua existindo como
  propriedade DERIVADA (`contract?.salary ?: ZERO`), e é ela que a folha
  salarial soma — a folha lê o contrato sem saber disso.
- **Regras puras em `domain/rules/ContractRules.kt`.** Duração de 1 a 5
  temporadas, no máximo 3 para menor de 18 (`signContract` devolve
  `ContractResult.Rejected(InvalidDuration)`, erro como valor). A temporada
  corrente conta como a primeira, e o término cai sempre no fim de temporada
  da liga do clube: a janela sai da confederação do país (`contractSpanOf`,
  a mesma regra do `span` das ligas no seed) — 31/12 no Brasil, 31/05 na
  Europa.
- **Salário derivado do valor.** `pricedFor` monta o contrato, pergunta a
  `marketValue(player, contrato, força, hoje)` quanto o jogador vale e fixa o
  salário mensal = valor / `VALUE_PER_MONTHLY_SALARY` (= 20, piso de US$ 500):
  um 80 no auge ganha ~US$ 7 mil, um 70 ~US$ 1,25 mil — a escala da economia
  do jogo de antes da onda. O divisor acompanha a curva do valor (9.1). O
  `initialSalary` por overall saiu.
- **Mundo inicial.** Todo jogador de elenco do pack nasce com contrato
  assinado em 01/01 do ano do mundo, com duração sorteada pela idade
  (`typicalContractSeasons`, seed pelo id do pack: jovem longo, veterano
  curto). Os 16 livres do mercado são `FreeAgent`, anunciados pelo valor de
  referência (9.1). Quem sobe da base
  já sobe com contrato de 3 temporadas.
- **Vencimento na virada DA LIGA do clube.** `contractTurnover(club,
  endedSeason)` roda dentro de `startNextSeasonClubs`, que só é chamada na
  virada do país do clube (e dos clubes sem liga da confederação que hospeda
  a continental). Por isso dezembro no Brasil não toca contrato europeu. Vence
  quem termina até o fim daquela temporada. Clube de técnico humano: o
  jogador vira `FreeAgent`, sai do elenco e vai ao mercado por **preço zero**
  (livre, sem taxa), o pool de livres (9.5). Clube da IA: renova sozinho
  pelo mesmo salário, com duração típica da idade — desde a #139 só até o
  elenco voltar ao tamanho de antes da virada (9.5). É provisório até a IA
  ativa (#143): sem isso os elencos da IA, que não compram, encolheriam a
  cada virada.
- **Mudança de clube.** Comprar do mercado e a proposta aceita entre
  técnicos assinam os termos NEGOCIADOS com o jogador (9.4). Uma proposta
  gravada antes da #138, sem termos, ainda transfere o contrato
  (`transferredTo`): o comprador assume salário e cláusula, e o término é
  realinhado à janela da liga dele. Vender ao mercado libera o jogador
  (`released()`).
- **Persistência e save.** A migration `V23__player_contracts.sql` cria
  `contract_start`, `contract_end` e `release_clause` em `players`, que ficam
  nulas para o livre (mesma postura da V22 com a convocação). O backfill dá
  contrato padrão a todo jogador com clube: 3 temporadas a partir da temporada
  corrente do país (a maior das tabelas dele), terminando no fim de temporada
  da liga, com o salário que ele já tinha. O livre fica com salário zero. O
  mapper monta o `sealed` a partir de `club_id`: sem clube é livre. Ao sair do
  elenco, a linha perde o vínculo inteiro (`PlayerEntity.releaseFromClub`).
  **Estado serializado:** o `lineup_json` guarda jogadores inteiros. Uma
  escalação gravada antes da issue não tem `employment` (campo sem default de
  propósito). `decodeLineup` (`ClubMapper`) abre a árvore JSON e põe
  `FreeAgent` em quem não tem o campo. Isso é seguro porque a escalação é só
  uma foto: `startingLineup()` reidrata pelo id a partir do `squad`. A próxima
  gravação já escreve o formato novo.
- **API e UI.** `Player.contract` (schema `Contract`: `start`, `end`,
  `releaseClause?`, `finalSeason`) fica ausente para o livre, e `salary` é o do
  contrato. `finalSeason` é a regra `isInFinalSeason(hoje)` calculada no
  backend com a data do jogo (`LeagueRepository.today()`). A UI só destaca
  (`ContractInfo`: salário, "até dd/mm/aaaa", badge "ÚLTIMO ANO") no elenco da
  Dashboard e na página do clube. O mercado mostra "livre · sem contrato", e a
  ordenação por salário saiu (todo livre tem salário zero).

#### 9.3 Janelas de transferência — issue #137

  O mercado abre e fecha pela federação (o país) do clube **comprador**, na
  data do relógio do jogo (o dia do encaixe corrente). Na venda rápida ao
  mercado não há comprador: vale a janela do vendedor.

  **Domínio puro** (`domain/rules/TransferWindowRules.kt`):
  `windowStatus(federação, data, janelas): WindowStatus`, com
  `sealed WindowStatus { Open(closes, scope); Closed(nextOpens) }`, e
  `registrationBlocker(...)`, que devolve um `sealed TransferBlock`
  (`WindowClosed(nextOpens)` / `LimitReached(limit)`) ou `null`. Cada serviço
  traduz o bloqueio para o seu resultado com uma extension (`toTransferResult`,
  `toOfferRejection`), num `when` exaustivo: os erros de negócio novos são
  `TransferResult.TransferWindowClosed`/`TransferLimitReached` e as variantes
  homônimas de `OfferResult.Rejection`. `TransferWindow` ganhou
  `scope: TransferWindowScope` (`DOMESTIC_ONLY` | `INTERNATIONAL`). Granularidade
  de **dia**, não de semana: as bordas reais caem no meio da semana (a CBF fecha
  numa terça e abre a doméstica na quarta), e por semana as duas se sobreporiam.

  **Janela só doméstica:** recusa transferência entre países (vendedor de outro
  país) com `TransferWindowClosed` apontando a próxima abertura
  **internacional**; aceita dentro do país. Compra no mercado não tem país de
  origem e passa (a exceção é o menor de idade estrangeiro, ver 9.8).

  **Limite simplificado:** 1 registro por jogador por janela e 2 por temporada
  de registro do comprador (ano civil no Brasil; 1º/jun–31/mai na UEFA, porque
  a janela de verão abre antes do 1º jogo). Registro = o jogador entrar num
  clube (compra ou proposta aceita), gravado em `player_registrations` (V24).
  A venda ao mercado não registra.

  **Onde a guarda entra:** `TransferWindowGuard` (aplicação) junta janelas do
  save, registros e a data e é consultado por compra, venda rápida, criação e
  aceite de proposta, como guarda adicional antes de mexer em caixa e elenco.
  O relógio é injetado como `suspend () -> LocalDate?` (um tipo de função no
  lugar de uma interface de um método); `TransferWindowGuard.UNRESTRICTED` (sem
  relógio, nada bloqueia) é o default dos serviços montados à mão nos testes.
  Na virada do encaixe, um efeito secundário novo (`offer_windows`, depois do
  prazo das propostas) expira as pendentes por `ExpiryReason.WINDOW_CLOSED`
  quando a janela do comprador fecha, ou vira só doméstica com vendedor de
  fora.

  **Dados:** janelas reais de 2026 e 2027 no pack (ver `docs/WORLD_DATA.md`,
  "Janelas de transferência"), gravadas no save com o mundo (`transfer_windows`,
  V24) e copiadas do pack para um save antigo no boot. Ano sem dado repete o
  último ano conhecido da federação. O recorte do E2E ajusta as janelas do ano
  de início para ter, na data inicial, o Brasil aberto e a Inglaterra fechada.

  **API/UI:** `GET /api/clubs/{id}/transfer-window` (`TransferWindowStatus`) e
  o selo "Janela aberta até …" / "Mercado fechado · abre em …" no Mercado e no
  relógio do cabeçalho; os erros novos têm mensagem nos toasts de compra,
  venda e proposta.

  **Cortes:** registros gravados depois do `save` do clube, fora da mesma
  transação (uma falha entre os dois deixaria de contar um registro). Sem
  regra de jogador livre fora da janela. Migration numerada **V24**.

#### 9.4 Termos pessoais e renovação — issue #138

Toda assinatura — contratar um livre do mercado, fechar uma proposta entre
técnicos ou renovar com o próprio clube — passa por uma oferta de termos
(`ContractOffer(salary, years, releaseClause?)`) que o jogador aceita ou recusa
por regra PURA e DETERMINÍSTICA (`domain/rules/ContractNegotiationRules.kt`,
sem `Random`): a mesma oferta no mesmo estado dá sempre a mesma resposta, e a
recusa explica o porquê.

`playerResponse(player, offer, buyer, current): PlayerResponse`, com
`sealed PlayerResponse { Accepts; Refuses(reason, demandedSalary, acceptedYears) }`
e `RefusalReason` = `LOW_SALARY`, `TOO_SHORT`, `TOO_LONG`, `WEAKER_CLUB`,
`LOWER_LEAGUE`. Os clubes entram como `ClubStature(clubId, reputation,
leagueStrength)` — um recorte pequeno do `Club`, para a regra ser testável sem
elenco nem catálogo. `current` é o clube atual (`null` para o livre); igual ao
`buyer`, é renovação.

- **Exigência salarial** = `salaryForValue(fullContractValue(jogador, liga do
  comprador))` (a régua do #135/#136, com contrato pleno: o que se negocia é o
  próximo contrato) × **idade** (≤ 21: 0,85 — aceita menos para jogar; ≥ 30:
  +12% por ano até 1,6 — o valor de um veterano despenca, o salário pedido não)
  × **prestígio** do comprador (`1 + 1,5% × (70 − reputação)`, preso em
  0,80..1,25). Na renovação ele não aceita ganhar menos do que ganha.
- **Reputação** = média de overall dos 11 melhores do elenco
  (`squadReputation`). O save não guarda a `Reputation` do pack — só o seed a
  usa —, e o elenco é o que o jogador enxerga: o clube que se reforça fica
  mais atraente.
- **Degrau para baixo:** saindo de um clube com 6+ pontos a mais de reputação,
  ele pede **+50%** (`WEAKER_CLUB`); de uma liga 8+ pontos mais forte, **+30%**
  (`LOWER_LEAGUE`); os dois se multiplicam. Abaixo da exigência-base o motivo é
  `LOW_SALARY`; entre ela e o prêmio, o do degrau.
- **Duração aceita pela idade** (dentro do teto da FIFA): < 18 → 1–3; 18–23 →
  2–5; 24–29 → 1–4; 30–32 → 2–4; 33+ → 1–2. A duração é checada antes do
  salário. Fora da faixa não é erro de validação: é a resposta dele.
- **Assinatura.** Aceito, `signAccepted` (aplicação, `ContractSigning.kt`)
  assina com o salário e a cláusula oferecidos, a partir da data do jogo, na
  temporada corrente da liga do clube (a mesma conta da 9.2). Na compra, a
  resposta é pedida ANTES do `claim` do mercado: recusa não tira ninguém dele.
  Na proposta entre técnicos, o jogador responde já na CRIAÇÃO — recusando, a
  proposta nem nasce (`OfferResult.PlayerRefused`) — e os termos aceitos ficam
  gravados na proposta (`TransferOffer.terms`); o aceite do vendedor assina
  exatamente eles.
- **Renovação:** `POST /api/clubs/{id}/players/{playerId}/renewal`
  (`RenewContractService`, `RenewalResult` sealed: `Renewed`, `PlayerRefused`,
  `TalksCoolingDown`, `PlayerNotInSquad`, `Conflict`). O contrato novo
  substitui o antigo e a duração recomeça hoje; o clube é regravado sob o lock
  otimista com `retryOnConflict`. Não depende de janela de transferência.
  **Esfriamento:** oferta abaixo de 75% do pedido E abaixo do salário atual é
  ofensiva — o jogador não ouve outra proposta de renovação daquele clube por
  4 semanas do jogo (`renewalCooldown`). Manter o que ele ganha nunca ofende
  (o pedido de um veterano sobe com a idade, e "renovar pelo mesmo", que é o
  valor sugerido na tela, esfriava a conversa logo na primeira tentativa);
  recusa honesta, perto do pedido ou só pela duração, não esfria.
- **Persistência:** migration `V26__contract_negotiation.sql` — colunas
  `contract_salary`, `contract_years` e `contract_release_clause` em
  `transfer_offers` (nulas numa proposta anterior, que segue transferindo o
  contrato antigo) e a tabela `contract_talks (player_id, club_id,
  cooldown_until)`, por jogador × clube: trocar de clube zera a conversa.
- **API e UI.** `contract` (schema `ContractOffer`) passa a ser obrigatório em
  `BuyPlayerRequest` e `CreateOfferRequest`; termos malformados (salário
  negativo ou acima do teto de US$ 100 milhões, que protege a soma da folha;
  cláusula não positiva) são 400 `INVALID_CONTRACT_OFFER`. A recusa é
  o schema `PlayerRefused` (`reason`, `demandedSalary`, `minYears`,
  `maxYears` e, só na renovação, `cooldownUntil`), nos três `oneOf`. A UI: o
  "Comprar" do mercado e o "Renovar" do elenco abrem o `ContractOfferModal`
  (salário, duração, multa opcional); a proposta pelo jogador do rival ganhou
  os mesmos campos. A recusa aparece no próprio formulário, com o botão
  "Oferecer o que ele pede", que só copia os números devolvidos pelo backend.
  O mock (`src/mocks/engine.ts`) espelha a regra.

  **Cortes:** sem contraproposta do jogador (fica como evolução, como a
  issue prevê). A taxa do mercado continua a do anúncio (`MarketEntry.price`:
  zero para quem saiu livre por vencimento, 125% do valor de referência para
  o pool antigo e os vendidos ao mercado) — o "sem taxa" de verdade para todo
  livre chegou com o pool de livres da #139 (9.5). O salário assinado não é
  limitado pelo caixa do clube.

#### 9.5 Pool de livres e base anual — issue #139

O mundo precisa durar várias temporadas sem inchar nem enfraquecer. Três
regras puras seguram isso, e um teste de 10 temporadas confere.

- **Base anual** (`domain/rules/YouthIntakeRules.kt`, `youthIntake`). Na
  virada do país, cada clube recebe de 2 a 4 garotos de 16 a 18 anos (seed
  `youthIntakeSeed(temporada, clube)`), substituindo a reposição 1:1 da #55.
  Posição: a de maior déficit contra a proporção ideal de um elenco de 25
  (3 GK, 8 CB, 8 MF, 6 FW). Nacionalidade: a do clube. Nome: o `NamePool` do
  país (`fun interface` no domínio; as listas em
  `application/seed/dsl/NamePools.kt`, que vieram do importador da #127 e
  continuam servindo a ele). Contrato: o da base (3 temporadas, US$ 600).
  Atributos pelo **potencial**: o `AttributeGenerator` (#126) sorteia o
  jogador aos 24 anos com a força da liga e a reputação derivada do elenco
  (`reputationOf`: média dos 11 melhores acima da força da liga × 5, a conta
  do gerador ao contrário), e o garoto nasce `24 − idade` pontos abaixo — o
  que o envelhecimento (`AgeBand.YOUNG`, +1/ano em média) devolve. Gerar o
  garoto direto na idade dele, pela curva do gerador (−12 aos 17), derrubava
  o overall médio das ligas em 5 a 10% em 10 temporadas. O clube de técnico
  humano só recebe até o teto de 25.
- **IA com tamanho-alvo** (`contractTurnover(club, endedSeason, targetSize)`).
  Depois do envelhecimento e da base, a IA renova os contratos que vencem só
  até o elenco voltar ao tamanho de antes da virada; o excedente sai livre ao
  pool, os de pior `projectedOverall` primeiro (o jovem soma +1 por ano até os
  24; o trintão perde 1 por ano passado dos 30 — sem isso a IA dispensaria todo
  garoto no primeiro vencimento), sem deixar posição abaixo do mínimo
  (`MIN_PER_POSITION`: 2 GK, 5 CB, 5 MF, 3 FW). Só sai quem vence: se não há
  contratos vencendo, o elenco cresce naquele ano.
- **Pool que se aposenta** (`domain/rules/MarketPoolRules.kt`). O
  envelhecimento do mercado (uma vez por ano, quando o primeiro país abre o
  ano) agora conta `MarketEntry.seasonsWithoutClub` (V27) e aposenta quem a
  virada encontra no pool desde a anterior
  (`FREE_AGENT_IDLE_SEASONS_TO_RETIRE = 1`): o brasileiro dispensado em
  dezembro teve um ano inteiro; o europeu dispensado em maio, as janelas de
  verão e de janeiro. Com limite 2 o pool passava de 950 livres em 10 anos;
  com 1, fica perto de 500. O `ageMarket` passou a rodar ANTES das viradas do
  encaixe: quem a virada libera já envelheceu no elenco e não pode envelhecer
  de novo no pool no mesmo dia (acontecia com o vencimento da #136).
- **Sem taxa.** Livre do pool (vencimento, dispensa da IA, mercado inicial)
  tem `price = 0`. Só o vendido na venda rápida mantém o preço de anúncio
  (125% do valor de referência): com taxa zero, vender e recontratar o mesmo
  jogador daria lucro.
- **Busca** (`GET /api/market`). O pool tem centenas de jogadores, então
  filtro, ordenação e paginação são do servidor: `List<MarketEntry>.search(
  MarketFilter, page, size): MarketPage`, função pura (posição, nacionalidade,
  faixa de idade, faixa de valor de referência, taxa máxima, trecho do nome sem
  acento; ordena por taxa, valor, overall ou idade, com desempate por nome e
  id). O contrato devolve `MarketPage` (`items`, `page`, `size`, `totalItems`,
  `totalPages`); parâmetro inválido é 400 `INVALID_MARKET_QUERY`. O adapter lê
  o pool em duas queries (`findAll` + `findAllById`) em vez do N+1 de antes.
  A UI troca o filtro local da #111 pela busca do servidor, com nacionalidade
  (países do mundo), faixas de idade e de valor e paginação, tudo na URL.
- **Evento.** `Retirement` perdeu o `promoted`; os garotos viajam em
  `SeasonFinished.youthPromotions` e o cartão "Renovação do elenco" mostra as
  duas listas do clube do técnico.
- **Teste de longo prazo** (`WorldLongRunTest`, ~25 s): o pack real jogando
  10 temporadas pelo `PlayRoundService` na simulação rápida, com fakes em
  memória (inclusive um mercado de verdade). Confere jogadores e overall médio
  de cada liga a ±10% do inicial, o pool abaixo de 1/4 dos jogadores em
  elencos e que todo garoto tem a nacionalidade e um sobrenome da lista do
  país do clube. Na calibração: ligas de 396–451 jogadores variaram +1 a +3%;
  o overall, de −2% (Série A) a +8% (Série B, que recebe os rebaixados da A).

#### 9.6 Comprar de clubes da IA — issue #140

O técnico propõe por qualquer jogador sob contrato do mundo. O
`SellerNotHuman` saiu do `offerBlocker` (e do contrato); o resto das regras
vale igual para o vendedor da IA, inclusive `squadViolationAfterSale`: a IA
nunca vende para ficar com menos de 11 ou sem goleiro.

- **Contraproposta no tipo.** `OfferStatus.Countered(amount)` entra na máquina
  de estados como o segundo estado com saída. As transições ficaram
  explícitas: `accept`/`reject`/`counter` só a partir de `Pending`
  (`fromPending`); `withdraw`/`expire`/`afterSlot` a partir de qualquer
  estado aberto (`whileOpen`, `isOpen`); `acceptCounter` só a partir de
  `Countered`, e fecha pelo valor pedido (vira o `amount`). A contraproposta
  recomeça o prazo: agora é o comprador quem tem 3 encaixes. Recusar a
  contraproposta é retirar.
- **Decisão pura** (`domain/rules/AiSellerRules.kt`). `aiAskingPrice` parte do
  valor do jogador no clube (`squadMarketValue`, que já desconta o contrato
  restante, por isso não há um fator de contrato a mais) e multiplica por:
  titular entre os 11 de `inStartingOrder` (×1,3), craque (×1,25),
  profundidade na posição (`depthFactor`: sem reposição ×1,5, um colega ×1,2,
  quatro ou mais ×0,9) e caixa abaixo de duas folhas mensais (×0,85).
  `aiSellerDecision` compara a oferta com o pedido: ≥ 100% aceita; 90–100%
  aceita com chance proporcional (a única faixa sorteada) e senão
  contrapropõe; 65–90% contrapropõe o preço pedido; abaixo, recusa. A janela
  ficou fora da regra (a issue a listava): a guarda da #137 já impede o
  acordo fora dela.
- **Na virada do encaixe.** `TransferOfferService` implementa também o port
  `AiSellerDesk` (`fun interface`, como o `NationalTeamClock`), e o
  `PlayRoundService` o chama num efeito secundário novo,
  `offer_ai_decisions`, DEPOIS do prazo e da janela. Só propostas `Pending`
  de clubes sem dono. Seed = id da proposta × primo + `matchday.key.hashCode()`:
  a mesma virada decide sempre igual. Aceite que esbarra numa regra
  (comprador sem caixa, elenco cheio, janela) vira recusa; conflito de lock
  que sobrevive ao retry fica para a virada seguinte. Um bean só
  (`transferOfferService`, tipo concreto) atende `TransferOfferUseCase` e
  `AiSellerDesk`.
- **Cláusula de rescisão.** Nenhum jogador da IA tinha multa no contrato.
  `releaseClauseOf` devolve a do contrato ou, num clube da IA,
  `defaultReleaseClause` = 3× o valor de contrato pleno na liga do clube
  (acima do maior pedido possível, 1,3 × 1,25 × 1,5 ≈ 2,4). Jogador de técnico
  humano sem multa não tem cláusula. Proposta ≥ cláusula pula o clube: o
  jogador já respondeu aos termos na criação (#138), então o acordo fecha
  ali mesmo e a proposta volta `Accepted`. A multa padrão é calculada na
  leitura, sem migration: o `Contract.releaseClause` do elenco de um clube da
  IA mostra o valor que vale lá.
- **Um caminho para fechar.** `closeDeal(offer, accepted, seller)` é a
  transferência de toda proposta: aceite do vendedor humano, contraproposta
  aceita (`POST /api/offers/{id}/accept-counter`), multa paga e decisão da IA.
  Revalida tudo com o valor final e reusa o `completeTransfer` atômico da #63.
- **Persistência.** `V28__ai_seller_counter_offers.sql` cria `counter_amount`
  (preenchido só em `COUNTERED`). O compare-and-set das propostas passou de
  `status = 'PENDING'` para `status in ('PENDING', 'COUNTERED')` e grava também
  `amount` e `counter_amount`. Os nomes do port (`findPending`,
  `saveIfPending`) continuam: "pendente" é "aberta".
- **API e UI.** `CounteredOfferStatus { type, amount }` no `oneOf` do
  `OfferStatus`; rota `accept-counter`. A página do clube abre a proposta para
  qualquer clube e, com cláusula, mostra o valor e o botão "Pagar a multa". O
  painel de propostas mostra o valor pedido e os botões "Aceitar
  contraproposta" e "Recusar". O mock espelha a regra em `src/mocks/engine.ts`
  (sem o sorteio da faixa negociável, e "titular" pelos 11 de maior overall).
- **Cortes.** O fluxo de duas etapas da issue (acordo entre clubes → termos
  ao jogador) ficou na ordem da #138: o jogador responde aos termos na
  criação, e o clube decide depois. O efeito é o mesmo, porque o acordo só
  vira transferência com os dois "sim". Contraproposta só da IA: o técnico
  humano vendedor continua aceitando ou recusando. A multa paga a um técnico
  humano que fixou cláusula também transfere na hora. A IA comprando dos
  humanos é a #143.

#### 9.7 Pré-contrato — issue #141

Nos últimos 180 dias de contrato o jogador pode acertar com outro clube e sair
de graça. O clube atual não opina: pode renovar **antes** da assinatura, nunca
depois.

- **Mora no contrato.** `Employment.UnderContract.preContract: PreContract?`
  (`toClubId`, `toClubName`, `terms`, `effectiveFrom`). Só existe enquanto o
  contrato atual existe, e um contrato novo nasce sem ele. A assinatura grava o
  elenco do clube ATUAL, sob o mesmo lock otimista da renovação e da venda: de
  duas ações simultâneas só uma passa, e a outra relê e encontra o jogador
  comprometido (ou renovado). Uma tabela própria exigiria coordenar duas
  travas.
- **Regras puras** (`domain/rules/PreContractRules.kt`). `canSignPreContract`
  é o prazo (`today in end−180d..end`). `preContractBlocker` junta o resto: já
  assinado, elenco do comprador projetado para a data da mudança (contratos que
  vencem até lá saem, pré-contratos já assinados entram, teto de 25) e o elenco
  mínimo do clube da IA, que não repõe quem perde (#143). O técnico humano
  responde pelo próprio elenco. Os termos passam pela mesma `playerResponse` da
  compra (#138).
- **A data de início (decisão da issue).** Assinar não depende de janela.
  `preContractStart` = o primeiro dia, depois do término, em que a janela do
  comprador aceita um registro vindo do país de origem. A data cai numa janela
  por construção, em vez de a assinatura ser recusada por azar de calendário.
  No Brasil são dias (31/12 → 04/01); de um europeu que termina em 31/05 para
  um brasileiro, espera julho. Federação sem calendário: `TransferWindowClosed`
  sem data.
- **Até a data ele fica onde está.** Na virada, `contractTurnover` não libera
  nem renova quem assinou, e o alvo de tamanho da IA não o conta: a vaga já é
  de um garoto da base. Ele joga (e treina) pelo clube antigo nesse intervalo.
- **A mudança anda com o relógio.** O port `PreContractClock` (`fun interface`,
  como o `AiSellerDesk`) roda no efeito secundário `pre_contracts`, com a data
  em que o jogo entra, depois da virada e antes do prazo das propostas (a
  pendente por quem saiu expira no mesmo encaixe). `complete` lê tudo do
  estado gravado: o que falhar num encaixe é refeito no seguinte. Os dois
  elencos são gravados numa transação só, em ordem de id
  (`PreContractTransaction`). Sem taxa; conta como registro na janela (#137).
  Comprador que encheu o elenco entre a assinatura e a chegada recebe o
  jogador assim mesmo: o acordo já estava feito. Quem se aposenta na virada
  leva o pré-contrato junto.
- **Depois de assinado.** Renovação, venda rápida e proposta de terceiros
  devolvem `PreContractSigned`. O próprio clube de destino ainda pode comprar e
  antecipar a chegada, o que substitui o pré-contrato.
- **Persistência.** `V29__pre_contracts.sql`: seis colunas anuláveis em
  `players`. A mesma migration passa `players.salary` de `INT` para `BIGINT`:
  o salário oferecível vai a US$ 100 milhões (#138) e `INT` em centavos parava
  em US$ 21,4 milhões. Num pré-contrato, a falha só apareceria na chegada.
- **API e UI.** `POST /api/clubs/{id}/pre-contracts` (`{id}` é quem oferece) →
  `PreContractResult`. O `Contract` ganhou `canSignPreContract` e `preContract`
  (com quem e desde quando; os termos não são expostos). Badges no
  `ContractInfo`, botão "Pré-contrato" na página do clube, e Renovar/Vender
  desabilitados para quem já assinou.
- **Cortes.** A IA oferecendo pré-contratos fica para a #143, como a issue
  permite: precisa das mesmas prioridades de elenco da compra ativa.

#### 9.8 Transferência internacional — issue #142

Entre países valem duas regras da FIFA: a proteção de menores e o mecanismo de
solidariedade. As duas são puras (`domain/rules/InternationalTransferRules.kt`),
e "internacional" é o país dos CLUBES, não o do jogador.

- **Menor de 18 não sai do país.** `MinorInternationalTransfer(playerId,
  minAge)` em `OfferResult`, `TransferResult` e `PreContractResult`. O jogo
  **não tem exceções** (na vida real há família que se muda e fronteira). Na
  proposta vale na criação e no fechamento; no pré-contrato, a idade na
  assinatura. Para o **livre** não há clube de origem, então vale a
  nacionalidade: o menor só assina no próprio país (qualquer das duas
  nacionalidades). Sem isso, soltá-lo no mercado furaria a regra.
- **Carreira.** `Player.career: List<CareerSpell>` (`clubId`, `fromAge`,
  `untilAge?`). Em idades porque a idade só anda na virada: a diferença já é o
  número de temporadas. Muda em `signed`/`released`, e só quando o clube muda.
  Começa **vazia** para todo mundo, e vazia quer dizer "o clube atual o formou
  desde os 12": a primeira saída materializa essa passagem. Assim o jogador do
  pack não precisa de dado inventado nem a migration de backfill.
- **Solidariedade.** `solidarityShares` divide 5% da taxa pelas temporadas
  completas entre os 12 e os 23 anos. A divisão é inteira, e o resto vai para o
  formador mais recente: a soma é sempre o fundo inteiro. Sem temporada de
  formação conhecida, vale o vendedor. Venda nacional, livre do mercado e
  pré-contrato (sem taxa) não geram repasse. Diferença para a FIFA: lá os anos
  dos 12 aos 15 pesam metade; aqui todos pesam igual, como a issue pede.
- **Quem paga.** O vendedor: recebe a taxa menos o que foi para os outros. A
  parte dele, se também formou o jogador, fica no caixa e não vira repasse. O
  comprador que formou o jogador recebe a parte de volta.
- **Uma transação.** `completeTransfer` ganhou `solidarity`. Os formadores entram
  na mesma fila de locks por id crescente e são creditados por UPDATE atômico
  (`creditCash`), sem leitura prévia: um terceiro clube não faz a venda
  conflitar. O UPDATE incrementa a versão, então quem leu o caixa antes
  conflita em vez de apagar o crédito.
- **Persistência.** `V30__international_transfers.sql`: `players.career_json`
  (anulável) e a tabela `solidarity_payments`.
- **API e UI.** `GET /api/clubs/{id}/solidarity-payments` (só o dono): o que o
  clube recebeu e o que saiu das vendas dele, em um cartão da aba Finanças. O
  extrato da rodada (`RoundFinance`) não serve: não é persistido, e a venda
  acontece fora da rodada. Ao contratar, a UI avisa quando o estrangeiro passaria do
  `foreignPlayerLimit`; é só aviso, porque o limite é de escalação (#130).
- **Fora do escopo.** Compensação por formação no primeiro contrato e
  passaporte europeu.

---

## 9. Stack consolidada

| Camada | Tecnologia |
|---|---|
| Linguagem | Kotlin 2.x (JVM 21) |
| Framework | Spring Boot 3.4.x |
| Build | Gradle (Kotlin DSL) |
| Persistência | Spring Data JPA + PostgreSQL |
| Migrations | Flyway |
| Cache | Caffeine |
| Async/Stream | Kotlin Coroutines + Flow |
| Serialização | kotlinx.serialization |
| Docs API | Swagger UI (webjar) servindo o `contract/openapi.yaml` em `/swagger-ui.html` — sem springdoc: o contrato é escrito à mão e é a fonte de verdade |
| Testes (backend) | JUnit 5, kotlin.test, MockK, `kotlinx-coroutines-test` |
| Frontend | Vite + React 18 + TypeScript (strict) |
| Estilo | Tailwind CSS |
| Estado de servidor (FE) | TanStack Query v5 |
| Mocks (FE) | MSW (Mock Service Worker) |
| Contrato API | OpenAPI 3.1 em `contract/openapi.yaml` (compartilhado FE ↔ BE) |
| Tipos gerados (FE) | `openapi-typescript` → `.d.ts` |
| Testes (FE) | Vitest, React Testing Library, Playwright (E2E) |
| Empacotamento | Docker multi-stage (como no Cartola) |

> **MockK** em vez de Mockito: feito para Kotlin, lida com `final` por padrão e tem sintaxe idiomática. Vale o tempo de aprender.

---

## 10. Primeiros passos práticos

**Backend (em série):**
1. **`start.spring.io`** → Gradle Kotlin DSL, JVM 21, deps: Web, Data JPA, PostgreSQL Driver, Validation, Actuator. Adicione coroutines, MockK e o webjar do Swagger UI manualmente (o contrato é escrito à mão — sem springdoc gerando spec dos controllers).
2. Crie **primeiro o módulo `domain`** e escreva a engine + testes **antes** de qualquer controller. Isso força a separação e dá retorno rápido de aprendizado.
3. Só depois suba a camada Spring ao redor do domínio já testado.

**Frontend (em paralelo a partir do passo 2 do backend):**
1. Escrever `contract/openapi.yaml` com os 9 endpoints (não precisa de implementação).
2. `npm create vite@latest frontend -- --template react-ts` e instalar Tailwind, TanStack Query, MSW, React Router, `openapi-typescript`.
3. Construir todas as telas contra mocks MSW; trocar mock por endpoint real conforme o backend libera cada controller.

Detalhes do frontend em [`FRONTEND.md`](FRONTEND.md).

---

*Documento de planejamento — GoalFather · v1.0*
