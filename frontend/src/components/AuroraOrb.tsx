import { useLayoutEffect, useRef } from 'react'
import { useLocation } from 'react-router'
import { sunriseStart } from '../lib/sunriseBloom'
import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import '../styles/aurora-orb.css'

const desktopMotion = '(min-width: 60.01rem) and (hover: hover) and (pointer: fine)'
const textEntry = ':is(input:not([type="checkbox"], [type="radio"], [type="range"], [type="button"], [type="submit"], [type="reset"], [type="file"]), textarea, select, [contenteditable]:not([contenteditable="false"]), [role="textbox"])'
const protectedRegion = `${textEntry}, a, button, label, video, .flow-peer, .gallery-tile, .circle-card`
const sceneBlockers = '[data-aurora-clip], [data-fluid-portrait], [data-sunrise-artwork], dialog[open]'

export function AuroraOrb() {
  const layer = useRef<HTMLSpanElement>(null)
  const { key, pathname } = useLocation()
  const eligible = !/^\/admin\/?$/i.test(pathname)

  useLayoutEffect(() => {
    const orb = layer.current
    if (!eligible || !orb) return
    const media = matchMedia(desktopMotion)
    const controller = new AbortController()
    const options = { signal: controller.signal }
    let frame = 0
    let x = 0
    let y = 0

    function hide() {
      cancelAnimationFrame(frame)
      frame = 0
      orb?.removeAttribute('data-visible')
      orb?.removeAttribute('data-following')
    }

    function suspend() {
      hide()
      if (orb) orb.dataset.suspended = ''
    }

    function paint() {
      frame = 0
      if (!orb || (!motionEnabled() || !media.matches) || document.hidden || !document.hasFocus()) return
      if (document.querySelector(sceneBlockers)) {
        suspend()
        return
      }
      delete orb.dataset.suspended
      if (orb.hasAttribute('data-visible') && !orb.hasAttribute('data-following')) orb.dataset.following = ''
      orb.style.transform = `translate3d(${x}px, ${y}px, 0) translate(-50%, -50%)`
      if (!orb.hasAttribute('data-visible')) orb.dataset.visible = ''
    }

    function move(event: PointerEvent) {
      if (event.target instanceof Element && event.target.closest('.flow-header')) {
        suspend()
        return
      }
      if ((!motionEnabled() || !media.matches) || event.pointerType === 'touch' || event.buttons ||
          !(event.target instanceof Element) || event.target.closest(protectedRegion) ||
          document.activeElement?.closest(textEntry) || !document.getSelection()?.isCollapsed) {
        hide()
        return
      }
      x = event.clientX
      y = event.clientY
      if (!frame) frame = requestAnimationFrame(paint)
    }

    function leave(event: PointerEvent) {
      if (event.relatedTarget === null) hide()
    }

    function onSelection() {
      if (!document.getSelection()?.isCollapsed) suspend()
    }

    document.addEventListener('pointermove', move, { ...options, passive: true })
    document.addEventListener('pointerout', leave, options)
    document.addEventListener('pointerdown', suspend, { ...options, passive: true })
    document.addEventListener('pointercancel', hide, options)
    document.addEventListener('focusin', suspend, options)
    document.addEventListener('selectionchange', onSelection, options)
    document.addEventListener(sunriseStart, suspend, options)
    document.addEventListener('visibilitychange', suspend, options)
    window.addEventListener('blur', hide, options)
    window.addEventListener('pagehide', suspend, options)
    media.addEventListener('change', suspend, options)
    document.addEventListener(motionChange, suspend, options)
    return () => { controller.abort(); suspend() }
  }, [eligible, key])

  return eligible ? <span className="aurora-orb-viewport" aria-hidden="true">
    <span className="aurora-orb" aria-hidden="true" ref={layer} />
  </span> : null
}
