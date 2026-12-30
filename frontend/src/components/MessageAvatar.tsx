import { useState } from 'react'
import { safeAvatarUrl } from '../lib/media'

export function MessageAvatar({ picture, name }: { picture?: string | null; name: string }) {
  const source = safeAvatarUrl(picture)
  const [failed, setFailed] = useState<string | null>(null)
  const initials = name.trim().split(/\s+/).slice(0, 2).map(part => part.charAt(0).toUpperCase()).join('') || '?'
  return <span className="message-avatar" aria-hidden="true">
    {source && failed !== source
      ? <img key={source} src={source} alt="" decoding="async" onError={() => setFailed(source)} />
      : initials}
  </span>
}
