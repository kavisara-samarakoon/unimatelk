import { useEffect, useRef, type MouseEvent, type PointerEvent } from 'react'
import { useLocation } from 'react-router'
import { sunriseStart } from '../lib/sunriseBloom'
import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { playLivingMotion } from '../motion/livingInterface'

const reflectionMedia = '(min-width: 60.01rem) and (hover: hover) and (pointer: fine)'
const sceneMotion = ':is([data-aurora-clip], [data-fluid-portrait], [data-sunrise-artwork], dialog[open])'

export function AuroraReflection({ menuOpen }: { menuOpen: boolean }) {
  const layer = useRef<HTMLSpanElement>(null)
  const { key } = useLocation()
  useEffect(() => {
    const clip = layer.current
    const header = clip?.parentElement
    const reflection = clip?.firstElementChild as HTMLElement | null
    if (!clip || !header || !reflection || menuOpen) return
    const media = matchMedia(reflectionMedia)
    const listeners = new AbortController()
    const options = { signal: listeners.signal }
    const account = header.querySelector('.flow-menu')
    let frame = 0
    let point: PointerEventInit
    function hide() {
      cancelAnimationFrame(frame)
      frame = 0
      clip?.removeAttribute('data-reflecting')
    }
    function paint() {
      frame = 0
      if (!clip || !reflection || document.hidden || document.querySelector(sceneMotion) ||
          account?.getAnimations().some(animation => animation.playState === 'running')) {
        hide()
        return
      }
      const bounds = clip.getBoundingClientRect()
      reflection.style.transform = `translate3d(${(point.clientX ?? 0) - bounds.left}px, ${(point.clientY ?? 0) - bounds.top}px, 0) translate(-50%, -50%)`
      clip.dataset.reflecting = ''
    }
    function move(event: globalThis.PointerEvent) {
      if ((!motionEnabled() || !media.matches) || event.pointerType === 'touch') return
      point = event
      if (!frame) frame = requestAnimationFrame(paint)
    }
    header.addEventListener('pointermove', move, { ...options, passive: true })
    header.addEventListener('pointerleave', hide, options)
    header.addEventListener('pointercancel', hide, options)
    document.addEventListener(sunriseStart, hide, options)
    document.addEventListener('visibilitychange', hide, options)
    window.addEventListener('resize', hide, options)
    window.addEventListener('pagehide', hide, options)
    media.addEventListener('change', hide, options)
    document.addEventListener(motionChange, hide, options)
    return () => { listeners.abort(); hide() }
  }, [key, menuOpen])

  return <span aria-hidden="true" className="aurora-reflection" ref={layer}><span /></span>
}

const ripples = new WeakMap<HTMLElement, () => void>()

function ripple(control: HTMLElement, press?: { clientX: number; clientY: number }) {
  ripples.get(control)?.()
  const light = control.querySelector<HTMLElement>('.coastal-ripple > span')
  if (!light || !motionEnabled()) return
  const bounds = control.getBoundingClientRect()
  const x = press ? press.clientX - bounds.left : bounds.width / 2
  const y = press ? press.clientY - bounds.top : bounds.height / 2
  const radius = Math.hypot(Math.max(x, bounds.width - x), Math.max(y, bounds.height - y))
  light.style.transformOrigin = `${x}px ${y}px`
  light.style.backgroundImage = `radial-gradient(circle ${radius}px at ${x}px ${y}px, transparent 48%, rgb(255 250 235 / 55%) 71%, transparent 96%)`
  const stop = playLivingMotion(light, [
    { transform: 'scale(.12)', opacity: .9 },
    { transform: 'scale(1)', opacity: 0 },
  ], 650, () => { ripples.delete(control); light.style.removeProperty('background-image'); light.style.removeProperty('transform-origin') })
  if (stop) ripples.set(control, stop)
}

export const coastalRipple = {
  onPointerDown(event: PointerEvent<HTMLElement>) {
    if (event.button === 0 && event.isPrimary) ripple(event.currentTarget, event)
  },
  onPointerCancel(event: PointerEvent<HTMLElement>) {
    ripples.get(event.currentTarget)?.()
  },
  onClick(event: MouseEvent<HTMLElement>) {
    if (event.detail === 0) ripple(event.currentTarget)
  },
}

export function CoastalRipple() {
  const layer = useRef<HTMLSpanElement>(null)
  useEffect(() => {
    const control = layer.current?.parentElement
    return () => { if (control) ripples.get(control)?.() }
  }, [])
  return <span aria-hidden="true" className="coastal-ripple" ref={layer}><span /></span>
}

export function CoastalProgress() {
  const line = useRef<HTMLSpanElement>(null)
  useEffect(() => {
    const element = line.current
    if (!element) return
    const listeners = new AbortController()
    const options = { signal: listeners.signal, passive: true }
    let frame = 0
    function update() {
      frame = 0
      const scroller = document.scrollingElement
      if (!element || !scroller) return
      const maximum = scroller.scrollHeight - scroller.clientHeight
      const fraction = maximum > 0 ? Math.max(0, Math.min(1, scroller.scrollTop / maximum)) : 0
      element.style.transform = `scaleX(${fraction})`
    }
    function schedule() {
      if (!frame) frame = requestAnimationFrame(update)
    }
    window.addEventListener('scroll', schedule, options)
    window.addEventListener('resize', schedule, options)
    window.addEventListener('pageshow', schedule, options)
    window.addEventListener('hashchange', schedule, options)
    const observer = typeof ResizeObserver === 'function' ? new ResizeObserver(schedule) : null
    if (element.parentElement) observer?.observe(element.parentElement)
    schedule()
    return () => {
      listeners.abort()
      observer?.disconnect()
      cancelAnimationFrame(frame)
    }
  }, [])
  return <span className="coastal-progress" aria-hidden="true" ref={line} />
}
