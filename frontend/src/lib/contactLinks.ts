function hasControls(value: string) {
  return [...value].some(character => {
    const code = character.charCodeAt(0)
    return code <= 31 || (code >= 127 && code <= 159)
  })
}

export function normalizeWhatsapp(value: string) {
  if (hasControls(value)) return null
  const trimmed = value.trim()
  if (!/^(?:\+|00)[0-9 ().-]+$/.test(trimmed)) return null
  const number = trimmed.replace(/[ ().-]/g, '').replace(/^00/, '+')
  return /^\+[1-9][0-9]{7,14}$/.test(number) ? number : null
}

const emailPattern = /^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$/

export function normalizeContactEmail(value: string) {
  if (hasControls(value)) return null
  const trimmed = value.trim()
  if (trimmed.length > 254 || !emailPattern.test(trimmed)) return null
  const [local, domain] = trimmed.split('@')
  if (!local || !domain || local.length > 64 || local.startsWith('.') || local.endsWith('.') || local.includes('..')) return null
  return local + '@' + domain.toLowerCase()
}

const xHosts = new Set(['x.com', 'www.x.com', 'twitter.com', 'www.twitter.com'])
const xReserved = new Set([
  'about', 'account', 'ads', 'analytics', 'compose', 'download', 'explore', 'hashtag', 'help', 'home',
  'i', 'intent', 'jobs', 'login', 'logout', 'messages', 'notifications', 'oauth', 'privacy',
  'search', 'settings', 'share', 'signup', 'tos', 'topics',
])

export function normalizeXProfile(value: string) {
  const trimmed = value.trim()
  if (hasControls(value) || !/^https:\/\/[a-z.]+\/[a-z0-9_]{1,15}\/?(?:[?#].*)?$/i.test(trimmed)) return null
  try {
    const url = new URL(trimmed)
    const handle = /^\/([a-z0-9_]{1,15})\/?$/i.exec(url.pathname)?.[1]
    if (url.protocol !== 'https:' || !xHosts.has(url.hostname) || url.username || url.password || url.port
      || !handle || xReserved.has(handle.toLowerCase())) return null
    return 'https://x.com/' + handle
  } catch {
    return null
  }
}

export function phoneLink(value: string) {
  if (hasControls(value)) return null
  const number = value.replace(/[ ().-]/g, '')
  return /^\+?[0-9]{3,15}$/.test(number) ? 'tel:' + number : null
}

export function contactEmailLink(value: string) {
  const email = normalizeContactEmail(value)
  if (!email) return null
  // Preserve the domain separator and encode the local part so it cannot introduce mail headers.
  return 'mailto:' + encodeURIComponent(email).replace('%40', '@')
}

const socialHosts = {
  facebook: new Set(['facebook.com', 'www.facebook.com']),
  instagram: new Set(['instagram.com', 'www.instagram.com']),
}

export function socialProfileLink(platform: keyof typeof socialHosts, value?: string | null) {
  if (!value || value.length > 300 || hasControls(value)) return null
  const trimmed = value.trim()
  const authority = /^https:\/\/([^/?#]+)/i.exec(trimmed)?.[1]
  if (!authority || !socialHosts[platform].has(authority.toLowerCase())) return null
  // Reject syntax the browser URL parser would otherwise repair.
  if (/[\s\\<>"{}|^`]/.test(trimmed) || /%(?![0-9a-f]{2})/i.test(trimmed)) return null
  try {
    const url = new URL(trimmed)
    return url.hostname === authority.toLowerCase() ? url.href : null
  } catch {
    return null
  }
}
