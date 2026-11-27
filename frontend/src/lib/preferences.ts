import type { PreferencesDto } from './api'

export type ScaleKey =
  | 'sleepSchedule'
  | 'cleanliness'
  | 'noiseTolerance'
  | 'guests'
  | 'introvert'

export type BooleanKey = 'smokingOk' | 'drinkingOk'

export const EMPTY_PREFERENCES: PreferencesDto = {
  sleepSchedule: null,
  cleanliness: null,
  noiseTolerance: null,
  guests: null,
  smokingOk: null,
  drinkingOk: null,
  introvert: null,
}

export const SCALE_FIELDS: readonly {
  key: ScaleKey
  label: string
  lowLabel: string
  highLabel: string
  options: readonly [string, string, string, string, string]
}[] = [
  {
    key: 'sleepSchedule',
    label: 'Sleep schedule',
    lowLabel: 'Early bird',
    highLabel: 'Night owl',
    options: ['Very early', 'Early', 'Balanced', 'Late', 'Night owl'],
  },
  {
    key: 'cleanliness',
    label: 'Cleanliness standard',
    lowLabel: 'Relaxed',
    highLabel: 'Spotless',
    options: ['Relaxed', 'Casual', 'Tidy', 'Very tidy', 'Spotless'],
  },
  {
    key: 'noiseTolerance',
    label: 'Noise tolerance',
    lowLabel: 'Quiet',
    highLabel: 'Lively',
    options: ['Silent', 'Low noise', 'Moderate', 'Social', 'Lively'],
  },
  {
    key: 'guests',
    label: 'Guest frequency',
    lowLabel: 'Rarely',
    highLabel: 'Often',
    options: ['No guests', 'Rarely', 'Sometimes', 'Weekly', 'Often'],
  },
  {
    key: 'introvert',
    label: 'Social energy',
    lowLabel: 'Extroverted',
    highLabel: 'Introverted',
    options: ['Very social', 'Social', 'Balanced', 'Reserved', 'Very private'],
  },
] as const

export const BOOLEAN_FIELDS: readonly {
  key: BooleanKey
  label: string
  hint: string
  trueLabel: string
  falseLabel: string
}[] = [
  {
    key: 'smokingOk',
    label: 'Smoking tolerance',
    hint: 'Whether smoking around shared living areas is acceptable.',
    trueLabel: 'Smoking OK',
    falseLabel: 'No smoking',
  },
  {
    key: 'drinkingOk',
    label: 'Alcohol tolerance',
    hint: 'Whether occasional alcohol at home is acceptable.',
    trueLabel: 'Drinking OK',
    falseLabel: 'No drinking',
  },
] as const

export function normalizePreferences(dto?: Partial<PreferencesDto> | null): PreferencesDto {
  return {
    sleepSchedule: typeof dto?.sleepSchedule === 'number' ? dto.sleepSchedule : null,
    cleanliness: typeof dto?.cleanliness === 'number' ? dto.cleanliness : null,
    noiseTolerance: typeof dto?.noiseTolerance === 'number' ? dto.noiseTolerance : null,
    guests: typeof dto?.guests === 'number' ? dto.guests : null,
    smokingOk: typeof dto?.smokingOk === 'boolean' ? dto.smokingOk : null,
    drinkingOk: typeof dto?.drinkingOk === 'boolean' ? dto.drinkingOk : null,
    introvert: typeof dto?.introvert === 'number' ? dto.introvert : null,
  }
}

export function validatePreferences(prefs: PreferencesDto): string | null {
  for (const field of SCALE_FIELDS) {
    const val = prefs[field.key]
    if (val !== null && (!Number.isInteger(val) || val < 1 || val > 5)) {
      return `${field.label} must be between 1 and 5 or left unset.`
    }
  }
  return null
}
