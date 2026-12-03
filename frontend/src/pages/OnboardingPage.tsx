import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { EntryLayout } from '../components/EntryLayout'
import { Button, Field, SkeletonCard, StatusBanner } from '../components/ui'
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
  if (session.status !== 'authenticated') return null
  return <OnboardingForm key={session.user.userId} />
}

function OnboardingForm() {
  const session = useSession()
  const navigate = useNavigate()

  const [campus, setCampus] = useState('')
  const [degree, setDegree] = useState('')
  const [yearOfStudy, setYearOfStudy] = useState('1')
  const [gender, setGender] = useState('')
  const [genderPreference, setGenderPreference] = useState('ANY')
  const [moveInMonth, setMoveInMonth] = useState('')
  const [prefs, setPrefs] = useState(EMPTY_PREFERENCES)

  const [step, setStep] = useState<'profile' | 'lifestyle'>('profile')
  const heading = useRef<HTMLHeadingElement>(null)
  const focusStep = useRef(false)
  const active = useRef(false)
  const saveInFlight = useRef(false)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})

  useEffect(() => {
    document.title = 'Complete setup — UniMateLK'
    active.current = true
    return () => { active.current = false }
  }, [])

  useEffect(() => {
    if (focusStep.current) {
      heading.current?.focus()
      focusStep.current = false
    }
  }, [step])

  function goToStep(next: typeof step) {
    if (step === next) return
    focusStep.current = true
    setStep(next)
  }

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
        if (error instanceof ApiError && error.status === 401) return
        setErrorBanner(error instanceof Error ? error.message : 'Unable to load onboarding details.')
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void loadExisting()
    return () => controller.abort()
  }, [])

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (saveInFlight.current) return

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
      goToStep('profile')
      return
    }

    if (step === 'profile') {
      setErrorBanner(null)
      goToStep('lifestyle')
      return
    }

    saveInFlight.current = true
    setSaving(true)
    setErrorBanner(null)

    let profileSaved = false
    try {
      await api.updateMyProfile({
        campus: campus.trim(),
        degree: degree.trim(),
        yearOfStudy: parsedYear,
        gender,
        genderPreference: genderPreference || 'ANY',
        moveInMonth: moveInMonth.trim() || undefined,
      })

      if (!active.current) return
      profileSaved = true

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

      if (active.current) navigate('/dashboard', { replace: true })
    } catch (error) {
      if (!active.current || (error instanceof DOMException && error.name === 'AbortError')) return
      if (!profileSaved) goToStep('profile')
      if (error instanceof ApiError) {
        if (error.fieldErrors) setFieldErrors(error.fieldErrors)
        setErrorBanner(error.message)
      } else {
        setErrorBanner('Could not save your setup details.')
      }
    } finally {
      saveInFlight.current = false
      if (active.current) setSaving(false)
    }
  }

  return (
    <EntryLayout kind="onboarding" actions={
      <>
        <Link to="/dashboard" className="btn btn--ghost btn--sm">Skip to dashboard</Link>
        <Button type="button" kind="secondary" size="sm" onClick={() => void session.logout()}>Sign out</Button>
      </>
    }>
      <section className="entry-panel" aria-labelledby="onboarding-title">
        <ol className="entry-progress" aria-label="Setup progress">
          <li aria-current={step === 'profile' ? 'step' : undefined}><span>1</span> Profile</li>
          <li aria-current={step === 'lifestyle' ? 'step' : undefined}><span>2</span> Lifestyle</li>
        </ol>
        <div className="entry-panel-heading">
          <h1 id="onboarding-title" className="entry-title" ref={heading} tabIndex={-1}>
            {step === 'profile' ? 'Set up your student profile' : 'Your living preferences'}
          </h1>
          <p className="entry-muted">{step === 'profile'
            ? 'Add your campus and study details for roommate discovery.'
            : 'These preferences are optional. You can leave any item unset.'}</p>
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
          <form className="entry-form entry-setup-form" onSubmit={(event) => void handleSubmit(event)} noValidate>
            {step === 'profile' ? (
              <div className="entry-fields">
                <Field label="Campus / University" htmlFor="onb-campus" error={fieldErrors.campus}>
                  <input
                    id="onb-campus"
                    className="input"
                    maxLength={120}
                    placeholder="e.g. University of Colombo"
                    aria-invalid={Boolean(fieldErrors.campus) || undefined}
                    aria-describedby={fieldErrors.campus ? 'onb-campus-error' : undefined}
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
                    aria-describedby={fieldErrors.degree ? 'onb-degree-error' : undefined}
                    value={degree}
                    onChange={(event) => setDegree(event.target.value)}
                  />
                </Field>

                <Field label="Year of study" htmlFor="onb-year" error={fieldErrors.yearOfStudy}>
                  <select
                    id="onb-year"
                    aria-invalid={Boolean(fieldErrors.yearOfStudy) || undefined}
                    aria-describedby={fieldErrors.yearOfStudy ? 'onb-year-error' : undefined}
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
                    aria-describedby={fieldErrors.gender ? 'onb-gender-error' : undefined}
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
                    aria-describedby="onb-movein-hint"
                    className="input"
                    maxLength={20}
                    placeholder="2026-09"
                    value={moveInMonth}
                    onChange={(event) => setMoveInMonth(event.target.value)}
                  />
                </Field>
              </div>

          ) : (
              <div className="entry-lifestyle">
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

                <div className="entry-fields">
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

            )}
            <div className="entry-step-actions">
              {step === 'lifestyle'
                ? <Button type="button" kind="secondary" disabled={saving} onClick={() => { setErrorBanner(null); goToStep('profile') }}>Back</Button>
                : <Link to="/dashboard" className="btn btn--ghost">Skip for now</Link>}
              <Button type="submit" loading={saving}>
                {step === 'profile' ? 'Continue' : saving ? 'Saving setup...' : 'Save & continue to dashboard'}
              </Button>
            </div>
          </form>
        )}
      </section>
    </EntryLayout>
  )
}
