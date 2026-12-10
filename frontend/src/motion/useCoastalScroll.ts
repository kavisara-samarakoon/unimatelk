import { motionChange, useMotionPreference } from './interfaceMotion'
import { useLayoutEffect, type RefObject } from 'react'
import { useLocation, useNavigationType } from 'react-router'
import { isHistoryRestoration } from './fluidComponents'
import { playLivingMotion } from './livingInterface'

// A Back navigation can return to the original "default" React Router key.
let poppedKey: string | undefined
function rememberPop(event: PopStateEvent) {
  poppedKey = event.state?.key ?? 'default'
}
window.addEventListener('popstate', rememberPop, true)
import.meta.hot?.dispose(() => window.removeEventListener('popstate', rememberPop, true))

function isVisible(element: Element) {
  const { top, bottom } = element.getBoundingClientRect()
  return top < innerHeight && bottom > 0
}

export function useCoastalScroll(scope: RefObject<HTMLElement | null>, ready = true) {
  const { key, hash } = useLocation()
  const navigation = useNavigationType()
  const preference = useMotionPreference()

  useLayoutEffect(() => {
    const root = scope.current
    if (!root || !ready || preference !== 'on' || hash || window.location.hash ||
        (navigation === 'POP' && poppedKey === key) || isHistoryRestoration(navigation, key) ||
        typeof IntersectionObserver !== 'function') return

    const targets = root.matches('[data-coastal-scroll]') ? [root] : root.querySelectorAll<HTMLElement>('[data-coastal-scroll]')
    const pending = new Set([...targets].filter(element => !isVisible(element)))
    const entering = new Set<Element>()
    const active = new Map<HTMLElement, () => void>()
    const waiting = new WeakSet<Animation>()
    const listeners = new AbortController()
    const options = { signal: listeners.signal }
    let anchorFrame = 0
    let retryFrame = 0

    function forget(element: HTMLElement) {
      pending.delete(element)
      entering.delete(element)
      observer.unobserve(element)
      active.get(element)?.()
    }

    function retry() {
      if (!retryFrame && !options.signal.aborted && entering.size) {
        retryFrame = requestAnimationFrame(reveal)
      }
    }

    function reveal() {
      retryFrame = 0
      if (anchorFrame || document.hidden) return
      const groups = new Map<Element, number>()
      for (const element of pending) {
        if (!entering.has(element) || !isVisible(element)) continue
        if (element.contains(document.activeElement)) {
          forget(element)
          continue
        }
        const portrait = document.querySelector('[data-fluid-portrait]')
        const blocking = portrait?.getAnimations({ subtree: true }) ?? []
        for (let parent: HTMLElement | null = element; parent && parent.localName !== 'main'; parent = parent.parentElement) {
          blocking.push(...parent.getAnimations())
        }
        const running = blocking.filter(animation =>
          (animation.pending || animation.playState === 'running') && Number.isFinite(animation.effect?.getComputedTiming().endTime))
        if (running.length) {
          for (const animation of running) {
            if (waiting.has(animation)) continue
            waiting.add(animation)
            void animation.finished.then(retry, retry)
          }
          continue
        }
        forget(element)

        const group = element.closest('[data-coastal-scroll-group]')
        const index = group ? groups.get(group) ?? 0 : 0
        if (group) groups.set(group, index + 1)
        const stop = playLivingMotion(element, [
          { opacity: 0, translate: '0 32px', scale: '.98' },
          { opacity: 1, translate: 'none', scale: '1' },
        ], 900, () => {
          active.delete(element)
          delete element.dataset.coastalRevealing
        }, Math.min(index, 3) * 110)
        if (stop) {
          element.dataset.coastalRevealing = ''
          active.set(element, stop)
        }
      }
    }

    const observer = new IntersectionObserver(entries => {
      for (const entry of entries) {
        if (entry.intersectionRatio >= .04) entering.add(entry.target)
        else entering.delete(entry.target)
      }
      retry()
    }, { threshold: .04 })
    for (const element of pending) {
      if (typeof element.getAnimations === 'function') observer.observe(element)
    }

    function revealUnderInteraction(event: Event) {
      if (!(event.target instanceof Element)) return
      const target = event.target.closest<HTMLElement>('[data-coastal-scroll]')
      if (!target || !root?.contains(target)) return
      if (active.has(target) && event instanceof PointerEvent && event.type === 'pointerdown' &&
          event.isTrusted && event.isPrimary && event.button === 0) {
        // Settling the reveal moves the control. Keep this native press on its original control.
        event.target.closest('a[href], button, summary')?.setPointerCapture(event.pointerId)
      }
      forget(target)
    }

    function skipAnchorViewport() {
      for (const stop of active.values()) stop()
      // Native fragment scrolling runs after the click. Leave the anchored viewport fully visible.
      cancelAnimationFrame(anchorFrame)
      anchorFrame = requestAnimationFrame(() => {
        for (const element of pending) {
          if (isVisible(element)) forget(element)
          else {
            entering.delete(element)
            observer.unobserve(element)
            observer.observe(element)
          }
        }
        anchorFrame = 0
      })
    }

    const dispose = () => {
      listeners.abort()
      observer.disconnect()
      pending.clear()
      entering.clear()
      cancelAnimationFrame(anchorFrame)
      cancelAnimationFrame(retryFrame)
      for (const stop of active.values()) stop()
    }

    root.addEventListener('focusin', revealUnderInteraction, options)
    root.addEventListener('pointerdown', revealUnderInteraction, options)
    document.addEventListener('click', event => {
      const link = event.target instanceof Element ? event.target.closest<HTMLAnchorElement>('a[href]') : null
      if (link?.hash && link.origin === location.origin && link.pathname === location.pathname &&
          link.search === location.search && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) skipAnchorViewport()
    }, options)
    window.addEventListener('hashchange', skipAnchorViewport, options)
    window.addEventListener('popstate', dispose, options)
    window.addEventListener('pagehide', dispose, options)
    document.addEventListener('visibilitychange', retry, options)
    document.addEventListener(motionChange, dispose, options)
    return dispose
  }, [scope, ready, key, hash, navigation, preference])
}
