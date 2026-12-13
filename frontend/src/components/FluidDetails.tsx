import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { useLayoutEffect, useRef, type ComponentPropsWithoutRef } from 'react'

export function FluidDetails({ onToggle, ...props }: ComponentPropsWithoutRef<'details'>) {
  const before = useRef<number>(undefined)
  const animation = useRef<Animation>(undefined)

  useLayoutEffect(() => {
    const cancel = () => animation.current?.cancel()
    document.addEventListener(motionChange, cancel)
    window.addEventListener('resize', cancel)
    return () => {
      cancel()
      document.removeEventListener(motionChange, cancel)
      window.removeEventListener('resize', cancel)
    }
  }, [])

  return <details {...props}
    onFocusCapture={event => {
      props.onFocusCapture?.(event)
      if (!event.currentTarget.firstElementChild?.contains(event.target)) animation.current?.cancel()
    }}
    onClickCapture={event => {
      props.onClickCapture?.(event)
      const summary = event.currentTarget.firstElementChild
      if (!event.defaultPrevented && summary?.contains(event.target as Node)) {
        before.current = event.currentTarget.getBoundingClientRect().height
      }
    }}
    onToggle={event => {
      onToggle?.(event)
      const details = event.currentTarget
      const start = before.current
      before.current = undefined
      animation.current?.cancel()
      if (start === undefined || !motionEnabled() || !details.animate) return
      const content = [...details.children].slice(1)
      const end = details.getBoundingClientRect().height
      if (Math.abs(end - start) < 1) return

      const motion = details.animate([
        { height: `${start}px`, overflow: 'clip' },
        { height: `${end}px`, overflow: 'clip' },
      ], { duration: 400, easing: getComputedStyle(details).getPropertyValue('--ease-out').trim() })
      animation.current = motion
      // If the open content changes size, release the animated height to the new intrinsic size.
      const heights = content.map(child => child.getBoundingClientRect().height)
      const resize = details.open && typeof ResizeObserver === 'function' ? new ResizeObserver(() => {
        if (content.some((child, index) => Math.abs(child.getBoundingClientRect().height - (heights[index] ?? 0)) >= 1)) motion.cancel()
      }) : null
      const changes = new MutationObserver(() => motion.cancel())
      changes.observe(details, { childList: true })
      content.forEach(child => resize?.observe(child))
      const finish = () => {
        changes.disconnect()
        resize?.disconnect()
        if (animation.current === motion) animation.current = undefined
      }
      void motion.finished.then(finish, finish)
    }}
  />
}
