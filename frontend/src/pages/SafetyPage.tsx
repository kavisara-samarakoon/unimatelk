import { useCoastalScroll } from '../motion/useCoastalScroll'
import { FluidDetails } from '../components/FluidDetails'
import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { AccountSecurityPanel } from '../components/AccountSecurityPanel'
import { FlowIcon } from '../components/FlowIcon'
import { Avatar, Button, StatusBanner } from '../components/ui'
import { api, ApiError, type BlockedUserCard } from '../lib/api'
import { useSession } from '../lib/session'
import { useTheme } from '../lib/theme'
import '../styles/guardian-deck.css'

const artworkSizes = 'max(100vw, 178svh)'

const guidance = [
  {
    title: 'Contact information and consent',
    body: 'Peers need an accepted connection and your contact visibility enabled to see shared details. WhatsApp, contact email and X also need individual consent. Your sign-in email is never a peer contact field.',
  },
  {
    title: 'Blocking and personal boundaries',
    body: 'A block prevents ordinary peer access in both directions across discovery, profiles, requests, messaging and protected media. Approved moderators can still access profiles and current profile photos for review. Lifting your block leaves any block the other person placed in effect and does not restore cancelled requests.',
  },
  {
    title: 'Reporting and moderation',
    body: 'Use Report on a profile or in a conversation header to submit a concern. Approved moderators review reports and decide whether action is needed.',
  },
]

function GuidingLightArtwork() {
  const theme = useTheme()
  const base = `${import.meta.env.BASE_URL}guiding-light/guiding-light-${theme}`
  return (
    <picture className="guardian-artwork" aria-hidden="true">
      <source type="image/avif" sizes={artworkSizes}
        srcSet={`${base}-768.avif 768w, ${base}-1280.avif 1280w, ${base}-1672.avif 1672w`} />
      <img alt="" src={`${base}-1280.webp`} sizes={artworkSizes}
        srcSet={`${base}-768.webp 768w, ${base}-1280.webp 1280w, ${base}-1672.webp 1672w`} />
    </picture>
  )
}

function formatDate(iso: string): string {
  const ts = Date.parse(iso)
  return Number.isNaN(ts) ? iso : new Date(ts).toLocaleDateString(undefined, {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  })
}

export function SafetyPage() {
  const session = useSession()
  const accountSecurity = session.user?.accountSecurity
  const guidanceSection = useRef<HTMLElement>(null)
  const navigate = useNavigate()
  const [blocks, setBlocks] = useState<BlockedUserCard[] | null>(null)
  const [loading, setLoading] = useState(true)
  useCoastalScroll(guidanceSection, !loading)
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [feedback, setFeedback] = useState<string | null>(null)
  const [unblockingIds, setUnblockingIds] = useState<ReadonlySet<number>>(() => new Set())
  const pending = useRef(new Set<number>())
  const revision = useRef(0)
  const lifecycle = useRef<AbortController | null>(null)

  const readBlocks = useCallback(async (signal: AbortSignal) => {
    try {
      return await api.blockedUsers(signal)
    } catch (err) {
      if (signal.aborted) return null
      if (err instanceof ApiError && err.status === 401) {
        navigate('/signin?next=%2Fsafety', { replace: true })
        return null
      }
      throw err
    }
  }, [navigate])

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    lifecycle.current = controller
    void readBlocks(signal).then((list) => {
      if (list && !signal.aborted) setBlocks(list)
    }).catch((err: unknown) => {
      if (!signal.aborted) setLoadError(err instanceof Error ? err.message : 'Unable to load blocked accounts.')
    }).finally(() => {
      if (!signal.aborted) setLoading(false)
    })
    return () => controller.abort()
  }, [readBlocks, loadAttempt])

  function retryLoad() {
    if (loading) return
    setLoadError(null)
    setLoading(true)
    setLoadAttempt((attempt) => attempt + 1)
  }

  async function handleUnblock(card: BlockedUserCard) {
    const signal = lifecycle.current?.signal
    const id = card.blockedUserId
    if (!signal || pending.current.has(id)) return
    pending.current.add(id)
    revision.current += 1
    setUnblockingIds(new Set(pending.current))
    setError(null)
    setFeedback(null)

    try {
      await api.unblockUser(id, signal)
      if (signal.aborted) return
      revision.current += 1
      setBlocks((prev) => prev?.filter((item) => item.blockedUserId !== id) ?? null)
      setFeedback(`Unblocked ${card.blockedName}. Previously declined or cancelled requests are not recreated automatically.`)
    } catch (err) {
      if (signal.aborted) return
      setError(err instanceof Error ? err.message : 'Could not unblock user.')
      const refreshRevision = ++revision.current
      try {
        const list = await readBlocks(signal)
        // An older refresh must not bring back a row removed by a later unblock.
        if (list && !signal.aborted && revision.current === refreshRevision) setBlocks(list)
      } catch {
        // Keep the last confirmed list and the original unblock error.
      }
    } finally {
      pending.current.delete(id)
      if (!signal.aborted) setUnblockingIds(new Set(pending.current))
    }
  }

  return (
    <AppShell title="Privacy & safety" hidePageHeading>
      <div className="guardian">
        <GuidingLightArtwork />
        <section className="guardian-hero" aria-labelledby="guardian-title">
          <div className="guardian-intro">
            <p className="guardian-eyebrow">Trust &amp; Safety</p>
            <h1 id="guardian-title">Privacy &amp; safety<span>.</span></h1>
            <p className="guardian-tagline">Your space. Your control.</p>
            <p className="guardian-copy">Review the accounts you’ve blocked and see how contact sharing, blocking and reporting work.</p>
            <div className="btn-row">
              <Link to="/discover" className="btn btn--secondary guardian-back">
                <FlowIcon name="arrow" /> Back to Discovery
              </Link>
              {accountSecurity && <a href="#account-security" className="btn btn--secondary guardian-back">Account security</a>}
            </div>
          </div>
        </section>

        <div className="guardian-deck">
          <section className="guardian-blocked" aria-labelledby="blocked-heading">
            <header className="guardian-blocked-head">
              <h2 id="blocked-heading"><FlowIcon name="people" /> Blocked accounts</h2>
              {blocks && <span className="guardian-count" role="status">{blocks.length} blocked</span>}
            </header>

            {loading && <p role="status" className="guardian-message">Loading blocked accounts…</p>}
            {loadError && (
              <div className="guardian-message">
                <StatusBanner kind="danger"><p>{loadError}</p></StatusBanner>
                <Button type="button" kind="secondary" size="sm" onClick={retryLoad}>Retry</Button>
              </div>
            )}
            {feedback && <StatusBanner kind="success" confirmed><p>{feedback}</p></StatusBanner>}
            {error && <StatusBanner kind="danger"><p>{error}</p></StatusBanner>}

            {blocks?.length === 0 && (
              <div className="guardian-empty">
                <span className="guardian-empty-mark" aria-hidden="true">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65">
                    <circle cx="12" cy="12" r="8.5" /><path d="m6 18 12-12" />
                  </svg>
                </span>
                <h3>No blocked accounts</h3>
                <p>Students you block will appear here.</p>
              </div>
            )}
            {blocks && blocks.length > 0 && (
              <ul className="guardian-list">
                {blocks.map((item) => {
                  const busy = unblockingIds.has(item.blockedUserId)
                  return (
                    <li key={item.blockedUserId} className="guardian-row">
                      <Avatar name={item.blockedName} />
                      <div>
                        <h3>{item.blockedName}</h3>
                        <p>Blocked on {formatDate(item.createdAt)}</p>
                      </div>
                      <Button type="button" kind="secondary" size="sm" loading={busy}
                        aria-label={`${busy ? 'Unblocking' : 'Unblock'} ${item.blockedName}`}
                        onClick={() => void handleUnblock(item)}>
                        {busy ? 'Unblocking…' : 'Unblock'}
                      </Button>
                    </li>
                  )
                })}
              </ul>
            )}
            <p className="guardian-block-help">You can block or report a student from their profile or conversation header.</p>
          </section>

          <section className="guardian-guidance" ref={guidanceSection} data-coastal-scroll-group aria-labelledby="privacy-guidance-heading">
            <h2 id="privacy-guidance-heading">
              <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7"
                strokeLinecap="round" strokeLinejoin="round">
                <path d="M12 21s7-3.5 7-10V6l-7-3-7 3v5c0 6.5 7 10 7 10Z" /><path d="m9 12 2 2 4-4" />
              </svg>
              How your privacy is protected
            </h2>
            {guidance.map(({ title, body }) => (
              <FluidDetails key={title}>
                <summary data-coastal-scroll>{title}<FlowIcon name="chevron" /></summary>
                <p>{body}</p>
              </FluidDetails>
            ))}
          </section>
        </div>
        {accountSecurity && <AccountSecurityPanel provider={accountSecurity} />}
      </div>
    </AppShell>
  )
}
