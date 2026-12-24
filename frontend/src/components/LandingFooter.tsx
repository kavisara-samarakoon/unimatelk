import { InterfaceMotionSwitch } from './InterfaceMotionSwitch'
import { closeDecorativeDialog } from '../motion/fluidComponents'
import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { Link } from 'react-router'
import { BrandWordmark } from './ui'

const teamCredit = 'Designed & developed by UniMateLK Team'
const supportEmail = 'unimatelk.official@gmail.com'

const information = {
  About: {
    title: 'About UniMateLK',
    body: <>
      <p>UniMateLK helps university students across Sri Lanka find compatible roommates and build meaningful student connections.</p>
      <p>Kavisara Samarakoon operates UniMateLK independently of universities.</p>
      <p>Discover potential roommates and compare living preferences such as sleep schedules, cleanliness and noise tolerance. Send a connection request and use built-in chat once it’s accepted.</p>
      <p>Choose which contact details to share, and use blocking or reporting when you need it. We encourage respectful conversations and thoughtful decisions about who you live with.</p>
      <p><strong>{teamCredit}</strong></p>
    </>,
  },
  Contact: {
    title: 'Contact us',
    body: <>
      <h3>We're here to help.</h3>
      <p>Contact topics include general enquiries, technical issues or bug reports, account questions, and privacy or safety concerns.</p>
      <p><a href={`mailto:${supportEmail}`}>{supportEmail}</a></p>
      <p>Never send passwords or sensitive account credentials by email.</p>
    </>,
  },
} as const

type InformationTopic = keyof typeof information
const topics = ['About', 'Privacy', 'Terms', 'Contact'] as const

function InformationDialog({ topic, onClose }: { topic: InformationTopic | null; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const close = useRef<HTMLButtonElement>(null)
  const open = topic !== null

  useEffect(() => {
    if (open && dialog.current && !dialog.current.open) {
      dialog.current.showModal()
      close.current?.focus({ preventScroll: true })
    }
  }, [open])

  function keepFocusInside(event: KeyboardEvent<HTMLDialogElement>) {
    if (event.key !== 'Tab') return
    const controls = event.currentTarget.querySelectorAll<HTMLElement>('button, a[href], [tabindex="0"]')
    const first = controls[0]
    const last = controls[controls.length - 1]
    const boundary = event.shiftKey ? first : last
    if (first && last && document.activeElement === boundary) {
      event.preventDefault()
      const next = event.shiftKey ? last : first
      next.focus()
    }
  }

  function dismissDialog() {
    closeDecorativeDialog(dialog.current)
    onClose()
  }

  return (
    <dialog ref={dialog} className="coast-info" aria-hidden={!open} aria-labelledby="coast-info-title"
      onCancel={(event) => {
        event.preventDefault()
        dismissDialog()
      }} onKeyDown={keepFocusInside}>
      {topic && <>
        <header className="coast-info-head">
          <h2 id="coast-info-title">{information[topic].title}</h2>
          <button type="button" ref={close} onClick={dismissDialog}>Close</button>
        </header>
        <div className="coast-info-body" tabIndex={0} role="region" aria-label="Information text">
          {information[topic].body}
        </div>
      </>}
    </dialog>
  )
}

export function LandingFooter() {
  const [topic, setTopic] = useState<InformationTopic | null>(null)
  const trigger = useRef<HTMLButtonElement>(null)

  function dismiss() {
    setTopic(null)
    trigger.current?.focus({ preventScroll: true })
  }

  return (
    <footer className="coast-footer">
      <div className="coast-footer-main">
        <div className="coast-footer-identity">
          <Link to="/" className="coast-brand" aria-label="UniMateLK home"><BrandWordmark /></Link>
          <p>Find your people. Share your space.</p>
        </div>
        <div className="coast-footer-links" role="group" aria-label="UniMateLK information">
          {topics.map(label => label === 'Privacy' || label === 'Terms'
            ? <a key={label} href={`${import.meta.env.BASE_URL}${label.toLowerCase()}`}>{label}</a>
            : <button type="button" key={label} aria-haspopup="dialog" onClick={(event) => {
                trigger.current = event.currentTarget
                setTopic(label)
              }}>{label}</button>)}
          <InterfaceMotionSwitch />
        </div>
      </div>
      <div className="coast-footer-meta">
        <span>© {new Date().getFullYear()} UniMateLK</span>
        <span>{teamCredit}</span>
        <span><span aria-hidden="true">🇱🇰</span> Made in Sri Lanka</span>
      </div>
      <InformationDialog topic={topic} onClose={dismiss} />
    </footer>
  )
}
