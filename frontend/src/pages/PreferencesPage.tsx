import { useCoastalScroll } from '../motion/useCoastalScroll'
import { useLoadingDissolve } from '../motion/livingInterface'
import { useSegmentIndicator } from '../motion/fluidComponents'
import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { FlowIcon } from '../components/FlowIcon'
import { AppShell } from '../components/AppShell'
import { RoommateAvailabilitySettings } from '../components/RoommateAvailabilitySettings'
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
  name, label, selected, options, hint, disabled, onChange,
}: {
  name: keyof PreferencesDto
  label: string
  selected: T | null
  options: ReadonlyArray<{ label: string; value: T }>
  hint?: string
  disabled: boolean
  onChange: (value: T | null) => void
}) {
  const group = useRef<HTMLDivElement>(null)
  useSegmentIndicator(group, 'input:checked + span')
  const labelId = `living-${name}-label`
  const hintId = `living-${name}-hint`
  const choices = [{ label: 'Not set', value: null }, ...options]

  return (
    <div className={hint ? 'living-binary' : 'living-row'}>
      <p className="living-label" id={labelId}>{label}</p>
      <div ref={group} className="living-choices" role="radiogroup" aria-labelledby={labelId}
        aria-describedby={hint ? hintId : undefined}>
        {choices.map(({ label: choiceLabel, value }) => (
          <label className="living-choice" key={String(value)}>
            <input type="radio" name={name} value={String(value)} checked={selected === value}
              disabled={disabled} onChange={() => onChange(value)} />
            <span>{choiceLabel}</span>
          </label>
        ))}
      </div>
      {hint && <p className="living-hint" data-coastal-scroll id={hintId}>{hint}</p>}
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
  const [editor, setEditor] = useState<{ saved: PreferencesDto; draft: PreferencesDto } | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [loadAttempt, setLoadAttempt] = useState(0)
  const workspaceHeading = useRef<HTMLHeadingElement>(null)
  const resolvedScales = useRef<HTMLDivElement>(null)
  const resolvedBinaries = useRef<HTMLDivElement>(null)
  useLoadingDissolve(resolvedScales, !editor && !loadError, Boolean(editor))
  useCoastalScroll(resolvedBinaries, Boolean(editor))
  useLoadingDissolve(resolvedBinaries, !editor && !loadError, Boolean(editor))
  const saveRequest = useRef<AbortController | null>(null)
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
          setEditor(previous => previous ?? { saved: normalized, draft: normalized })
        }
      } catch (err) {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setLoadError(err instanceof ApiError ? err.message : 'Unable to load preferences. Try again.')
      }
    }
    void load()
    return () => controller.abort()
  }, [loadAttempt, navigate])
  useEffect(() => () => saveRequest.current?.abort(), [])

  const configuredCount = editor ? countConfiguredPreferences(editor.draft) : 0
  const changedKeys = editor
    ? (Object.keys(EMPTY_PREFERENCES) as (keyof PreferencesDto)[]).filter(
        (key) => editor.draft[key] !== editor.saved[key],
      )
    : []
  const isDirty = changedKeys.length > 0

  function editPreference<Key extends keyof PreferencesDto>(key: Key, value: PreferencesDto[Key]) {
    if (saveRequest.current) return
    setEditor(previous => previous && { ...previous, draft: { ...previous.draft, [key]: value } })
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (!editor || !isDirty || saveRequest.current) return

    const validationError = validatePreferences(editor.draft)
    if (validationError) {
      setErrorBanner(validationError)
      setSuccessBanner(null)
      return
    }

    const controller = new AbortController()
    saveRequest.current = controller
    setSaving(true)
    setErrorBanner(null)
    setSuccessBanner(null)

    try {
      const changes = Object.fromEntries(changedKeys.map(key => [key, editor.draft[key]]))
      const updated = await api.updateMyPreferences(changes, controller.signal)
      if (controller.signal.aborted) return
      if (!updated) throw new Error('The saved preferences could not be confirmed. Try again.')
      const normalized = normalizePreferences(updated)
      setEditor({ saved: normalized, draft: normalized })
      setSuccessBanner('Roommate preferences saved.')
    } catch (err) {
      if (!controller.signal.aborted && !(err instanceof DOMException && err.name === 'AbortError')) {
        setErrorBanner(err instanceof Error ? err.message : 'Could not save preferences.')
      }
    } finally {
      saveRequest.current = null
      if (!controller.signal.aborted) setSaving(false)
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
            {editor && (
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

        <div className="living-workspace">
        <RoommateAvailabilitySettings />
        <form aria-labelledby="living-workspace-title"
          onSubmit={(event) => void handleSubmit(event)} noValidate>
          <header className="living-workspace-head">
            <h2 id="living-workspace-title" ref={workspaceHeading} tabIndex={-1}>Habits &amp; household norms</h2>
            <p>Only shared answers count toward a match. Your preferences stay saved until you update them.</p>
          </header>
          {!editor ? (
            loadError ? <div className="app-stack-sm">
              <StatusBanner kind="danger"><p>{loadError}</p></StatusBanner>
              <div className="btn-row">
                <Button type="button" kind="secondary" onClick={() => {
                  workspaceHeading.current?.focus()
                  setLoadError(null)
                  setLoadAttempt(attempt => attempt + 1)
                }}>Retry</Button>
              </div>
            </div> : <p role="status">Loading preferences…</p>
          ) : (
            <>
              {errorBanner && <StatusBanner kind="danger"><p>{errorBanner}</p></StatusBanner>}
              <div className="living-scales" ref={resolvedScales}>
                {scaleChoices.map((item) => (
                  <PreferenceChoices key={item.key} name={item.key} label={item.label}
                    selected={editor.draft[item.key]}
                    options={item.options} disabled={saving}
                    onChange={(value) => editPreference(item.key, value)} />
                ))}
              </div>
              <div className="living-binaries" ref={resolvedBinaries} data-coastal-scroll-group>
                {binaryChoices.map((item) => (
                  <PreferenceChoices key={item.key} name={item.key} label={item.label} hint={item.hint}
                    selected={editor.draft[item.key]}
                    options={item.options} disabled={saving}
                    onChange={(value) => editPreference(item.key, value)} />
                ))}
              </div>
              <div className="living-actions">
                <Button type="button" kind="ghost" disabled={!isDirty || saving} onClick={() => {
                  setEditor({ ...editor, draft: editor.saved })
                  setErrorBanner(null)
                  setSuccessBanner(null)
                }}>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5"
                    strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M21 4v5h-5m4.4-.4a9 9 0 1 0 .6 5.4" />
                  </svg>
                  Reset changes
                </Button>
                {successBanner && <StatusBanner kind="success" confirmed><p>{successBanner}</p></StatusBanner>}
                <Button type="submit" disabled={!isDirty} loading={saving} successSweep={Boolean(successBanner)}>
                  {saving ? 'Saving preferences…' : 'Save preferences'}
                </Button>
              </div>
            </>
          )}
        </form>
        </div>
      </div>
    </AppShell>
  )
}
