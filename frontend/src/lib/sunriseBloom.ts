import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { flushSync } from 'react-dom'
import '../styles/sunrise-bloom.css'

export const sunriseStart = 'unimatelk:sunrise-start'

const easing = 'cubic-bezier(.22, 1, .36, 1)'
const artworkSelector = `:is(
  .coast-art, .flow-library, .gallery-art, .circle-art, .entry-art, .message-seaside,
  .skybridge-artwork, .identity-artwork, .living-artwork, .guardian-artwork
)[aria-hidden="true"] img[alt=""]`
// Only application-owned decorative files can be prepared or carried across a switch.
const artworkPath = /^(coastal-aurora\/campus|coastal-bedroom\/bedroom|coastal-library\/library|coastal-courtyard\/courtyard|coastal-terrace\/sky-terrace|seaside-gathering\/seaside|profile-skybridge\/skybridge|personal-editorial\/editorial|gentle-rhythm\/gentle-rhythm|guiding-light\/guiding-light)-(dark|light)-(\d+\.(?:avif|webp))$/
const protectedContent = '[data-portrait-card], .identity-hero, .chat-room-item, [role="log"]'
type Theme = 'light' | 'dark'
let prepared: { image: HTMLImageElement; route: string } | undefined
let cancel: (() => void) | undefined

export function cancelSunriseBloom() {
  cancel?.()
}

function applyImmediately(update: () => void) {
  const root = document.documentElement
  root.dataset.sunriseCommit = ''
  try {
    flushSync(update)
    // Resolve the destination colors before re-enabling ordinary interactive transitions.
    document.getAnimations()
  } finally {
    delete root.dataset.sunriseCommit
  }
}

function visibleArtwork() {
  const image = document.querySelector<HTMLImageElement>(artworkSelector)
  const rect = image?.getBoundingClientRect()
  return rect && rect.width && rect.height && rect.bottom > 0 && rect.top < innerHeight ? image : null
}

function publicArtwork(source: string) {
  if (!source) return
  const base = new URL(import.meta.env.BASE_URL, location.origin)
  const url = new URL(source, base)
  if (url.origin !== base.origin || url.search || url.hash || !url.pathname.startsWith(base.pathname)) return
  const [, asset, theme, rendition] = artworkPath.exec(url.pathname.slice(base.pathname.length)) ?? []
  if (asset && theme && rendition) return { url, theme, stem: base.pathname + asset, rendition }
}

function alternateArtwork({ stem, rendition }: { stem: string; rendition: string }, theme: Theme) {
  // The wide library pair has slightly different intrinsic widths.
  return `${stem}-${theme}-${rendition}`
    .replace('library-light-1672.', 'library-light-1671.').replace('library-dark-1671.', 'library-dark-1672.')
}

export function prepareSunriseArtwork() {
  if (typeof Image.prototype.decode !== 'function') return
  const route = location.pathname
  const theme: Theme = document.documentElement.dataset.theme === 'light' ? 'light' : 'dark'
  const alternate = theme === 'light' ? 'dark' : 'light'
  const controller = new AbortController()
  const prepare = () => {
    if (document.hidden || !motionEnabled() || document.documentElement.dataset.theme !== theme) return
    const image = visibleArtwork()
    const source = publicArtwork(image?.currentSrc ?? '')
    if (!image || source?.theme !== theme || prepared?.route === route) return

    const path = alternateArtwork(source, alternate)
    const preload = new Image()
    preload.fetchPriority = 'low'
    preload.decoding = 'async'
    // Retain the decoded image while this route is active.
    prepared = { image: preload, route }
    preload.src = path
    void preload.decode().catch(() => {})
    controller.abort()
  }
  document.addEventListener('load', event => {
    if (event.target instanceof HTMLImageElement && event.target.matches(artworkSelector)) prepare()
  }, { capture: true, signal: controller.signal })
  const frame = requestAnimationFrame(prepare)
  prepare()
  return () => {
    controller.abort()
    cancelAnimationFrame(frame)
    if (prepared?.route === route) prepared = undefined
  }
}

export function playSunriseBloom(control: HTMLButtonElement, theme: Theme, update: () => void) {
  cancelSunriseBloom()
  if (!motionEnabled() || document.hidden) {
    applyImmediately(update)
    return
  }

  document.dispatchEvent(new Event(sunriseStart))
  const rect = control.getBoundingClientRect()
  const x = rect.left + rect.width / 2
  const y = rect.top + rect.height / 2
  const artwork = visibleArtwork()
  const currentSource = artwork?.complete && artwork.naturalWidth ? publicArtwork(artwork.currentSrc) : undefined
  const canReveal = !document.querySelector('dialog[open], .flow-menu[data-open="true"]') &&
    !!rect.width && !!rect.height && x >= 0 && x <= innerWidth && y >= 0 && y <= innerHeight &&
    (window.visualViewport?.scale ?? 1) === 1
  const canRevealArtwork = canReveal && !!artwork?.animate &&
    !!publicArtwork(artwork.currentSrc || artwork.src) && CSS.supports('clip-path', 'circle(0px at 0px 0px)')
  const source = currentSource?.theme !== theme ? currentSource?.url : undefined
  const backdropStyle = canRevealArtwork && artwork && source ? getComputedStyle(artwork) : undefined
  const backdrop = source && backdropStyle ? { source: source.href, position: backdropStyle.objectPosition } : undefined
  const radius = Math.ceil(Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y)))

  applyImmediately(update)
  if (!control.isConnected) return
  const icon = control.querySelector('svg')?.animate?.([
    { rotate: '-35deg', scale: '.9' }, { rotate: '0deg', scale: '1' },
  ], { duration: 400, easing })
  const listeners = new AbortController()
  const options = { signal: listeners.signal, capture: true } as const
  let artworkAnimation: Animation | undefined
  let picture: HTMLPictureElement | undefined
  let observer: MutationObserver | undefined

  const stop = () => {
    if (listeners.signal.aborted) return
    listeners.abort()
    icon?.cancel()
    artworkAnimation?.cancel()
    observer?.disconnect()
    picture?.removeAttribute('data-sunrise-artwork')
    picture?.style.removeProperty('--sunrise-old-image')
    picture?.style.removeProperty('--sunrise-old-position')
    cancel = undefined
  }

  cancel = stop
  for (const event of ['pointerdown', 'keydown', 'wheel', 'scroll', 'visibilitychange']) {
    document.addEventListener(event, stop, options)
  }
  for (const event of ['resize', 'popstate', 'pagehide']) window.addEventListener(event, stop, options)
  document.addEventListener(motionChange, stop, options)

  const playArtwork = () => {
    // The destination may mount a new <picture>. The interface stays live throughout.
    const image = canRevealArtwork ? visibleArtwork() : null
    const parent = image?.parentElement
    if (!image || !(parent instanceof HTMLPictureElement) || !publicArtwork(image.currentSrc || image.src)) return
    picture = parent
    if (backdrop) {
      picture.style.setProperty('--sunrise-old-image', `url("${backdrop.source}")`)
      picture.style.setProperty('--sunrise-old-position', backdrop.position)
    }
    picture.dataset.sunriseArtwork = ''
    const { left, top } = image.getBoundingClientRect()
    const center = `${x - left}px ${y - top}px`
    artworkAnimation = image.animate([
      { clipPath: `circle(0px at ${center})` }, { clipPath: `circle(${radius}px at ${center})` },
    ], { duration: 800, easing })
    const main = document.getElementById('main-content')
    if (!main) return
    observer = new MutationObserver(records => {
      if (!parent.isConnected || main.querySelector('[role="alert"]') || records.some(record =>
        Array.from(record.removedNodes).some(node => node instanceof Element && !main.contains(node) &&
          (node.matches(protectedContent) || node.querySelector(protectedContent))))) stop()
    })
    observer.observe(main, { childList: true, subtree: true })
  }
  playArtwork()
  const animation = artworkAnimation ?? icon
  if (animation) {
    void animation.finished.then(stop, stop)
  } else {
    stop()
  }
}
