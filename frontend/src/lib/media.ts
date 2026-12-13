const MEDIA_ID = '[1-9][0-9]{0,18}'
const MEDIA_UUID = '[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}'
const MEDIA_KEY = `(?:${MEDIA_ID}|${MEDIA_UUID})`
const MEDIA_EXT = '\\.(?:jpg|jpeg|png|webp)'

const CHAT_IMAGE_PATH = new RegExp(`^/uploads/chat/${MEDIA_ID}/u${MEDIA_ID}-${MEDIA_KEY}${MEDIA_EXT}$`, 'i')
const PROFILE_IMAGE_PATH = new RegExp(
  `^/uploads/(?:profiles/${MEDIA_ID}/(?:profile|cover)-${MEDIA_KEY}|profile-${MEDIA_ID}-${MEDIA_ID}|profile_${MEDIA_ID}_${MEDIA_UUID})${MEDIA_EXT}$`,
  'i',
)

const MAX_SIGNED_LONG = 9223372036854775807n

function hasControlOrWhitespace(value: string): boolean {
  for (let i = 0; i < value.length; i += 1) {
    const code = value.charCodeAt(i)
    if (code <= 0x20 || code === 0x7f || code === 0x5c) return true
  }
  return false
}

function parseCandidateUrl(value: unknown, origin: string): URL | null {
  if (typeof value !== 'string' || !value || hasControlOrWhitespace(value)) return null
  const isRootRelative = value.startsWith('/') && !value.startsWith('//')
  const isHttp = /^https?:\/\//i.test(value)
  if (!isRootRelative && !isHttp) return null
  try {
    const url = new URL(value, origin)
    if ((url.protocol !== 'http:' && url.protocol !== 'https:') || url.username || url.password) {
      return null
    }
    return url
  } catch {
    return null
  }
}

export function safeChatAttachmentUrl(
  value: unknown,
  origin: string = typeof window !== 'undefined' ? window.location.origin : 'https://unimatelk.invalid',
): string | null {
  if (typeof value !== 'string') return null
  const url = parseCandidateUrl(value, origin)
  if (!url || url.origin !== origin || url.search || url.hash) return null
  if (/%|(?:^|\/)\.{1,2}(?:\/|$)/.test(value)) return null
  const archived = /^\/uploads\/chat-history\/[1-9]\d{0,18}\/[1-9]\d{0,18}$/.test(url.pathname)
  if (!archived && !CHAT_IMAGE_PATH.test(url.pathname)) return null
  const numericSegments = url.pathname.match(/\d+/g) ?? []
  if (numericSegments.slice(0, 2).some((segment) => BigInt(segment) > MAX_SIGNED_LONG)) {
    return null
  }
  return url.pathname
}

export function safeAvatarUrl(
  value: unknown,
  origin: string = typeof window !== 'undefined' ? window.location.origin : 'https://unimatelk.invalid',
): string | null {
  if (typeof value !== 'string') return null
  const url = parseCandidateUrl(value, origin)
  if (!url) return null
  if (url.origin !== origin) {
    return url.protocol === 'https:' ? url.href : null
  }
  if (url.search || url.hash || /%|(?:^|\/)\.{1,2}(?:\/|$)/.test(value)) {
    return null
  }
  return PROFILE_IMAGE_PATH.test(url.pathname) ? url.pathname : null
}
