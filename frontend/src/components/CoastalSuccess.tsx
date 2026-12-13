import { useLayoutEffect, useRef } from 'react'
import { playLivingMotion } from '../motion/livingInterface'

export function CoastalCheck() {
  const icon = useRef<SVGSVGElement>(null)
  const stroke = useRef<SVGPathElement>(null)
  useLayoutEffect(() => {
    const stopIcon = playLivingMotion(icon.current, [{ opacity: 0, scale: '.88' }, { opacity: 1, scale: '1' }], 600)
    const stopStroke = playLivingMotion(stroke.current, [{ strokeDashoffset: '1' }, { strokeDashoffset: '0' }], 600)
    return () => { stopIcon?.(); stopStroke?.() }
  }, [])

  return <svg className="coastal-check" ref={icon} viewBox="0 0 12 12" aria-hidden="true" focusable="false">
    <path ref={stroke} pathLength="1" d="m2 6 2.7 2.7L10 3.5" fill="none" stroke="currentColor"
      strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
}

export function CoastalSweep() {
  const stripe = useRef<HTMLSpanElement>(null)
  useLayoutEffect(() => playLivingMotion(stripe.current, [
    { opacity: 1, translate: '-125% 0' }, { opacity: 1, translate: '340% 0' },
  ], 750), [])

  return <span className="coastal-sweep" aria-hidden="true">
    <span ref={stripe} />
  </span>
}
