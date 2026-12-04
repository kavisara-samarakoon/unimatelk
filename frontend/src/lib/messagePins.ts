const key = (accountId: number) => `unimatelk:message-pins:${accountId}`

export function readMessagePins(accountId: number): number[] {
  try {
    const saved = JSON.parse(localStorage.getItem(key(accountId)) ?? 'null') as { version?: unknown; rooms?: unknown } | null
    if (saved?.version !== 1 || !Array.isArray(saved.rooms)) return []
    return [...new Set(saved.rooms.filter((id): id is number => Number.isSafeInteger(id) && id > 0))]
  } catch {
    return []
  }
}

export function writeMessagePins(accountId: number, rooms: number[]): boolean {
  try {
    localStorage.setItem(key(accountId), JSON.stringify({ version: 1, rooms }))
    return true
  } catch {
    return false
  }
}
