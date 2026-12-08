import type { MatchComparison } from './api'

export function matchScoreLabel(match: MatchComparison, scoreSuffix = 'match') {
  if (match.matchPercent !== null) return `${match.matchPercent}% ${scoreSuffix}`
  return match.comparablePreferenceCount === 0 ? 'Insufficient preference data' : 'Limited preference data'
}

export function matchCoverageLabel(match: MatchComparison) {
  const { comparablePreferenceCount, totalPreferenceCount } = match
  const coverage = `${comparablePreferenceCount} of ${totalPreferenceCount} preferences compared`
  if (comparablePreferenceCount === totalPreferenceCount) return `${coverage} · Complete comparison`
  if (match.matchPercent !== null) return `${coverage} · Based on shared answers`
  return coverage
}
