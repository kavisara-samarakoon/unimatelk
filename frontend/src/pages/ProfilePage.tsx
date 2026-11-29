import { useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import { Link } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, Button, Field, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError, isSafeProfileUrl, type MyProfile } from '../lib/api'
import { useSession } from '../lib/session'

const MAX_UPLOAD_BYTES = 5 * 1024 * 1024
const ACCEPTED_TYPES = new Set(['image/png', 'image/jpeg', 'image/webp'])

export function ProfilePage() {
  const session = useSession()
  const currentUserId = session.status === 'authenticated' ? session.user.userId : 0
  return <ProfileEditor key={currentUserId} currentUserId={currentUserId} />
}

function ProfileEditor({ currentUserId }: { currentUserId: number }) {
  const session = useSession()
  const currentUserIdRef = useRef(currentUserId)
  useEffect(() => {
    currentUserIdRef.current = currentUserId
  }, [currentUserId])

  const [profile, setProfile] = useState<MyProfile | null>(null)
  const [name, setName] = useState('')
  const [campus, setCampus] = useState('')
  const [faculty, setFaculty] = useState('')
  const [degree, setDegree] = useState('')
  const [yearOfStudy, setYearOfStudy] = useState('1')
  const [gender, setGender] = useState('')
  const [genderPreference, setGenderPreference] = useState('ANY')
  const [moveInMonth, setMoveInMonth] = useState('')
  const [bio, setBio] = useState('')
  const [contactVisible, setContactVisible] = useState(false)
  const [phone, setPhone] = useState('')
  const [facebookUrl, setFacebookUrl] = useState('')
  const [instagramUrl, setInstagramUrl] = useState('')

  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [uploadingAvatar, setUploadingAvatar] = useState(false)
  const [uploadingCover, setUploadingCover] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [successBanner, setSuccessBanner] = useState<string | null>(null)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})

  function syncFromDto(dto: MyProfile) {
    setProfile(dto)
    setName(dto.name ?? '')
    setCampus(dto.campus ?? '')
    setFaculty(dto.faculty ?? '')
    setDegree(dto.degree ?? '')
    setYearOfStudy(String(dto.yearOfStudy ?? 1))
    setGender(dto.gender ?? '')
    setGenderPreference(dto.genderPreference || 'ANY')
    setMoveInMonth(dto.moveInMonth ?? '')
    setBio(dto.bio ?? '')
    setContactVisible(Boolean(dto.contactVisible))
    setPhone(dto.phone ?? '')
    setFacebookUrl(dto.facebookUrl ?? '')
    setInstagramUrl(dto.instagramUrl ?? '')
  }

  useEffect(() => {
    const ownerUserId = currentUserId
    const controller = new AbortController()
    async function load() {
      try {
        const dto = await api.myProfile(controller.signal)
        if (!controller.signal.aborted && currentUserIdRef.current === ownerUserId) {
          syncFromDto(dto)
        }
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        if (currentUserIdRef.current !== ownerUserId) return
        if (err instanceof ApiError && err.status === 401) return
        setErrorBanner(err instanceof Error ? err.message : 'Unable to load your profile.')
      } finally {
        if (!controller.signal.aborted && currentUserIdRef.current === ownerUserId) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [currentUserId])

  async function handlePhotoUpload(
    event: ChangeEvent<HTMLInputElement>,
    kind: 'profile' | 'cover',
  ) {
    const file = event.target.files?.[0]
    event.target.value = ''
    if (!file) return

    setErrorBanner(null)
    setSuccessBanner(null)

    if (!ACCEPTED_TYPES.has(file.type)) {
      setErrorBanner('Only PNG, JPEG, or WebP images are supported.')
      return
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      setErrorBanner('Image file must be 5 MB or smaller.')
      return
    }

    const ownerUserId = currentUserIdRef.current
    const setBusy = kind === 'profile' ? setUploadingAvatar : setUploadingCover
    setBusy(true)
    try {
      const result = kind === 'profile'
        ? await api.uploadProfilePhoto(file)
        : await api.uploadCoverPhoto(file)
      if (currentUserIdRef.current !== ownerUserId) return
      if (result?.url) {
        setProfile((prev) => prev ? {
          ...prev,
          ...(kind === 'profile' ? { profilePhotoPath: result.url } : { coverPhotoPath: result.url }),
        } : prev)
        await session.refresh()
        if (currentUserIdRef.current !== ownerUserId) return
        setSuccessBanner(kind === 'profile' ? 'Profile photo updated.' : 'Cover photo updated.')
      }
    } catch (err) {
      if (currentUserIdRef.current !== ownerUserId) return
      setErrorBanner(err instanceof Error ? err.message : 'Photo upload failed.')
    } finally {
      setBusy(false)
    }
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (saving) return

    const nextErrors: Record<string, string> = {}
    if (!name.trim()) nextErrors.name = 'Name cannot be blank.'
    else if (name.trim().length > 200) nextErrors.name = 'Name must be 200 characters or fewer.'

    if (campus.trim().length > 120) nextErrors.campus = 'Campus must be 120 characters or fewer.'
    if (faculty.trim().length > 120) nextErrors.faculty = 'Faculty must be 120 characters or fewer.'
    if (degree.trim().length > 200) nextErrors.degree = 'Degree must be 200 characters or fewer.'
    const parsedYear = Number(yearOfStudy)
    if (!Number.isInteger(parsedYear) || parsedYear < 1 || parsedYear > 10) {
      nextErrors.yearOfStudy = 'Study year must be between 1 and 10.'
    }
    if (bio.length > 800) nextErrors.bio = 'Bio must be 800 characters or fewer.'
    if (phone.length > 50) nextErrors.phone = 'Phone must be 50 characters or fewer.'
    if (!isSafeProfileUrl(facebookUrl) || facebookUrl.trim().length > 300) {
      nextErrors.facebookUrl = 'Enter a valid link up to 300 characters without script schemes.'
    }
    if (!isSafeProfileUrl(instagramUrl) || instagramUrl.trim().length > 300) {
      nextErrors.instagramUrl = 'Enter a valid link up to 300 characters without script schemes.'
    }

    setFieldErrors(nextErrors)
    if (Object.keys(nextErrors).length > 0) {
      setErrorBanner('Fix the highlighted profile fields before saving.')
      setSuccessBanner(null)
      return
    }

    const ownerUserId = currentUserIdRef.current
    setSaving(true)
    setErrorBanner(null)
    setSuccessBanner(null)

    try {
      const updated = await api.updateMyProfile({
        name: name.trim(),
        campus: campus.trim(),
        faculty: faculty.trim(),
        degree: degree.trim(),
        yearOfStudy: parsedYear,
        gender: gender.trim(),
        genderPreference: genderPreference.trim() || 'ANY',
        moveInMonth: moveInMonth.trim(),
        bio: bio.trim(),
        contactVisible,
        phone: phone.trim(),
        facebookUrl: facebookUrl.trim(),
        instagramUrl: instagramUrl.trim(),
      })
      if (currentUserIdRef.current !== ownerUserId) return
      if (updated) {
        syncFromDto(updated)
      }
      await session.refresh()
      if (currentUserIdRef.current !== ownerUserId) return
      setSuccessBanner('Profile saved.')
    } catch (err) {
      if (currentUserIdRef.current !== ownerUserId) return
      if (err instanceof ApiError && err.fieldErrors) {
        setFieldErrors(err.fieldErrors)
      }
      setErrorBanner(err instanceof Error ? err.message : 'Unable to save your profile.')
    } finally {
      setSaving(false)
    }
  }

  return (
    <AppShell
      eyebrow="Personal Profile"
      title="Your student profile"
      subtitle="Manage your academic background, photos, and contact sharing preferences."
      actions={
        profile ? (
          <Link to={`/people/${profile.userId}`} className="btn btn--secondary btn--sm">
            Preview public view
          </Link>
        ) : undefined
      }
    >
      {loading ? (
        <SkeletonCard />
      ) : (
        <div className="app-stack">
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

          <section className="app-card app-stack-sm" aria-labelledby="media-heading">
            <h2 id="media-heading" className="app-h2">Photos</h2>
            <div className="profile-cover">
              {profile?.coverPhotoPath && (
                <img src={profile.coverPhotoPath} alt="Your profile cover banner" />
              )}
            </div>

            <div className="match-card-head" style={{ flexWrap: 'wrap', alignItems: 'center' }}>
              <div className="match-card-person">
                <Avatar src={profile?.profilePhotoPath} name={name || 'Student'} size="lg" />
                <div>
                  <div className="field-label">{name || 'Student'}</div>
                  <p className="app-muted">PNG, JPEG, or WebP up to 5 MB.</p>
                </div>
              </div>

              <div className="btn-row">
                <label className="btn btn--secondary btn--sm" htmlFor="upload-profile-photo">
                  {uploadingAvatar ? 'Uploading photo...' : 'Upload profile photo'}
                  <input
                    id="upload-profile-photo"
                    type="file"
                    accept="image/png,image/jpeg,image/webp"
                    style={{ position: 'absolute', width: 1, height: 1, opacity: 0, overflow: 'hidden' }}
                    disabled={uploadingAvatar}
                    onChange={(event) => void handlePhotoUpload(event, 'profile')}
                  />
                </label>

                <label className="btn btn--secondary btn--sm" htmlFor="upload-cover-photo">
                  {uploadingCover ? 'Uploading cover...' : 'Upload cover photo'}
                  <input
                    id="upload-cover-photo"
                    type="file"
                    accept="image/png,image/jpeg,image/webp"
                    style={{ position: 'absolute', width: 1, height: 1, opacity: 0, overflow: 'hidden' }}
                    disabled={uploadingCover}
                    onChange={(event) => void handlePhotoUpload(event, 'cover')}
                  />
                </label>
              </div>
            </div>
          </section>

          <form className="app-card app-stack" onSubmit={(event) => void handleSubmit(event)} noValidate>
            <h2 className="app-h2">Academic &amp; roommate details</h2>

            <div className="field-grid">
              <Field label="Display name" htmlFor="prof-name" error={fieldErrors.name}>
                <input
                  id="prof-name"
                  className="input"
                  maxLength={200}
                  aria-invalid={Boolean(fieldErrors.name) || undefined}
                  value={name}
                  onChange={(event) => setName(event.target.value)}
                />
              </Field>

              <Field label="Campus / University" htmlFor="prof-campus" error={fieldErrors.campus}>
                <input
                  id="prof-campus"
                  className="input"
                  maxLength={120}
                  aria-invalid={Boolean(fieldErrors.campus) || undefined}
                  value={campus}
                  onChange={(event) => setCampus(event.target.value)}
                />
              </Field>

              <Field label="Faculty" htmlFor="prof-faculty" error={fieldErrors.faculty}>
                <input
                  id="prof-faculty"
                  className="input"
                  maxLength={120}
                  aria-invalid={Boolean(fieldErrors.faculty) || undefined}
                  value={faculty}
                  onChange={(event) => setFaculty(event.target.value)}
                />
              </Field>

              <Field label="Degree / Programme" htmlFor="prof-degree" error={fieldErrors.degree}>
                <input
                  id="prof-degree"
                  className="input"
                  maxLength={200}
                  aria-invalid={Boolean(fieldErrors.degree) || undefined}
                  value={degree}
                  onChange={(event) => setDegree(event.target.value)}
                />
              </Field>

              <Field label="Year of study" htmlFor="prof-year" error={fieldErrors.yearOfStudy}>
                <input
                  id="prof-year"
                  type="number"
                  min={1}
                  max={10}
                  className="input"
                  aria-invalid={Boolean(fieldErrors.yearOfStudy) || undefined}
                  value={yearOfStudy}
                  onChange={(event) => setYearOfStudy(event.target.value)}
                />
              </Field>

              <Field label="Move-in month" htmlFor="prof-movein" hint="e.g. 2026-09">
                <input
                  id="prof-movein"
                  className="input"
                  maxLength={20}
                  value={moveInMonth}
                  onChange={(event) => setMoveInMonth(event.target.value)}
                />
              </Field>

              <Field label="Gender" htmlFor="prof-gender" error={fieldErrors.gender}>
                <select
                  id="prof-gender"
                  className="select"
                  value={gender}
                  onChange={(event) => setGender(event.target.value)}
                >
                  <option value="">Not specified</option>
                  <option value="MALE">Male</option>
                  <option value="FEMALE">Female</option>
                  <option value="OTHER">Other</option>
                </select>
              </Field>

              <Field label="Preferred roommate gender" htmlFor="prof-gender-pref">
                <select
                  id="prof-gender-pref"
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

              <Field
                label="Short bio"
                htmlFor="prof-bio"
                span2
                error={fieldErrors.bio}
                rightLabel={<span className="app-caption">{bio.length}/800</span>}
              >
                <textarea
                  id="prof-bio"
                  className="textarea"
                  maxLength={800}
                  aria-invalid={Boolean(fieldErrors.bio) || undefined}
                  value={bio}
                  onChange={(event) => setBio(event.target.value)}
                />
              </Field>
            </div>

            <hr className="app-drawer-divider" />
            <h2 className="app-h2">Contact &amp; privacy</h2>

            <label className="checkbox-row" htmlFor="prof-contact-visible">
              <input
                id="prof-contact-visible"
                type="checkbox"
                checked={contactVisible}
                onChange={(event) => setContactVisible(event.target.checked)}
              />
              <div>
                <div className="field-label">Share contact details with accepted matches</div>
                <p className="field-hint">
                  Phone and social links remain hidden from discovery and unaccepted visitors even when enabled.
                </p>
              </div>
            </label>

            <div className="field-grid">
              <Field label="Phone number" htmlFor="prof-phone" error={fieldErrors.phone}>
                <input
                  id="prof-phone"
                  className="input"
                  maxLength={50}
                  value={phone}
                  onChange={(event) => setPhone(event.target.value)}
                />
              </Field>

              <Field label="Facebook profile URL" htmlFor="prof-facebook" error={fieldErrors.facebookUrl}>
                <input
                  id="prof-facebook"
                  className="input"
                  maxLength={300}
                  placeholder="https://facebook.com/username"
                  aria-invalid={Boolean(fieldErrors.facebookUrl) || undefined}
                  value={facebookUrl}
                  onChange={(event) => setFacebookUrl(event.target.value)}
                />
              </Field>

              <Field label="Instagram profile URL" htmlFor="prof-instagram" error={fieldErrors.instagramUrl}>
                <input
                  id="prof-instagram"
                  className="input"
                  maxLength={300}
                  placeholder="https://instagram.com/username"
                  aria-invalid={Boolean(fieldErrors.instagramUrl) || undefined}
                  value={instagramUrl}
                  onChange={(event) => setInstagramUrl(event.target.value)}
                />
              </Field>
            </div>

            <div className="btn-row" style={{ justifyContent: 'flex-end' }}>
              <Button type="submit" loading={saving}>
                {saving ? 'Saving profile...' : 'Save profile'}
              </Button>
            </div>
          </form>
        </div>
      )}
    </AppShell>
  )
}
