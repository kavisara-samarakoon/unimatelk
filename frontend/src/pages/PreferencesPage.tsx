import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { FlowIcon } from '../components/FlowIcon'
import { AppShell } from '../components/AppShell'
import { Button, StatusBanner } from '../components/ui'
import { api, ApiError, countConfiguredPreferences, type PreferencesDto } from '../lib/api'
import {
  BOOLEAN_FIELDS,
  EMPTY_PREFERENCES,
  normalizePreferences,
  SCALE_FIELDS,
  validatePreferences,
} from '../lib/preferences'

import { useTheme } from '../lib/theme'
import '../styles/living-preferences.css'

const artworkSizes = 'max(100vw, 162svh)'

function GentleRhythmArtwork() {
  const theme = useTheme()
  const base = `${import.meta.env.BASE_URL}gentle-rhythm/gentle-rhythm-${theme}`
  return (
    <picture className="living-artwork" aria-hidden="true">
      <source type="image/avif" sizes={artworkSizes}
        srcSet={`${base}-768.avif 768w, ${base}-1280.avif 1280w, ${base}-1672.avif 1672w`} />
      <img alt="" src={`${base}-1280.webp`} sizes={artworkSizes}
        srcSet={`${base}-768.webp 768w, ${base}-1280.webp 1280w, ${base}-1672.webp 1672w`} />
    </picture>
  )
}

function PreferenceChoices<T extends number | boolean>({
  name, label, selected, canUnset, options, hint, disabled, onChange,
}: {
  name: keyof PreferencesDto
  label: string
  selected: T | null
  canUnset: boolean
  options: ReadonlyArray<{ label: string; value: T }>
  hint?: string
  disabled: boolean
  onChange: (value: T | null) => void
}) {
  const labelId = `living-${name}-label`
  const hintId = `living-${name}-hint`
  const choices = canUnset ? [{ label: 'Not set', value: null }, ...options] : options

  return (
    <div className={hint ? 'living-binary' : 'living-row'}>
      <p className="living-label" id={labelId}>{label}</p>
      <div className="living-choices" role="radiogroup" aria-labelledby={labelId}
        aria-describedby={hint ? hintId : undefined}>
        {choices.map(({ label: choiceLabel, value }) => (
          <label className="living-choice" key={String(value)}>
            <input type="radio" name={name} value={String(value)} checked={selected === value}
              disabled={disabled} onChange={() => onChange(value)} />
            <span>{choiceLabel}</span>
          </label>
        ))}
      </div>
      {hint && <p className="living-hint" id={hintId}>{hint}</p>}
    </div>
  )
}

const scaleChoices = SCALE_FIELDS.map((item) => ({
  ...item,
  options: item.options.map((label, index) => ({ label, value: index + 1 })),
}))

const binaryChoices = BOOLEAN_FIELDS.map((item) => ({
  ...item,
  options: [{ label: item.trueLabel, value: true }, { label: item.falseLabel, value: false }],
}))

export function PreferencesPage() {
  const navigate = useNavigate()
  const [saved, setSaved] = useState<PreferencesDto>(EMPTY_PREFERENCES)
  const [draft, setDraft] = useState<PreferencesDto>(EMPTY_PREFERENCES)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [successBanner, setSuccessBanner] = useState<string | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      try {
        const dto = await api.myPreferences(controller.signal)
        if (!controller.signal.aborted) {
          const normalized = normalizePreferences(dto)
          setSaved(normalized)
          setDraft(normalized)
        }
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setErrorBanner(err instanceof Error ? err.message : 'Unable to load preferences.')
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [navigate])

  const configuredCount = countConfiguredPreferences(draft)
  const isDirty = (Object.keys(EMPTY_PREFERENCES) as (keyof PreferencesDto)[]).some(
    (key) => draft[key] !== saved[key],
  )

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (saving) return

    const validationError = validatePreferences(draft)
    if (validationError) {
      setErrorBanner(validationError)
      setSuccessBanner(null)
      return
    }

    setSaving(true)
    setErrorBanner(null)
    setSuccessBanner(null)

    try {
      const updated = await api.updateMyPreferences(draft)
      if (updated) {
        const normalized = normalizePreferences(updated)
        setSaved(normalized)
        setDraft(normalized)
      }
      setSuccessBanner('Roommate preferences saved.')
    } catch (err) {
      setErrorBanner(err instanceof Error ? err.message : 'Could not save preferences.')
    } finally {
      setSaving(false)
    }
  }

  return (
    <AppShell title="Living preferences" hidePageHeading>
      <div className="living-preferences">
        <GentleRhythmArtwork />
        <section className="living-editorial" aria-labelledby="living-title">
          <p className="living-eyebrow">Your living rhythm</p>
          <h1 id="living-title">Living <br className="living-title-break" />preferences<span>.</span></h1>
          <p className="living-intro">Find someone who fits your everyday life and living style.</p>
          <div className="living-summary">
            {!loading && (
              <div className="living-progress" role="status">
                <svg viewBox="0 0 120 120" aria-hidden="true">
                  <circle className="living-progress-track" cx="60" cy="60" r="54" />
                  {configuredCount > 0 && (
                    <circle className="living-progress-value" cx="60" cy="60" r="54" pathLength="7"
                      strokeDasharray={`${configuredCount} 7`} transform="rotate(-90 60 60)" />
                  )}
                </svg>
                <div><strong>{configuredCount}/7</strong><span>Preferences configured</span></div>
              </div>
            )}
            <Link to="/discover" className="btn btn--secondary living-matches">
              View matches <FlowIcon name="arrow" />
            </Link>
          </div>
        </section>

        <form className="living-workspace" aria-labelledby="living-workspace-title"
          onSubmit={(event) => void handleSubmit(event)} noValidate>
          <header className="living-workspace-head">
            <h2 id="living-workspace-title">Habits &amp; household norms</h2>
            <p>Only preferences you’ve both answered count toward a match. Saved choices stay in place until updated.</p>
          </header>
          {loading ? (
            <p role="status">Loading preferences…</p>
          ) : (
            <>
              {errorBanner && <StatusBanner kind="danger"><p>{errorBanner}</p></StatusBanner>}
              {successBanner && <StatusBanner kind="success"><p>{successBanner}</p></StatusBanner>}
              <div className="living-scales">
                {scaleChoices.map((item) => (
                  <PreferenceChoices key={item.key} name={item.key} label={item.label}
                    selected={draft[item.key]} canUnset={saved[item.key] === null}
                    options={item.options} disabled={saving}
                    onChange={(value) => setDraft((prev) => ({ ...prev, [item.key]: value }))} />
                ))}
              </div>
              <div className="living-binaries">
                {binaryChoices.map((item) => (
                  <PreferenceChoices key={item.key} name={item.key} label={item.label} hint={item.hint}
                    selected={draft[item.key]} canUnset={saved[item.key] === null}
                    options={item.options} disabled={saving}
                    onChange={(value) => setDraft((prev) => ({ ...prev, [item.key]: value }))} />
                ))}
              </div>
              <div className="living-actions">
                <Button type="button" kind="ghost" disabled={!isDirty || saving} onClick={() => {
                  setDraft(saved)
                  setErrorBanner(null)
                  setSuccessBanner(null)
                }}>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5"
                    strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M21 4v5h-5m4.4-.4a9 9 0 1 0 .6 5.4" />
                  </svg>
                  Reset changes
                </Button>
                <Button type="submit" loading={saving}>
                  {saving ? 'Saving preferences…' : 'Save preferences'}
                </Button>
              </div>
            </>
          )}
        </form>
      </div>
    </AppShell>
  )
}
