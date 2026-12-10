import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import type { Location } from 'react-router'
import { sunriseStart } from '../lib/sunriseBloom'


type Route = Pick<Location, 'key' | 'pathname' | 'search'>
type Photo = { image: HTMLImageElement; url: string; x: number; y: number; width: number; height: number }
type Initials = { node: HTMLElement; text: string; color: string; font: string; centerX: number; centerY: number }
type Portrait = {
  area: HTMLElement
  node: HTMLElement
  box: DOMRect
  radius: string
  background: string
  photo?: Photo
  initials?: Initials
}
type HistoryPair = { student: number; origin: Route; profile: Route }
type Intent = { student: number; origin: Route; until: number }
type Move = { source: Portrait; target: string; forward: boolean; pair: HistoryPair; until: number }

const duration = 650
const easing = 'cubic-bezier(.22, 1, .36, 1)'
const qualificationWindow = 350
const listRoutes = new Set(['/dashboard', '/discover', '/friends', '/requests'])

function profileId(pathname: string) {
  const id = Number(/^\/people\/([1-9]\d*)$/.exec(pathname)?.[1])
  return Number.isSafeInteger(id) ? id : null
}

function address(route: Route) {
  return route.pathname + route.search
}

function side(value: string | undefined, gap: number) {
  if (value === 'top' || value === 'left') return 0
  if (value === 'bottom' || value === 'right') return gap
  if (value?.endsWith('%')) return gap * Number.parseFloat(value) / 100
  return gap / 2
}

function readPortrait(selector: string): Portrait | null {
  const area = document.querySelector<HTMLElement>(selector)
  if (!area) return null
  const node = area.querySelector<HTMLElement>('.avatar') ?? area
  const box = node.getBoundingClientRect()
  const x = box.left + box.width / 2
  const y = box.top + box.height / 2
  if (box.width < 24 || box.height < 24 || x < 0 || y < 0 || x >= innerWidth || y >= innerHeight) return null
  const overlay = document.elementFromPoint(x, y)
  if (overlay?.closest('.flow-header, .flow-nav, dialog')) return null
  const style = getComputedStyle(node)
  if (style.visibility !== 'visible') return null

  const background = node === area ? style.background : getComputedStyle(area).background
  const portrait = { area, node, box, radius: style.borderRadius, background }
  const image = node.querySelector('img')
  if (image) {
    if (!image.complete || !image.naturalWidth || !image.currentSrc) return null
    const imageBox = image.getBoundingClientRect()
    const scale = Math.max(imageBox.width / image.naturalWidth, imageBox.height / image.naturalHeight)
    const width = image.naturalWidth * scale
    const height = image.naturalHeight * scale
    const [left, top] = getComputedStyle(image).objectPosition.split(' ')
    return { ...portrait, photo: { image, url: image.currentSrc,
      x: imageBox.left - box.left + side(left, imageBox.width - width),
      y: imageBox.top - box.top + side(top, imageBox.height - height), width, height } }
  }

  const glyph = node.querySelector<HTMLElement>('.gallery-initials, .avatar > span') ??
    (node.matches('.circle-portrait') ? area.parentElement?.querySelector<HTMLElement>('.circle-initials') : null)
  const text = glyph?.textContent?.trim()
  if (!glyph || !text) return null
  const bounds = glyph.getBoundingClientRect()
  const ink = getComputedStyle(glyph)
  return { ...portrait, initials: {
    node: glyph, text, color: ink.color, font: `${ink.fontWeight} ${ink.fontSize} ${ink.fontFamily}`,
    centerX: bounds.left - box.left + bounds.width / 2, centerY: bounds.top - box.top + bounds.height / 2,
  } }
}

function compatible(source: Portrait, target: Portrait) {
  if (source.photo && target.photo) return source.photo.url === target.photo.url
  return source.initials && target.initials && source.initials.text === target.initials.text
}

function paint(portrait: Portrait) {
  const { box, photo, initials } = portrait
  const endpoint = document.createElement('div')
  endpoint.style.cssText = 'position:absolute;overflow:hidden;transform-origin:center;'
  Object.assign(endpoint.style, { left: `${box.left}px`, top: `${box.top}px`,
    width: `${box.width}px`, height: `${box.height}px`, borderRadius: portrait.radius, background: portrait.background })
  const canvas = document.createElement('canvas')
  const density = Math.min(devicePixelRatio, 2)
  canvas.width = Math.ceil(box.width * density)
  canvas.height = Math.ceil(box.height * density)
  canvas.style.cssText = 'width:100%;height:100%;display:block'
  const context = canvas.getContext('2d')
  if (!context) return null
  context.scale(canvas.width / box.width, canvas.height / box.height)
  if (photo) {
    context.drawImage(photo.image, photo.x, photo.y, photo.width, photo.height)
  } else if (initials) {
    context.font = initials.font
    context.textAlign = 'center'
    context.textBaseline = 'middle'
    context.fillStyle = initials.color
    context.fillText(initials.text, initials.centerX, initials.centerY)
  }
  endpoint.append(canvas)
  return endpoint
}

function travel(from: DOMRect, to: DOMRect) {
  const x = to.left + to.width / 2 - from.left - from.width / 2
  const y = to.top + to.height / 2 - from.top - from.height / 2
  const scale = Math.sqrt(to.width * to.height / (from.width * from.height))
  return `translate(${x}px, ${y}px) scale(${scale})`
}

export class FluidPortrait {
  private intent?: Intent
  private returnLink?: { href: string; until: number }
  private pair?: HistoryPair
  private pending?: Move
  private abort?: () => void

  constructor(private route: () => Route) {}

  connect() {
    document.addEventListener('click', this.activate, true)
  }

  disconnect() {
    document.removeEventListener('click', this.activate, true)
    this.reset()
  }

  reset() {
    this.abort?.()
    this.pending = this.intent = this.pair = this.returnLink = undefined
  }

  private activate = (event: MouseEvent) => {
    if (event.button !== 0 || event.defaultPrevented || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
    const link = event.target instanceof Element ? event.target.closest<HTMLAnchorElement>('a[href]') : null
    if (!link || link.target || link.hasAttribute('download')) return
    const { pathname, search } = new URL(link.href)
    const route = this.route()
    if (link.matches('.identity-return') && this.pair?.profile.key === route.key &&
        (pathname + search).endsWith(address(this.pair.origin))) {
      this.returnLink = { href: pathname + search, until: performance.now() + qualificationWindow }
      return
    }
    const student = Number(link.dataset.portraitLink)
    if (listRoutes.has(route.pathname) && Number.isSafeInteger(student) && student > 0 &&
        pathname.endsWith(`/people/${student}`) && link.origin === window.location.origin) {
      this.intent = { student, origin: route, until: performance.now() + qualificationWindow }
    }
  }

  prepare(previous: Route, next: Route) {
    this.abort?.()
    this.pending = undefined
    const { intent, pair, returnLink } = this
    this.intent = this.returnLink = undefined
    if (!motionEnabled() || document.hidden || typeof Element.prototype.animate !== 'function') return
    const now = performance.now()
    const student = profileId(next.pathname)
    if (student !== null && ((intent?.student === student && intent.origin.key === previous.key && intent.until >= now) ||
        (pair?.student === student && pair.origin.key === previous.key && pair.profile.key === next.key))) {
      const source = readPortrait(`[data-portrait-source="${student}"]`)
      if (source) this.pending = { source, target: `[data-portrait-profile="${student}"]`, forward: true,
        pair: { student, origin: previous, profile: next }, until: now + qualificationWindow }
      return
    }
    if (pair?.profile.key === previous.key && address(pair.origin) === address(next) &&
        (pair.origin.key === next.key || (returnLink && returnLink.until >= now && returnLink.href.endsWith(address(next))))) {
      const source = readPortrait(`[data-portrait-profile="${pair.student}"]`)
      if (source) this.pending = { source, target: `[data-portrait-source="${pair.student}"]`, forward: false,
        pair, until: now + qualificationWindow }
      return
    }
    this.pair = undefined
  }

  commit() {
    const move = this.pending
    this.pending = undefined
    if (!move) return
    const listeners = new AbortController()
    const options = { capture: true, signal: listeners.signal }
    const theme = document.documentElement.dataset.theme
    const animations: Animation[] = []
    let layer: HTMLDivElement | undefined
    let target: Portrait | null
    let allowEditorial = true
    let frame = 0
    let timer = 0

    const stop = () => {
      if (listeners.signal.aborted) return
      listeners.abort()
      observer.disconnect()
      cancelAnimationFrame(frame)
      clearTimeout(timer)
      layer?.remove()
      if (layer) for (const canvas of layer.querySelectorAll('canvas')) canvas.width = 0
      for (const animation of animations) animation.cancel()
      this.abort = undefined
    }

    const qualify = () => {
      frame = 0
      if (layer || !motionEnabled() || performance.now() > move.until) return
      target = readPortrait(move.target)
      if (!target) {
        if (document.querySelector(move.target)) allowEditorial = false
        return
      }
      if (!compatible(move.source, target)) { stop(); return }
      const shell = target.node.closest('.flow-shell')
      if (!shell) { stop(); return }
      let from: HTMLElement | null
      let to: HTMLElement | null
      try {
        from = paint(move.source)
        to = paint(target)
      } catch {
        stop()
        return
      }
      if (!from || !to) { stop(); return }

      this.pair = move.pair
      // Both crops follow the same center with uniform scales. Crossfading the crops keeps
      // facial proportions intact while the card's rectangle resolves to the profile circle.
      layer = document.createElement('div')
      layer.dataset.fluidPortrait = move.forward ? 'forward' : 'reverse'
      layer.setAttribute('aria-hidden', 'true')
      layer.inert = true
      layer.style.cssText = 'position:fixed;inset:0;z-index:10;pointer-events:none;overflow:hidden'
      layer.append(from, to)
      shell.append(layer)

      const start = travel(target.box, move.source.box)
      const finish = travel(move.source.box, target.box)
      const timing = { duration, easing, fill: 'both' as const }
      animations.push(from.animate([{ transform: 'none' }, { transform: finish }], timing),
        to.animate([{ transform: start }, { transform: 'none' }], timing),
        from.animate([{ opacity: 1 }, { opacity: 1, offset: .21 }, { opacity: 0, offset: .52 }, { opacity: 0 }], { duration, fill: 'both' }),
        to.animate([{ opacity: 0 }, { opacity: 0, offset: .21 }, { opacity: 1, offset: .52 }, { opacity: 1 }], { duration, fill: 'both' }),
        target.area.animate([{ opacity: 0 }, { opacity: 0 }], { duration, fill: 'both' }))
      if (target.initials && !target.area.contains(target.initials.node)) {
        animations.push(target.initials.node.animate([{ opacity: 0 }, { opacity: 0 }], { duration, fill: 'both' }))
      }
      if (move.forward && allowEditorial) {
        const copy = target.node.closest('.identity-hero')?.querySelector('.identity-hero-text')
        if (copy) animations.push(copy.animate([{ opacity: 0, transform: 'translateY(8px)' },
          { opacity: 1, transform: 'none' }], { duration: 375, delay: 225, easing, fill: 'backwards' }))
      }
      clearTimeout(timer)
      void animations[0]?.finished.then(stop, stop)
    }

    const refresh = () => {
      if (document.documentElement.dataset.theme !== theme || document.querySelector('.identity-state [role="alert"]')) {
        stop()
      } else if (layer) {
        const currentImage = target?.node.querySelector('img')
        if (!target?.node.isConnected || (target.photo ? currentImage !== target.photo.image ||
          currentImage.currentSrc !== target.photo.url : currentImage !== null)) stop()
      } else if (!frame) frame = requestAnimationFrame(qualify)
    }
    const observer = new MutationObserver(refresh)
    this.abort = stop
    observer.observe(document.documentElement, { attributes: true, subtree: true, childList: true,
      attributeFilter: ['data-theme', 'src', 'srcset'] })
    for (const event of ['pointerdown', 'focusin', 'keydown', 'wheel', 'visibilitychange', sunriseStart]) {
      document.addEventListener(event, stop, options)
    }
    document.addEventListener('scroll', () => { if (layer) stop(); else refresh() }, options)
    document.addEventListener('load', refresh, options)
    document.addEventListener('error', refresh, options)
    for (const event of ['resize', 'pagehide', 'popstate']) window.addEventListener(event, stop, options)
    document.addEventListener(motionChange, stop, options)
    timer = window.setTimeout(stop, Math.max(0, move.until - performance.now()))
    refresh()
  }
}
