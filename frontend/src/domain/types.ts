// Re-exporta os tipos gerados a partir de ../../contract/openapi.yaml.
// Toda a app importa daqui — se algo faltar, é porque o contrato está incompleto.
// Rode `npm run gen:api` após alterar o YAML.

import type { components } from '../api/generated'

export type Player        = components['schemas']['Player']
// Contrato do vínculo (issue #136)
export type Contract      = components['schemas']['Contract']
export type Availability  = components['schemas']['Availability']
export type Club          = components['schemas']['Club']
// País e nacionalidade (issue #123)
export type Country       = components['schemas']['Country']
export type Confederation = components['schemas']['Confederation']
export type Lineup        = components['schemas']['Lineup']
export type Formation     = components['schemas']['Formation']
export type Posture       = components['schemas']['Posture']
export type StreamSpeed   = components['schemas']['StreamSpeed']
export type Position      = components['schemas']['Position']
export type MarketEntry   = components['schemas']['MarketEntry']
export type MarketPage    = components['schemas']['MarketPage']
export type MarketSort    = components['schemas']['MarketSort']
export type Standings     = components['schemas']['Standings']
export type StandingRow   = components['schemas']['StandingRow']
// Faixa da posição na tabela (issue #128)
export type TableZone     = components['schemas']['TableZone']
export type MatchEvent    = components['schemas']['MatchEvent']
export type MatchStats    = components['schemas']['MatchStats']
export type TeamStats     = components['schemas']['TeamStats']
export type TransferResult = components['schemas']['TransferResult']
export type ErrorResponse = components['schemas']['ErrorResponse']
export type Round         = components['schemas']['Round']
export type RoundMatch    = components['schemas']['RoundMatch']
export type RoundStatus   = components['schemas']['RoundStatus']
export type RoundStage    = components['schemas']['RoundStage']
// Calendário semanal (issue #125).
export type Matchday      = components['schemas']['Matchday']
export type Slot          = components['schemas']['Slot']
export type Calendar      = components['schemas']['Calendar']
export type NextMatch     = components['schemas']['NextMatch']
export type RoundEvent    = components['schemas']['RoundEvent']
export type RoundFinance  = components['schemas']['RoundFinance']
export type Retirement    = components['schemas']['Retirement']
export type YouthPromotion = components['schemas']['YouthPromotion']
// Treino semanal (issue #58)
export type TrainingFocus     = components['schemas']['TrainingFocus']
export type TrainedAttribute  = components['schemas']['TrainedAttribute']
export type TrainingReport    = components['schemas']['TrainingReport']
export type TrainingEvent     = components['schemas']['TrainingEvent']
export type ReadinessStatus = components['schemas']['ReadinessStatus']

// Histórico de temporadas + carreira do técnico (issue #60)
export type SeasonRecord    = components['schemas']['SeasonRecord']
export type SeasonStanding  = components['schemas']['SeasonStanding']
export type SeasonTopScorer = components['schemas']['SeasonTopScorer']
export type ClubCareer      = components['schemas']['ClubCareer']
export type CareerCampaign  = components['schemas']['CareerCampaign']

// Copa mata-mata (issue #61)
export type Cup           = components['schemas']['Cup']
export type CupStage      = components['schemas']['CupStage']
export type CupTie        = components['schemas']['CupTie']
export type CupClub       = components['schemas']['CupClub']
export type CupPhaseInfo  = components['schemas']['CupPhaseInfo']
export type CupLeg        = components['schemas']['CupLeg']
export type CupLegs       = components['schemas']['CupLegs']
export type CupLegScore   = components['schemas']['CupLegScore']
export type PenaltyScore  = components['schemas']['PenaltyScore']

// --- #132 Libertadores ---
export type Libertadores       = components['schemas']['Libertadores']
export type ContinentalGroup   = components['schemas']['ContinentalGroup']
export type GroupFixture       = components['schemas']['GroupFixture']
export type ContinentalTitle   = components['schemas']['ContinentalTitle']

// Diretoria — meta da temporada, confiança e demissão (issue #62)
export type BoardObjective = components['schemas']['BoardObjective']
export type BoardMood      = components['schemas']['BoardMood']
export type BoardStatus    = components['schemas']['BoardStatus']
export type BoardVerdict   = components['schemas']['BoardVerdict']
export type BoardReview    = components['schemas']['BoardReview']
export type Dismissal      = components['schemas']['Dismissal']

// Propostas de transferência entre técnicos (issue #63)
export type TransferOffer       = components['schemas']['TransferOffer']
export type OfferStatus         = components['schemas']['OfferStatus']
export type ExpiryReason        = components['schemas']['ExpiryReason']
export type SquadViolation      = components['schemas']['SquadViolation']
export type TransferOfferResult = components['schemas']['TransferOfferResult']
export type CreateOfferRequest  = components['schemas']['CreateOfferRequest']

// --- #137 Janelas de transferência ---
export type TransferWindowStatus = components['schemas']['TransferWindowStatus']
export type TransferWindowScope  = components['schemas']['TransferWindowScope']
export type RegistrationLimit    = components['schemas']['RegistrationLimit']

// --- #138 Termos pessoais e renovação ---
export type ContractOffer  = components['schemas']['ContractOffer']
export type RefusalReason  = components['schemas']['RefusalReason']
export type PlayerRefused  = components['schemas']['PlayerRefused']
export type RenewalResult  = components['schemas']['RenewalResult']
// Pré-contrato (issue #141).
export type PreContract        = components['schemas']['PreContract']
export type PreContractRequest = components['schemas']['PreContractRequest']
export type PreContractResult  = components['schemas']['PreContractResult']
// Transferência internacional (issue #142).
export type MinorInternationalTransfer = components['schemas']['MinorInternationalTransfer']
export type SolidarityPayment          = components['schemas']['SolidarityPayment']

// Auth (issue #18) + seleção de clube (issue #19)
export type AuthUser        = components['schemas']['AuthUser']
export type AuthResponse    = components['schemas']['AuthResponse']
export type RegisterRequest = components['schemas']['RegisterRequest']
export type LoginRequest    = components['schemas']['LoginRequest']
export type AvailableClub   = components['schemas']['AvailableClub']

// Mundo do onboarding país → liga → clube (issue #131)
export type WorldCountry    = components['schemas']['WorldCountry']
export type WorldLeague     = components['schemas']['WorldLeague']

// --- #134 Seleções ---
export type FifaWindowSummary     = components['schemas']['FifaWindowSummary']
export type FifaWindowStatus      = components['schemas']['FifaWindowStatus']
export type CalledUpPlayer        = components['schemas']['CalledUpPlayer']
export type ClubCallUps           = components['schemas']['ClubCallUps']
export type NationalMatch         = components['schemas']['NationalMatch']
export type NationalMatchKind     = components['schemas']['NationalMatchKind']
export type NationalTableRow      = components['schemas']['NationalTableRow']
export type QualifiersTable       = components['schemas']['QualifiersTable']
export type NationalTeamsOverview = components['schemas']['NationalTeamsOverview']

// Navegação pelo mundo: competições e calendário do clube (issue #133)
export type CompetitionSummary    = components['schemas']['CompetitionSummary']
export type CompetitionDetail     = components['schemas']['CompetitionDetail']
export type CompetitionFormatType = components['schemas']['CompetitionFormatType']
export type CompetitionKindType   = components['schemas']['CompetitionKindType']
export type Tiebreaker            = components['schemas']['Tiebreaker']
export type CompetitionMatchday   = components['schemas']['CompetitionMatchday']
export type CompetitionScorer     = components['schemas']['CompetitionScorer']
export type ScheduleWeek          = components['schemas']['ScheduleWeek']
export type ClubSchedule          = components['schemas']['ClubSchedule']
