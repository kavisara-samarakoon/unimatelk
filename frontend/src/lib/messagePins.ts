const key = (accountId: number) => `unimatelk:message-pins:${accountId}`

export const MAX_MESSAGE_PINS = 4

function normalizePins(rooms: readonly unknown[]): number[] {
  const pins = new Set<number>()
  for (const id of rooms) {
    if (typeof id !== 'number' || !Number.isSafeInteger(id) || id <= 0) continue
    pins.add(id)
    if (pins.size === MAX_MESSAGE_PINS) break
  }
  return [...pins]
}

export function readMessagePins(accountId: number): number[] {
  try {
    const saved = JSON.parse(localStorage.getItem(key(accountId)) ?? 'null') as { version?: unknown; rooms?: unknown } | null
    if (saved?.version !== 1 || !Array.isArray(saved.rooms)) return []
    return normalizePins(saved.rooms)
  } catch {
    return []
  }
}

export function writeMessagePins(accountId: number, rooms: number[]): boolean {
  try {
    localStorage.setItem(key(accountId), JSON.stringify({ version: 1, rooms: normalizePins(rooms) }))
    return true
  } catch {
    return false
  }
}
