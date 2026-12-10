import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { Component, type ReactNode } from 'react'
import type { Location } from 'react-router'
import { FluidPortrait } from './FluidPortrait'
import { cancelSunriseBloom, sunriseStart } from '../lib/sunriseBloom'
import { skipPortraitCascade } from '../motion/fluidComponents'
import '../styles/aurora-current.css'

const entry = {
  surface: '.entry',
  art: '.entry-art',
  editorial: '.entry-copy > :is(.entry-story, .entry-description), .entry-panel-heading',
  support: '.entry-benefits',
  crest: '.entry-waves',
} as const

const scenes = {
  landing: {
    surface: '.coast',
    art: '.coast-art',
    editorial: '.coast-hero-copy > :is(.coast-kicker, h1, .coast-intro)',
    support: '.coast-features',
    crest: '.coast-waves',
  },
  signin: entry,
  register: entry,
  'forgot-password': entry,
  'reset-password': entry,
  onboarding: entry,
  dashboard: {
    art: '.flow-library',
    editorial: '.flow-welcome > :is(p, h1, .flow-intro)',
    support: '.flow-lower-inner .flow-section-title > div',
    crest: '.flow-wave',
  },
  discover: { art: '.gallery-art', editorial: '.gallery-hero > div', support: '.gallery-results-heading > div' },
  connections: { art: '.circle-art', editorial: '.circle-hero > div', support: '.circle-results > h2', crest: '.circle-rim' },
  messages: { art: '.message-seaside', editorial: '.message-rail-title', support: '' },
  profile: { art: '.skybridge-artwork', editorial: '.skybridge-identity > :is(.skybridge-eyebrow, h1, .skybridge-copy)', support: '' },
  preferences: { art: '.living-artwork', editorial: '.living-editorial > :is(.living-eyebrow, h1, .living-intro)', support: '.living-workspace-head' },
  safety: { art: '.guardian-artwork', editorial: '.guardian-intro > :is(p, h1)', support: '.guardian-blocked-head > h2' },
} satisfies Record<string, { art: string; editorial: string; support: string; crest?: string; surface?: string }>

type Scene = keyof typeof scenes
type Props = { scene: Scene | null; owner: number | null; location: Location; children: ReactNode }
const duration = 1200
const easing = 'cubic-bezier(.22, 1, .36, 1)'
const existingEntrances = new Set(['flow-enter', 'flow-wave-in', 'gallery-reveal', 'circle-arrive'])

function sceneFor(pathname: string): Scene | null {
  if (pathname === '/') return 'landing'
  const section = pathname.split('/')[1]
  if (section === 'friends' || section === 'requests') return 'connections'
  return section && Object.hasOwn(scenes, section) ? section as Scene : null
}

function isWorkspace(scene: Scene) {
  return !('surface' in scenes[scene])
}

function specialMotionAvailable() {
  return typeof Element.prototype.animate === 'function' && motionEnabled() && !document.hidden
}

function animationTarget(scene: Scene) {
  const layout = scenes[scene]
  const scope = 'surface' in layout ? layout.surface : '#main-content'
  return document.querySelector<HTMLElement>(`${scope} ${layout.art}[aria-hidden="true"]`)
}

function position(value: string | undefined, freeSpace: number) {
  if (value === 'left' || value === 'top') return 0
  if (value === 'right' || value === 'bottom') return freeSpace
  if (value?.endsWith('%')) return freeSpace * Number.parseFloat(value) / 100
  return freeSpace / 2
}

// Rasterize only the already loaded decorative photograph. Never read pixels of the app,
// copy DOM nodes, fetch an image again, or persist the canvas beyond this transition.
function rasterArtwork(scene: Scene): HTMLCanvasElement | null {
  const art = animationTarget(scene)
  const image = art?.querySelector('img')
  if (!image?.complete || !image.naturalWidth) return null
  const rect = image.getBoundingClientRect()
  const left = Math.max(0, rect.left)
  const top = Math.max(0, rect.top)
  const width = Math.min(window.innerWidth, rect.right) - left
  const height = Math.min(window.innerHeight, rect.bottom) - top
  if (width < 1 || height < 1) return null

  const canvas = document.createElement('canvas')
  const density = Math.min(1, 1440 / width, 900 / height)
  canvas.width = Math.max(1, Math.round(width * density))
  canvas.height = Math.max(1, Math.round(height * density))
  const pixels = canvas.getContext('2d')
  if (!pixels) return null

  const fit = Math.max(rect.width / image.naturalWidth, rect.height / image.naturalHeight)
  const imageWidth = image.naturalWidth * fit
  const imageHeight = image.naturalHeight * fit
  const [x, y] = getComputedStyle(image).objectPosition.split(' ')
  pixels.scale(canvas.width / width, canvas.height / height)
  pixels.drawImage(image, rect.left - left + position(x, rect.width - imageWidth),
    rect.top - top + position(y, rect.height - imageHeight), imageWidth, imageHeight)
  canvas.dataset.auroraArt = ''
  canvas.setAttribute('aria-hidden', 'true')
  Object.assign(canvas.style, { left: `${left}px`, top: `${top}px`, width: `${width}px`, height: `${height}px` })
  return canvas
}

function entrance(element: Element, distance: number, milliseconds: number, delay: number, opacity = 0) {
  return element.animate([{ opacity, translate: `0 ${distance}px` }, { opacity: 1, translate: 'none' }], { duration: milliseconds, delay, easing, fill: 'backwards' })
}

function navIndicator() {
  return document.querySelector<HTMLElement>('.flow-shell .flow-nav-indicator')
}

class SceneTransition extends Component<Props, object, HTMLCanvasElement | null> {
  private stop?: () => void
  private portrait = new FluidPortrait(() => this.props.location)
  private navOrigin?: { left: number; index: string }
  private navStop?: () => void

  componentDidMount() {
    this.portrait.connect()
    const { scene, owner } = this.props
    if (scene && !isWorkspace(scene) && (scene !== 'onboarding' || owner !== null)) {
      this.play(scene, null, true)
    }
  }

  getSnapshotBeforeUpdate(previous: Props) {
    const { scene, owner, location } = this.props
    if (previous.location.key !== location.key && previous.location.pathname.startsWith('/people/')) {
      skipPortraitCascade(location.key)
    }
    if (previous.location.key !== location.key || previous.owner !== owner) {
      const indicator = navIndicator()
      const rect = indicator?.getBoundingClientRect()
      const index = indicator?.parentElement?.style.getPropertyValue('--nav-index')
      this.navOrigin = owner !== null && owner === previous.owner && rect?.width && index
        ? { left: rect.left, index }
        : undefined
      this.navStop?.()
    }
    if (previous.location.key !== location.key || previous.owner !== owner) cancelSunriseBloom()
    if (previous.owner !== owner) this.portrait.reset()
    else if (owner !== null && previous.location.key !== location.key) this.portrait.prepare(previous.location, location)
    if (previous.scene === scene) {
      if (previous.owner !== null && previous.owner !== owner) this.stop?.()
      return null
    }
    this.stop?.()
    if (!previous.scene || !scene || previous.owner !== owner ||
        isWorkspace(previous.scene) !== isWorkspace(scene) ||
        (isWorkspace(scene) && owner === null) || !specialMotionAvailable() ||
        !CSS.supports('mask-composite', 'intersect')) return null
    return rasterArtwork(previous.scene)
  }

  componentDidUpdate(previous: Props, _state: object, outgoing: HTMLCanvasElement | null) {
    this.moveNavIndicator()
    this.portrait.commit()
    const { owner, scene } = this.props
    if (!scene) return
    if (scene === previous.scene) {
      // A direct onboarding entry mounts its layout only after the existing auth guard settles.
      if (scene === 'onboarding' && previous.owner === null && owner !== null) this.play(scene, null, true)
      return
    }
    if (previous.owner !== null && previous.owner !== owner) return
    if (isWorkspace(scene) && (owner === null || !previous.scene)) return
    // Across the sign-in boundary use only the already-authorized destination.
    this.play(scene, outgoing)
  }

  private moveNavIndicator() {
    const origin = this.navOrigin
    this.navOrigin = undefined
    if (!origin) return
    const indicator = navIndicator()
    const destination = indicator?.getBoundingClientRect()
    if (!indicator?.animate || !destination?.width || !motionEnabled() ||
        indicator.parentElement?.style.getPropertyValue('--nav-index') === origin.index) return

    const animation = indicator.animate([
      { translate: `${origin.left - destination.left}px 0` }, { translate: 'none' },
    ], { duration: 500, easing: getComputedStyle(indicator).getPropertyValue('--ease-out').trim() })
    const controller = new AbortController()
    const stop = () => {
      if (controller.signal.aborted) return
      controller.abort()
      animation.cancel()
      this.navStop = undefined
    }
    this.navStop = stop
    window.addEventListener('resize', stop, { signal: controller.signal })
    document.addEventListener(motionChange, stop, { signal: controller.signal })
    document.addEventListener(sunriseStart, stop, { signal: controller.signal })
    void animation.finished.then(stop, stop)
  }

  private play(scene: Scene, outgoing: HTMLCanvasElement | null, initial = false) {
    if (!specialMotionAvailable()) return
    const layout = scenes[scene]
    const art = animationTarget(scene)
    const surface = 'surface' in layout ? art?.closest(layout.surface) : art?.closest('.flow-shell')
    const main = art?.closest('main') ?? surface?.querySelector('main')
    const image = art?.querySelector('img')
    if (!art || !image || !main || main.querySelector('[role="alert"], .banner--danger')) return

    // These finite entrances would otherwise translate the same layers twice. The Sea Wave,
    // progress ring and component feedback retain their own animations.
    for (const animation of surface?.getAnimations({ subtree: true }) ?? []) {
      if (typeof CSSAnimation !== 'undefined' && animation instanceof CSSAnimation &&
          existingEntrances.has(animation.animationName)) animation.cancel()
    }

    const firstLanding = initial && scene === 'landing'
    let firstPhoto: HTMLCanvasElement | null = null
    const animations: Animation[] = []
    const listeners = new AbortController()
    const startingTheme = document.documentElement.dataset.theme
    const observer = new MutationObserver(() => {
      if (document.documentElement.dataset.theme !== startingTheme ||
          main.querySelector('[role="alert"], .banner--danger')) stop()
    })
    const stop = () => {
      if (listeners.signal.aborted) return
      listeners.abort()
      observer.disconnect()
      for (const animation of animations) animation.cancel()
      art.removeAttribute('data-aurora-clip')
      if (scene === 'landing') surface?.removeAttribute('data-entering')
      outgoing?.remove()
      if (outgoing) outgoing.width = 0
      firstPhoto?.remove()
      if (firstPhoto) firstPhoto.width = 0
      if (this.stop === stop) this.stop = undefined
    }
    this.stop = stop

    art.dataset.auroraClip = outgoing ? 'layered' : 'incoming'
    if (scene === 'landing') surface?.setAttribute('data-entering', '')
    if (outgoing) {
      outgoing.style.zIndex = getComputedStyle(art).zIndex
      outgoing.dataset.auroraOutgoing = ''
      // The destination always covers its usual stage. Fade the source over it so
      // neither the shrinking canvas nor the destination crop opens a hard seam.
      art.after(outgoing)
      animations.push(outgoing.animate([{ opacity: 1, scale: '1' }, { opacity: 0, scale: '.98' }],
        { duration, easing, fill: 'forwards' }))
    }
    // Keep the canonical Landing image and text in the first paint at their exact bounds.
    // Animate a temporary copy of the decoded artwork within the same route-transition clock.
    const reveal = image.animate(firstLanding ? [] :
      [{ opacity: initial || outgoing ? 1 : .45, scale: '1.045' }, { opacity: 1, scale: '1' }],
      { duration, easing })
    animations.push(reveal)
    if (firstLanding) {
      void image.decode().then(() => {
        if (listeners.signal.aborted || reveal.playState === 'finished') return
        firstPhoto = rasterArtwork(scene)
        if (!firstPhoto) return
        firstPhoto.dataset.auroraFirstArt = ''
        const picture = image.closest('picture')
        if (picture) firstPhoto.style.maskImage = getComputedStyle(picture).maskImage
        art.append(firstPhoto)
        const zoom = firstPhoto.animate([{ scale: '1.045' }, { scale: '1' }], { duration, easing })
        zoom.currentTime = reveal.currentTime
        animations.push(zoom)
      }, () => { /* Leave the existing artwork fallback in place. */ })
    }

    const editorial = firstLanding ? '.coast-feature-icon' : layout.editorial
    for (const element of main.querySelectorAll(editorial)) {
      animations.push(entrance(element, 19, 840, 144, initial ? .78 : 0))
    }
    if (layout.support && !firstLanding) for (const element of main.querySelectorAll(layout.support)) {
      animations.push(entrance(element, 10, 720, 301, initial ? .78 : 0))
    }
    if ('crest' in layout) {
      const crest = surface?.querySelector(layout.crest)
      if (crest) animations.push(entrance(crest, 30, 1080, 0, .1))
    }

    const options = { capture: true, signal: listeners.signal }
    for (const event of ['pointerdown', 'focusin', 'keydown', 'wheel', 'visibilitychange', sunriseStart]) {
      document.addEventListener(event, stop, options)
    }
    window.addEventListener('resize', stop, { signal: listeners.signal })
    window.addEventListener('popstate', stop, { signal: listeners.signal })
    window.addEventListener('pagehide', stop, { signal: listeners.signal })
    document.addEventListener(motionChange, stop, { signal: listeners.signal })
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
    observer.observe(main, { childList: true, subtree: true })
    void reveal.finished.then(stop, stop)
  }

  componentWillUnmount() {
    cancelSunriseBloom()
    this.navStop?.()
    this.portrait.disconnect()
    this.stop?.()
  }

  render() {
    return this.props.children
  }
}

export function AuroraCurrent({ pathname, location, owner, children }: { pathname: string; owner: number | null; location: Location; children: ReactNode }) {
  return <SceneTransition scene={sceneFor(pathname)} location={location} owner={owner}>{children}</SceneTransition>
}
