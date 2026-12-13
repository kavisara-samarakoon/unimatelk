import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react'
import { useLocation } from 'react-router'
import { api, type RoommateAvailability } from '../lib/api'
import { Button, StatusBanner } from './ui'
import { CoastalCheck } from './CoastalSuccess'

const options = [
  { state: 'SEEKING', label: 'Seeking roommate' },
  { state: 'PAUSED', label: 'Paused' },
] as const

export function RoommateAvailabilitySettings() {
  const { hash } = useLocation()
  const heading = useRef<HTMLHeadingElement>(null)
  const form = useRef<HTMLFormElement>(null)
  const saving = useRef<AbortController | null>(null)
  const [attempt, setAttempt] = useState(0)
  const [saved, setSaved] = useState<RoommateAvailability>()
  const [draft, setDraft] = useState<RoommateAvailability>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')

  useEffect(() => {
    if (hash === '#roommate-availability') {
      heading.current?.focus({ preventScroll: true })
      heading.current?.scrollIntoView({ block: 'start' })
    }
  }, [hash])

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    async function load() {
      try {
        const { state } = await api.roommateAvailability(signal)
        if (!options.some(option => option.state === state)) throw new Error('Invalid availability response')
        if (!signal.aborted) {
          setSaved(state)
          setDraft(state)
        }
      } catch {
        if (!signal.aborted) setError('Couldn’t load roommate availability.')
      }
    }
    void load()
    return () => controller.abort()
  }, [attempt])
  useEffect(() => () => saving.current?.abort(), [])

  useLayoutEffect(() => {
    const element = form.current
    if (!element || !saved || (!notice && !error)) return
    // Respect the shell's safe-area scroll padding without moving keyboard focus.
    // WebKit can leave focus on the page container after tapping the button.
    if (document.activeElement?.contains(element) || element.contains(document.activeElement)) {
      element.querySelector('.banner')?.scrollIntoView({ block: 'nearest', behavior: 'instant' })
    }
  }, [saved, notice, error])

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!draft || draft === saved || saving.current) return
    const controller = new AbortController()
    const { signal } = controller
    saving.current = controller
    setBusy(true)
    setError('')
    setNotice('')
    try {
      const response = await api.updateRoommateAvailability(draft, signal)
      if (!signal.aborted) {
        if (response?.state !== draft) throw new Error('Unexpected availability response')
        setSaved(response.state)
        setNotice(response.state === 'PAUSED' ? 'Roommate search paused.' : 'Roommate search resumed.')
      }
    } catch {
      if (!signal.aborted) setError('Couldn’t confirm the change. Try saving again or reload to check your availability.')
    } finally {
      saving.current = null
      if (!signal.aborted) setBusy(false)
    }
  }

  return <form ref={form} className="living-availability" aria-labelledby="roommate-availability" onSubmit={event => void save(event)}>
    <header className="living-workspace-head">
      <h2 id="roommate-availability" ref={heading} tabIndex={-1}>Roommate availability</h2>
    </header>
    {saved ? <>
      <div className="living-availability-controls">
        <div className="living-choices" role="radiogroup" aria-label="Roommate search status" aria-describedby="roommate-availability-help">
          {options.map(({ state, label }) => <label key={state} className="living-choice">
            <input type="radio" name="roommate-availability" value={state} checked={draft === state}
              disabled={busy} onChange={() => { setDraft(state); setNotice(''); setError('') }} />
            <span>{label}</span>
          </label>)}
        </div>
        <Button type="submit" kind="secondary" aria-busy={busy || undefined} aria-disabled={!draft || busy || draft === saved}>
          {busy ? 'Saving…' : 'Save availability'}
        </Button>
      </div>
      <div role="status" aria-live="polite" aria-atomic="true" className={notice ? 'banner banner--success' : undefined}>
        {notice && <><CoastalCheck /><p>{notice}</p></>}
      </div>
      {error && <StatusBanner kind="danger"><p>{error}</p></StatusBanner>}
      <p className="living-hint" id="roommate-availability-help">Pause to hide from roommate search and stop suggestions and new roommate requests. Pending requests can be accepted once both students are seeking. Friends and chats stay available.</p>
    </> : error ? <>
      <StatusBanner kind="danger"><p>{error}</p></StatusBanner>
      <Button type="button" kind="secondary" onClick={() => { setError(''); setAttempt(n => n + 1) }}>Retry availability</Button>
    </>
      : <p role="status">Loading roommate availability…</p>}
  </form>
}
