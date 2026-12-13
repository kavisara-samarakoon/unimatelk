import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { useLayoutEffect, useRef } from 'react'
import { sunriseStart } from '../lib/sunriseBloom'

type Counts = readonly [number, number?]

export function LivingNumbers({ count, secondary, format }: {
  count: number
  secondary?: number
  format: (count: number, secondary?: number) => string
}) {
  const visual = useRef<HTMLSpanElement>(null)
  const confirmed = useRef<Counts>([count, secondary])
  const displayed = useRef<Counts>([count, secondary])
  const label = format(count, secondary)

  useLayoutEffect(() => {
    const element = visual.current
    const previous = confirmed.current
    const start = displayed.current
    const end: Counts = [count, secondary]
    confirmed.current = end
    if (!element || (previous[0] === count && previous[1] === secondary) || !motionEnabled() || document.hidden) {
      displayed.current = end
      return
    }

    let frame = 0
    const started = performance.now()
    const listeners = new AbortController()
    const options = { signal: listeners.signal }
    function stop() {
      cancelAnimationFrame(frame)
      listeners.abort()
    }
    function finish() {
      stop()
      displayed.current = end
      if (element) element.textContent = label
    }
    function paint(values: Counts) {
      displayed.current = values
      if (element) {
        const text = format(...values)
        if (element.textContent !== text) element.textContent = text
      }
    }
    function update(now: number) {
      const elapsed = Math.min(1, (now - started) / 650)
      if (elapsed === 1) {
        finish()
        return
      }
      const progress = 1 - (1 - elapsed) ** 3
      const from = start[1] ?? 0
      paint([Math.round(start[0] + (count - start[0]) * progress),
        secondary === undefined ? undefined : Math.round(from + (secondary - from) * progress)])
      frame = requestAnimationFrame(update)
    }
    paint(start)
    frame = requestAnimationFrame(update)
    document.addEventListener(motionChange, finish, options)
    document.addEventListener('visibilitychange', finish, options)
    document.addEventListener(sunriseStart, finish, options)
    window.addEventListener('pagehide', finish, options)
    return stop
  }, [count, secondary, format, label])

  return <span className="living-number">
    <span className="app-sr-only">{label}</span>
    <span ref={visual} aria-hidden="true">{label}</span>
  </span>
}
