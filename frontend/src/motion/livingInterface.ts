import { motionChange, motionEnabled } from './interfaceMotion'
import { useLayoutEffect, useRef, type RefObject } from 'react'
import { sunriseStart } from '../lib/sunriseBloom'

export const livingEase = 'cubic-bezier(.22, 1, .36, 1)'

export function playLivingMotion(element: Element | null, frames: Keyframe[], duration: number, onStop?: () => void, delay = 0) {
  if (!element?.animate || !motionEnabled() || document.hidden) return

  const animation = element.animate(frames, {
    duration, easing: livingEase, ...(delay ? { delay, fill: 'backwards' } : {}),
  })
  const listeners = new AbortController()
  const stop = () => {
    if (listeners.signal.aborted) return
    listeners.abort()
    animation.cancel()
    onStop?.()
  }
  const options = { signal: listeners.signal }
  document.addEventListener(motionChange, stop, options)
  document.addEventListener('visibilitychange', stop, options)
  document.addEventListener(sunriseStart, stop, options)
  window.addEventListener('pagehide', stop, options)
  void animation.finished.then(stop, stop)
  return stop
}

export function useLoadingDissolve(content: RefObject<HTMLElement | null>, pending: boolean, resolved: boolean) {
  const wasPending = useRef(false)
  useLayoutEffect(() => {
    const reveal = wasPending.current && resolved
    wasPending.current = pending
    const element = content.current
    if (!reveal || !element || element.contains(document.activeElement)) return

    const stop = playLivingMotion(element, [{ opacity: 0 }, { opacity: 1 }], 300)
    if (!stop) return
    element.addEventListener('focusin', stop)
    element.addEventListener('pointerdown', stop)
    return () => {
      element.removeEventListener('focusin', stop)
      element.removeEventListener('pointerdown', stop)
      stop()
    }
  }, [content, pending, resolved])
}
