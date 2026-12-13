import { motionChange, motionEnabled } from './interfaceMotion'
import { useLayoutEffect, useRef, type RefObject } from 'react'
import { useLocation, useNavigationType } from 'react-router'
import { sunriseStart } from '../lib/sunriseBloom'

const initialLocationKey = window.history.state?.key ?? 'default'
let portraitReturnKey: string | undefined

export function skipPortraitCascade(key: string) {
  portraitReturnKey = key
}

export function isHistoryRestoration(navigation: string, key: string) {
  return navigation === 'POP' && (key !== initialLocationKey ||
    performance.getEntriesByType('navigation').some(entry => (entry as PerformanceNavigationTiming).type === 'back_forward'))
}

export function usePortraitCascade(scope: RefObject<HTMLElement | null>) {
  const { key } = useLocation()
  const navigation = useNavigationType()
  const seen = useRef(new Set<string>())
  const running = useRef(new Map<Element, Animation>())

  useLayoutEffect(() => {
    const animations = running.current
    const cancel = () => {
      for (const animation of animations.values()) animation.cancel()
      animations.clear()
    }
    const cancelOnInteraction = (event: Event) => {
      if (event.target instanceof Node && scope.current?.contains(event.target)) cancel()
    }
    document.addEventListener(sunriseStart, cancel)
    document.addEventListener('focusin', cancelOnInteraction)
    document.addEventListener('pointerdown', cancelOnInteraction, true)
    document.addEventListener(motionChange, cancel)
    return () => {
      cancel()
      document.removeEventListener(sunriseStart, cancel)
      document.removeEventListener('focusin', cancelOnInteraction)
      document.removeEventListener('pointerdown', cancelOnInteraction, true)
      document.removeEventListener(motionChange, cancel)
    }
  }, [key, scope])

  useLayoutEffect(() => {
    // Dashboard measures its fitted row in a layout effect. Read the entire visible batch before paint.
    const frame = requestAnimationFrame(() => {
      const restore = isHistoryRestoration(navigation, key)
      const eligible = !restore && key !== portraitReturnKey && motionEnabled() && !document.hidden
      let stagger = 0
      for (const card of scope.current?.querySelectorAll<HTMLElement>('[data-portrait-card]') ?? []) {
        const identity = card.dataset.portraitCard
        if (!identity || seen.current.has(identity)) continue
        seen.current.add(identity)
        if (!eligible || !card.animate || card.contains(document.activeElement)) continue
        const { top, bottom } = card.getBoundingClientRect()
        if (top >= innerHeight || bottom <= 0) continue
        const animation = card.animate([
          { opacity: 0, translate: '0 12px' }, { opacity: 1, translate: 'none' },
        ], { duration: 600, delay: Math.min(stagger++, 4) * 75, easing: 'cubic-bezier(.22, 1, .36, 1)', fill: 'backwards' })
        running.current.set(card, animation)
        const forget = () => { running.current.delete(card) }
        void animation.finished.then(forget, forget)
      }
    })
    return () => cancelAnimationFrame(frame)
  })
}

export function useSegmentIndicator(scope: RefObject<HTMLElement | null>, selectedSelector: string) {
  const previous = useRef<HTMLElement | null>(null)
  const moving = useRef<{ marker: HTMLElement; stop: () => void }>(undefined)

  useLayoutEffect(() => {
    const group = scope.current
    const selected = group?.querySelector<HTMLElement>(selectedSelector)
    const from = previous.current
    previous.current = selected ?? null
    if (!group || !selected || !from || from === selected) return

    const start = (moving.current?.marker ?? from).getBoundingClientRect()
    moving.current?.stop()
    const end = selected.getBoundingClientRect()
    if (!motionEnabled() || !selected.animate || !start.width || !start.height || !end.width || !end.height) return

    const style = getComputedStyle(selected)
    const bounds = group.getBoundingClientRect()
    const marker = document.createElement('span')
    marker.className = 'fluid-selection'
    marker.setAttribute('aria-hidden', 'true')
    Object.assign(marker.style, {
      left: `${end.left - bounds.left - group.clientLeft + group.scrollLeft}px`,
      top: `${end.top - bounds.top - group.clientTop + group.scrollTop}px`,
      width: `${end.width}px`,
      height: `${end.height}px`,
      backgroundColor: style.backgroundColor,
      backgroundImage: style.backgroundImage,
      border: style.border,
      borderRadius: style.borderRadius,
      boxShadow: style.boxShadow,
      opacity: style.opacity,
    })
    group.append(marker)
    selected.dataset.fluidMoving = ''
    const animation = marker.animate([
      { transform: `translate(${start.x - end.x}px,${start.y - end.y}px) scale(${start.width / end.width},${start.height / end.height})` },
      { transform: 'none' },
    ], { duration: 500, easing: style.getPropertyValue('--ease-out').trim() })
    const controller = new AbortController()
    const stop = () => {
      if (controller.signal.aborted) return
      controller.abort()
      animation.cancel()
      marker.remove()
      delete selected.dataset.fluidMoving
      moving.current = undefined
    }
    moving.current = { marker, stop }
    window.addEventListener('resize', stop, { signal: controller.signal })
    document.addEventListener(motionChange, stop, { signal: controller.signal })
    document.addEventListener(sunriseStart, stop, { signal: controller.signal })
    void animation.finished.then(stop, stop)
  })

  useLayoutEffect(() => () => moving.current?.stop(), [])
}

export function closeDecorativeDialog(dialog: HTMLDialogElement | null, returnValue?: string) {
  if (!dialog?.open) return
  if (motionEnabled() && CSS.supports('overlay', 'auto') &&
      CSS.supports('transition-behavior', 'allow-discrete')) {
    dialog.style.setProperty('--fluid-dialog-exit-height', `${dialog.offsetHeight}px`)
  }
  dialog.close(returnValue)
}
