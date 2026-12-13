import { InterfaceMotionSwitch } from './InterfaceMotionSwitch'
import { closeDecorativeDialog } from '../motion/fluidComponents'
import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { Link } from 'react-router'
import { BrandWordmark } from './ui'

const teamCredit = 'Designed & developed by UniMateLK Team'
const supportEmail = 'support@example.invalid'
const temporarySupport = supportEmail.endsWith('.invalid')

const information = {
  About: {
    title: 'About UniMateLK',
    body: <>
      <p>UniMateLK helps university students across Sri Lanka find compatible roommates and build meaningful student connections.</p>
      <p>Discover potential roommates and compare living preferences such as sleep schedules, cleanliness and noise tolerance. Send a connection request and use built-in chat once it’s accepted.</p>
      <p>Choose which contact details to share, and use blocking or reporting when you need it. We encourage respectful conversations and thoughtful decisions about who you live with.</p>
      <p><strong>{teamCredit}</strong></p>
    </>,
  },
  Privacy: {
    title: 'Privacy Policy',
    body: <>
      <p><strong>Preliminary privacy information.</strong> This summary describes how the current app works. The full policy is pending review before public release.</p>
      <h3>Account, profile and preferences</h3>
      <p>UniMateLK uses your account name and sign-in email to support your account. Profile details such as your campus, course and bio can appear to eligible signed-in students. Living preferences help compare habits for roommate discovery.</p>
      <h3>Contact information and photos</h3>
      <p>Other students need an accepted connection and your contact visibility enabled to see shared contact details. WhatsApp, your separate contact email and X also require individual sharing choices. Your sign-in email is never shared as a peer contact field.</p>
      <p>Signed-in students can see your current uploaded profile and cover photos when ordinary profile access rules allow it. Contact-sharing choices apply to contact fields and are separate from photo visibility.</p>
      <h3>Connections, messaging and safety</h3>
      <p>An accepted connection enables chat. Blocking limits peer access to profiles, discovery, requests, conversations and protected media. You can report a concern from a profile or conversation, and moderators can review reports.</p>
      <h3>Privacy enquiries</h3>
      <p>See Contact in the footer for information about privacy enquiries and the current status of the support address.</p>
    </>,
  },
  Terms: {
    title: 'Terms of Service',
    body: <>
      <p><strong>Preliminary terms.</strong> These expectations for responsible use are pending final owner and appropriate legal review before public release.</p>
      <h3>Accounts and profiles</h3>
      <p>Keep your sign-in details secure and provide accurate profile information. Use your own identity and avoid scams, impersonation and misleading listings.</p>
      <h3>Respectful interaction</h3>
      <p>Respect other students’ boundaries. Harassment, threats and abusive messages are unacceptable. If someone declines a request or asks to stop a conversation, respect that choice.</p>
      <h3>Roommate discovery and personal safety</h3>
      <p>Use recommendations as a starting point. Confirm accommodation details independently, agree on expectations before making commitments, and meet in a public place if you decide to meet in person.</p>
      <h3>Personal information and responsible use</h3>
      <p>Get permission before collecting, copying or sharing someone else’s personal information. Use requests and chat for genuine student connections and roommate enquiries. Avoid spam and using information for purposes people did not agree to.</p>
      <h3>Reporting and moderation</h3>
      <p>The app provides blocking and reporting controls. Moderators can review reports and apply account actions. Use the reporting tools in good faith and describe the concern accurately.</p>
    </>,
  },
  Contact: {
    title: 'Contact us',
    body: <>
      <h3>We're here to help.</h3>
      <p>Contact topics include general enquiries, technical issues or bug reports, account questions, and privacy or safety concerns.</p>
      {temporarySupport
        ? <p><strong>Temporary placeholder:</strong> {supportEmail}. This address does not receive messages.</p>
        : <p><a href={`mailto:${supportEmail}`}>{supportEmail}</a></p>}
      <p>Never send passwords or sensitive account credentials by email.</p>
    </>,
  },
} as const

type InformationTopic = keyof typeof information
const topics = Object.keys(information) as InformationTopic[]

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
          {topics.map(label => (
            <button type="button" key={label} aria-haspopup="dialog" onClick={(event) => {
              trigger.current = event.currentTarget
              setTopic(label)
            }}>{label}</button>
          ))}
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
