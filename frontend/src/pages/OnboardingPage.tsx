import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { BrandWordmark, Button, Field, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import {
  BOOLEAN_FIELDS,
  EMPTY_PREFERENCES,
  normalizePreferences,
  SCALE_FIELDS,
} from '../lib/preferences'
import { LogoutFeedback, useSession } from '../lib/session'

const QUICK_SCALES = SCALE_FIELDS.slice(0, 2) // Sleep schedule & cleanliness

export function OnboardingPage() {
  const session = useSession()
  const navigate = useNavigate()

  const [campus, setCampus] = useState('')
  const [degree, setDegree] = useState('')
  const [yearOfStudy, setYearOfStudy] = useState('1')
  const [gender, setGender] = useState('')
  const [genderPreference, setGenderPreference] = useState('ANY')
  const [moveInMonth, setMoveInMonth] = useState('')
  const [prefs, setPrefs] = useState(EMPTY_PREFERENCES)

  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})

  useEffect(() => {
    document.title = 'Complete setup — UniMateLK'
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    async function loadExisting() {
      try {
        const [profile, savedPrefs] = await Promise.all([
          api.myProfile(controller.signal),
          api.myPreferences(controller.signal),
        ])
        if (controller.signal.aborted) return
        setCampus(profile.campus ?? '')
        setDegree(profile.degree ?? '')
        setYearOfStudy(String(profile.yearOfStudy ?? 1))
        setGender(profile.gender ?? '')
        setGenderPreference(profile.genderPreference || 'ANY')
        setMoveInMonth(profile.moveInMonth ?? '')
        setPrefs(normalizePreferences(savedPrefs))
      } catch (error) {
        if (error instanceof DOMException && error.name === 'AbortError') return
        if (error instanceof ApiError && error.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setErrorBanner(error instanceof Error ? error.message : 'Unable to load onboarding details.')
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void loadExisting()
    return () => controller.abort()
  }, [navigate])

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (saving) return

    const nextErrors: Record<string, string> = {}
    if (!campus.trim()) nextErrors.campus = 'Enter your university or campus.'
    if (!degree.trim()) nextErrors.degree = 'Enter your degree or programme.'
    if (!gender) nextErrors.gender = 'Select your gender.'
    const parsedYear = Number(yearOfStudy)
    if (!Number.isInteger(parsedYear) || parsedYear < 1 || parsedYear > 10) {
      nextErrors.yearOfStudy = 'Study year must be between 1 and 10.'
    }

    setFieldErrors(nextErrors)
    if (Object.keys(nextErrors).length > 0) {
      setErrorBanner('Please complete the required profile fields.')
      return
    }

    setSaving(true)
    setErrorBanner(null)

    try {
      await api.updateMyProfile({
        campus: campus.trim(),
        degree: degree.trim(),
        yearOfStudy: parsedYear,
        gender,
        genderPreference: genderPreference || 'ANY',
        moveInMonth: moveInMonth.trim() || undefined,
      })

      const hasPrefUpdate =
        prefs.sleepSchedule !== null
        || prefs.cleanliness !== null
        || prefs.smokingOk !== null
        || prefs.drinkingOk !== null

      if (hasPrefUpdate) {
        await api.updateMyPreferences({
          sleepSchedule: prefs.sleepSchedule,
          cleanliness: prefs.cleanliness,
          smokingOk: prefs.smokingOk,
          drinkingOk: prefs.drinkingOk,
        })
      }

      navigate('/dashboard', { replace: true })
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.fieldErrors) setFieldErrors(error.fieldErrors)
        setErrorBanner(error.message)
      } else {
        setErrorBanner('Could not save your setup details.')
      }
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="auth-shell">
      <a className="app-skip" href="#main-content">Skip to main content</a>

      <header className="auth-header">
        <Link to="/dashboard" className="app-brand">
          <BrandWordmark />
        </Link>
        <div className="btn-row">
          <Link to="/dashboard" className="btn btn--ghost btn--sm">Skip to dashboard</Link>
          <Button type="button" kind="secondary" size="sm" onClick={() => void session.logout()}>
            Sign out
          </Button>
        </div>
      </header>

      <main id="main-content" className="auth-main" tabIndex={-1}>
        <section className="auth-card auth-card--wide" aria-labelledby="onboarding-title">
          <div>
            <p className="app-eyebrow">Step 1 of 2 — Setup</p>
            <h1 id="onboarding-title" className="auth-title">Set up your student profile</h1>
            <p className="app-lead">
              Add your campus and study details so roommate discovery matches the right students.
            </p>
          </div>

          <LogoutFeedback dismissible />
          {errorBanner && (
            <StatusBanner kind="danger">
              <p>{errorBanner}</p>
            </StatusBanner>
          )}

          {loading ? (
            <SkeletonCard />
          ) : (
            <form className="app-stack" onSubmit={(event) => void handleSubmit(event)} noValidate>
              <div className="field-grid">
                <Field label="Campus / University" htmlFor="onb-campus" error={fieldErrors.campus}>
                  <input
                    id="onb-campus"
                    className="input"
                    maxLength={120}
                    placeholder="e.g. University of Colombo"
                    aria-invalid={Boolean(fieldErrors.campus) || undefined}
                    value={campus}
                    onChange={(event) => setCampus(event.target.value)}
                  />
                </Field>

                <Field label="Degree / Programme" htmlFor="onb-degree" error={fieldErrors.degree}>
                  <input
                    id="onb-degree"
                    className="input"
                    maxLength={200}
                    placeholder="e.g. Software Engineering"
                    aria-invalid={Boolean(fieldErrors.degree) || undefined}
                    value={degree}
                    onChange={(event) => setDegree(event.target.value)}
                  />
                </Field>

                <Field label="Year of study" htmlFor="onb-year" error={fieldErrors.yearOfStudy}>
                  <select
                    id="onb-year"
                    className="select"
                    value={yearOfStudy}
                    onChange={(event) => setYearOfStudy(event.target.value)}
                  >
                    {[1, 2, 3, 4, 5, 6].map((year) => (
                      <option key={year} value={String(year)}>Year {year}</option>
                    ))}
                  </select>
                </Field>

                <Field label="Gender" htmlFor="onb-gender" error={fieldErrors.gender}>
                  <select
                    id="onb-gender"
                    className="select"
                    aria-invalid={Boolean(fieldErrors.gender) || undefined}
                    value={gender}
                    onChange={(event) => setGender(event.target.value)}
                  >
                    <option value="">Select gender</option>
                    <option value="MALE">Male</option>
                    <option value="FEMALE">Female</option>
                    <option value="OTHER">Other</option>
                  </select>
                </Field>

                <Field label="Preferred roommate gender" htmlFor="onb-gender-pref">
                  <select
                    id="onb-gender-pref"
                    className="select"
                    value={genderPreference}
                    onChange={(event) => setGenderPreference(event.target.value)}
                  >
                    <option value="ANY">Any</option>
                    <option value="MALE">Male</option>
                    <option value="FEMALE">Female</option>
                    <option value="OTHER">Other</option>
                  </select>
                </Field>

                <Field label="Target move-in month (optional)" htmlFor="onb-movein" hint="Format YYYY-MM">
                  <input
                    id="onb-movein"
                    className="input"
                    maxLength={20}
                    placeholder="2026-09"
                    value={moveInMonth}
                    onChange={(event) => setMoveInMonth(event.target.value)}
                  />
                </Field>
              </div>

              <div className="app-stack-sm">
                <h2 className="app-h2">Optional lifestyle starter</h2>
                <p className="app-muted">Leave any item as Not set now and adjust all 7 scales anytime.</p>

                {QUICK_SCALES.map((item) => {
                  const selected = prefs[item.key]
                  return (
                    <div key={item.key} className="scale-group">
                      <div className="scale-head">
                        <span className="field-label">{item.label}</span>
                        <span className="app-caption">{item.lowLabel} to {item.highLabel}</span>
                      </div>
                      <div className="scale-options" role="group" aria-label={item.label}>
                        <button
                          type="button"
                          className="scale-pill"
                          aria-pressed={selected === null}
                          onClick={() => setPrefs((prev) => ({ ...prev, [item.key]: null }))}
                        >
                          Not set
                        </button>
                        {item.options.map((optLabel, idx) => {
                          const score = idx + 1
                          return (
                            <button
                              key={score}
                              type="button"
                              className="scale-pill"
                              aria-pressed={selected === score}
                              onClick={() => setPrefs((prev) => ({ ...prev, [item.key]: score }))}
                            >
                              {score} — {optLabel}
                            </button>
                          )
                        })}
                      </div>
                    </div>
                  )
                })}

                <div className="app-grid-2">
                  {BOOLEAN_FIELDS.map((item) => {
                    const selected = prefs[item.key]
                    return (
                      <div key={item.key} className="scale-group">
                        <span className="field-label">{item.label}</span>
                        <div className="scale-options" role="group" aria-label={item.label}>
                          <button
                            type="button"
                            className="scale-pill"
                            aria-pressed={selected === null}
                            onClick={() => setPrefs((prev) => ({ ...prev, [item.key]: null }))}
                          >
                            Not set
                          </button>
                          <button
                            type="button"
                            className="scale-pill"
                            aria-pressed={selected === true}
                            onClick={() => setPrefs((prev) => ({ ...prev, [item.key]: true }))}
                          >
                            {item.trueLabel}
                          </button>
                          <button
                            type="button"
                            className="scale-pill"
                            aria-pressed={selected === false}
                            onClick={() => setPrefs((prev) => ({ ...prev, [item.key]: false }))}
                          >
                            {item.falseLabel}
                          </button>
                        </div>
                      </div>
                    )
                  })}
                </div>
              </div>

              <div className="btn-row" style={{ justifyContent: 'space-between' }}>
                <Link to="/dashboard" className="btn btn--ghost">Skip for now</Link>
                <Button type="submit" loading={saving}>
                  {saving ? 'Saving setup...' : 'Save & continue to dashboard'}
                </Button>
              </div>
            </form>
          )}
        </section>
      </main>
    </div>
  )
}
