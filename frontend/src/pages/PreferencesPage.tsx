import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Button, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError, countConfiguredPreferences, type PreferencesDto } from '../lib/api'
import {
  BOOLEAN_FIELDS,
  EMPTY_PREFERENCES,
  normalizePreferences,
  SCALE_FIELDS,
  validatePreferences,
} from '../lib/preferences'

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
    <AppShell
      eyebrow="Lifestyle Matching"
      title="Roommate preferences"
      subtitle="Score how you prefer to live on a 1–5 scale, or leave unset criteria neutral."
      actions={
        <Link to="/discover" className="btn btn--secondary btn--sm">View matches</Link>
      }
    >
      {loading ? (
        <SkeletonCard />
      ) : (
        <form className="app-card app-stack" onSubmit={(event) => void handleSubmit(event)} noValidate>
          <div className="app-page-head" style={{ marginBottom: 0 }}>
            <div>
              <h2 className="app-h2">Habits &amp; household norms</h2>
              <p className="app-muted">
                {configuredCount} of 7 items configured. Unset items stay neutral until chosen; saved ratings stay intact unless updated.
              </p>
            </div>
            <span className="badge badge--accent">{configuredCount}/7 configured</span>
          </div>

          {errorBanner && (
            <StatusBanner kind="danger">
              <p>{errorBanner}</p>
            </StatusBanner>
          )}
          {successBanner && (
            <StatusBanner kind="success">
              <p>{successBanner}</p>
            </StatusBanner>
          )}

          <div className="app-stack-sm">
            {SCALE_FIELDS.map((item) => {
              const selected = draft[item.key]
              const persistedValue = saved[item.key]
              return (
                <div key={item.key} className="scale-group">
                  <div className="scale-head">
                    <span className="field-label">{item.label}</span>
                    <span className="app-caption">1 = {item.lowLabel} · 5 = {item.highLabel}</span>
                  </div>
                  <div className="scale-options" role="group" aria-label={item.label}>
                    {persistedValue === null && (
                      <button
                        type="button"
                        className="scale-pill"
                        aria-pressed={selected === null}
                        onClick={() => setDraft((prev) => ({ ...prev, [item.key]: null }))}
                      >
                        Not set
                      </button>
                    )}
                    {item.options.map((optLabel, idx) => {
                      const score = idx + 1
                      return (
                        <button
                          key={score}
                          type="button"
                          className="scale-pill"
                          aria-pressed={selected === score}
                          onClick={() => setDraft((prev) => ({ ...prev, [item.key]: score }))}
                        >
                          {score} — {optLabel}
                        </button>
                      )
                    })}
                  </div>
                </div>
              )
            })}
          </div>

          <div className="app-grid-2">
            {BOOLEAN_FIELDS.map((item) => {
              const selected = draft[item.key]
              const persistedValue = saved[item.key]
              return (
                <div key={item.key} className="scale-group">
                  <span className="field-label">{item.label}</span>
                  <span className="field-hint">{item.hint}</span>
                  <div className="scale-options" role="group" aria-label={item.label}>
                    {persistedValue === null && (
                      <button
                        type="button"
                        className="scale-pill"
                        aria-pressed={selected === null}
                        onClick={() => setDraft((prev) => ({ ...prev, [item.key]: null }))}
                      >
                        Not set
                      </button>
                    )}
                    <button
                      type="button"
                      className="scale-pill"
                      aria-pressed={selected === true}
                      onClick={() => setDraft((prev) => ({ ...prev, [item.key]: true }))}
                    >
                      {item.trueLabel}
                    </button>
                    <button
                      type="button"
                      className="scale-pill"
                      aria-pressed={selected === false}
                      onClick={() => setDraft((prev) => ({ ...prev, [item.key]: false }))}
                    >
                      {item.falseLabel}
                    </button>
                  </div>
                </div>
              )
            })}
          </div>

          <div className="btn-row" style={{ justifyContent: 'space-between' }}>
            <Button
              type="button"
              kind="ghost"
              disabled={!isDirty || saving}
              onClick={() => {
                setDraft(saved)
                setErrorBanner(null)
                setSuccessBanner(null)
              }}
            >
              Reset changes
            </Button>
            <Button type="submit" loading={saving}>
              {saving ? 'Saving preferences...' : 'Save preferences'}
            </Button>
          </div>
        </form>
      )}
    </AppShell>
  )
}
