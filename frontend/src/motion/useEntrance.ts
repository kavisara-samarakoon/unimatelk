import { useEffect, useRef } from 'react'

export function useEntrance<T extends HTMLElement>() {
  const scene = useRef<T>(null)

  useEffect(() => {
    const element = scene.current
    if (!element) return
    const reduced = matchMedia('(prefers-reduced-motion: reduce)')
    if (reduced.matches || document.hidden) return

    const frame = requestAnimationFrame(() => { element.dataset.entering = '' })
    function settle() {
      cancelAnimationFrame(frame)
      delete element!.dataset.entering
    }
    function handleVisibility() {
      if (document.hidden) settle()
    }
    reduced.addEventListener('change', settle)
    document.addEventListener('visibilitychange', handleVisibility)
    window.addEventListener('pagehide', settle)
    return () => {
      settle()
      reduced.removeEventListener('change', settle)
      document.removeEventListener('visibilitychange', handleVisibility)
      window.removeEventListener('pagehide', settle)
    }
  }, [])

  return scene
}
