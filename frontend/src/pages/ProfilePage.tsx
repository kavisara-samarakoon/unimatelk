import { useCoastalScroll } from '../motion/useCoastalScroll'
import { useLoadingDissolve } from '../motion/livingInterface'
import { useSegmentIndicator } from '../motion/fluidComponents'
import { Fragment, useEffect, useLayoutEffect, useRef, useState, type ChangeEvent, type FocusEvent, type FormEvent } from 'react'
import { Link } from 'react-router'
import { AppShell } from '../components/AppShell'
import { FlowIcon } from '../components/FlowIcon'
import { Button, Field, ModalDialog, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import { normalizeContactEmail, normalizeWhatsapp, normalizeXProfile, socialProfileLink } from '../lib/contactLinks'
import { safeAvatarUrl } from '../lib/media'
import { profileDirty, useProfileDraft, type ProfileField } from '../lib/profileDraft'
import { useSession } from '../lib/session'
import { useTheme } from '../lib/theme'
import '../styles/profile-skybridge.css'

const MAX_UPLOAD_BYTES = 5 * 1024 * 1024
const ACCEPTED_TYPES = new Set(['image/png', 'image/jpeg', 'image/webp'])
const photoLabels = { profile: 'portrait', cover: 'cover' } as const
type PhotoKind = keyof typeof photoLabels

function photoBusy(status: string | null) {
  return status === 'uploading' || status === 'removing'
}
const sections = {
  personal: { title: 'Personal details', description: 'The information that introduces you to others.' },
  academic: { title: 'Academic details & photographs', description: 'Share what and where you study, and manage your profile images.' },
  contact: { title: 'Contact preferences', description: 'Choose what to share with accepted connections.' },
}
type Section = keyof typeof sections
const controls: Record<ProfileField, [Section, string]> = {
  name: ['personal', 'prof-name'], gender: ['personal', 'prof-gender'],
  moveInMonth: ['personal', 'prof-movein'], bio: ['personal', 'prof-bio'],
  campus: ['academic', 'prof-campus'], faculty: ['academic', 'prof-faculty'],
  degree: ['academic', 'prof-degree'], yearOfStudy: ['academic', 'prof-year'],
  contactVisible: ['contact', 'prof-contact-visible'], phone: ['contact', 'prof-phone'],
  facebookUrl: ['contact', 'prof-facebook'], instagramUrl: ['contact', 'prof-instagram'],
  whatsappNumber: ['contact', 'prof-whatsapp'], shareWhatsapp: ['contact', 'prof-share-whatsapp'],
  contactEmail: ['contact', 'prof-contact-email'], shareContactEmail: ['contact', 'prof-share-email'],
  xUrl: ['contact', 'prof-x'], shareX: ['contact', 'prof-share-x'],
}

const additionalContacts = [
  { field: 'whatsappNumber', consent: 'shareWhatsapp', label: 'WhatsApp number', shareLabel: 'Share WhatsApp number',
    placeholder: '+94 77 123 4567', inputMode: 'tel', max: 40, normalize: normalizeWhatsapp,
    error: 'Enter a WhatsApp number with a country code.' },
  { field: 'contactEmail', consent: 'shareContactEmail', label: 'Contact email', shareLabel: 'Share contact email',
    placeholder: 'name@example.com', inputMode: 'email', max: 254, normalize: normalizeContactEmail,
    error: 'Enter a valid email address.' },
  { field: 'xUrl', consent: 'shareX', label: 'X profile URL', shareLabel: 'Share X profile',
    placeholder: 'https://x.com/username', inputMode: 'url', max: 300, normalize: normalizeXProfile,
    error: 'Enter an HTTPS profile URL from x.com or twitter.com.' },
] as const

function revealEditorRow(input: HTMLInputElement, row: Element | null) {
  if (!matchMedia('(max-width: 60rem)').matches) return
  const shell = row?.closest('.flow-shell')
  const dock = shell?.querySelector('.flow-nav')
  const header = shell?.querySelector('.flow-header')
  if (!row || !dock || !header) return

  // Measure the visible control after native focus scrolling has settled.
  requestAnimationFrame(() => {
    if (document.activeElement !== input) return
    const clearance = 8
    const bounds = row.getBoundingClientRect()
    const top = header.getBoundingClientRect().bottom + clearance
    const bottom = dock.getBoundingClientRect().top - clearance
    const offset = bounds.bottom > bottom ? bounds.bottom - bottom : Math.min(0, bounds.top - top)
    if (offset) window.scrollBy({ top: offset, behavior: 'instant' })
  })
}

function focusEditorControl(control: HTMLElement | null | undefined) {
  if (control instanceof HTMLInputElement && control.type === 'file' && document.activeElement === control) {
    revealEditorRow(control, control.closest('.skybridge-upload'))
  } else {
    control?.focus()
  }
}

function clearMobileDock(event: FocusEvent<HTMLElement>) {
  const { target } = event
  if (target instanceof HTMLInputElement && target.type === 'file') {
    revealEditorRow(target, target.closest('.skybridge-upload'))
    return
  }
  if (!matchMedia('(max-width: 60rem)').matches) return
  if (target instanceof HTMLInputElement && target.closest('.skybridge-contact-fields')) {
    const row = target.type === 'checkbox' ? target.closest('.checkbox-row') : target
    revealEditorRow(target, row)
    return
  }
  const dock = event.currentTarget.closest('.flow-shell')?.querySelector('.flow-nav')
  if (dock && event.target.getBoundingClientRect().bottom > dock.getBoundingClientRect().top) {
    event.target.scrollIntoView({ block: 'center', inline: 'nearest' })
  }
}

function SkybridgeArtwork() {
  const theme = useTheme()
  const artwork = useRef<HTMLDivElement>(null)
  const diffusion = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const frame = artwork.current
    const canvas = diffusion.current
    const image = frame?.querySelector('img')
    const profile = frame?.parentElement
    const identity = profile?.querySelector('.skybridge-identity')
    const workspace = profile?.querySelector('.skybridge-work')
    if (!frame || !canvas || !image || !identity || !workspace) return

    const reducedTransparency = matchMedia('(prefers-reduced-transparency: reduce)')
    const context = canvas.getContext('2d', { alpha: false })
    if (!context || !CSS.supports('mask-image', 'radial-gradient(black, transparent)')) return

    let source = ''
    const sync = () => {
      const bounds = frame.getBoundingClientRect()
      if (frame.dataset.artworkTheme !== document.documentElement.dataset.theme
        || reducedTransparency.matches || !image.complete || !image.naturalWidth
        || !bounds.width || !bounds.height) return

      // The photo already decoded for <picture> is the only input. A small
      // backing store is sufficient for a layer that is always blurred.
      const width = Math.min(960, Math.ceil(bounds.width / 2))
      const height = Math.ceil(width * bounds.height / bounds.width)
      const nextSource = image.currentSrc
      if (width !== canvas.width || height !== canvas.height || nextSource !== source) {
        const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight)
        const drawnWidth = image.naturalWidth * scale
        const drawnHeight = image.naturalHeight * scale
        canvas.width = width
        canvas.height = height
        context.drawImage(image, (width - drawnWidth) / 2, (height - drawnHeight) / 2, drawnWidth, drawnHeight)
        source = nextSource
      }

      const rail = identity.getBoundingClientRect()
      const panel = workspace.getBoundingClientRect()
      const radius = parseFloat(getComputedStyle(workspace).borderTopLeftRadius)
      const x = panel.left - bounds.left
      const y = panel.top - bounds.top
      // Both reveals use the original photo coordinates. The editor's mask
      // traces the actual responsive surface without filtering its contents.
      const shape = `<svg xmlns="http://www.w3.org/2000/svg" width="${bounds.width}" height="${bounds.height}" viewBox="0 0 ${bounds.width} ${bounds.height}"><rect x="${x}" y="${y}" width="${panel.width}" height="${panel.height}" rx="${radius}"/></svg>`
      const identityMask = `radial-gradient(ellipse ${rail.width * .7}px ${rail.height * .67}px at ${rail.left - bounds.left + rail.width * .34}px ${rail.top - bounds.top + rail.height * .43}px, #000a, #0004 65%, transparent)`
      canvas.style.setProperty('--skybridge-diffusion-mask',
        `${identityMask}, url("data:image/svg+xml,${encodeURIComponent(shape)}")`)
    }

    const observer = new ResizeObserver(sync)
    observer.observe(frame)
    observer.observe(identity)
    observer.observe(workspace)
    image.addEventListener('load', sync)
    reducedTransparency.addEventListener('change', sync)
    sync()
    return () => {
      observer.disconnect()
      image.removeEventListener('load', sync)
      reducedTransparency.removeEventListener('change', sync)
    }
  }, [theme])

  const urls = (format: string) => [768, 1280, 1672].map(width =>
    `${import.meta.env.BASE_URL}profile-skybridge/skybridge-${theme}-${width}.${format} ${width}w`).join(', ')
  return <div key={theme} className="skybridge-artwork" data-artwork-theme={theme} aria-hidden="true" ref={artwork}>
    <picture>
      <source type="image/avif" srcSet={urls('avif')} sizes="100vw" />
      <source type="image/webp" srcSet={urls('webp')} sizes="100vw" />
      <img alt="" width={1672} height={941} fetchPriority="high" />
    </picture>
    <canvas ref={diffusion} className="skybridge-diffusion" />
  </div>
}

function ProfilePhoto({ src, name, cover = false }: { src?: string | null; name: string; cover?: boolean }) {
  const [failed, setFailed] = useState(false)
  const url = safeAvatarUrl(src)
  const initials = name.trim().split(/\s+/).slice(0, 2).map(part => part[0]?.toUpperCase()).join('')
  return <div className={cover ? 'skybridge-cover' : 'skybridge-portrait'}>
    {url && !failed
      ? <img alt={cover ? 'Profile cover photograph' : `${name} avatar`} src={url} onError={() => setFailed(true)} />
      : cover ? (
        <span role="img" aria-label="No cover photograph">
          <svg aria-hidden="true" viewBox="0 0 56 50" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round">
            <rect x="2" y="2" width="52" height="46" rx="6" />
            <circle cx="38" cy="15" r="4" />
            <path d="m2 36 14-13a4 4 0 0 1 5 0l9 8 6-5a4 4 0 0 1 5 0l13 12" />
          </svg>
        </span>
      ) : <span aria-hidden="true">{initials || '?'}</span>}
  </div>
}

export function ProfilePage() {
  const session = useSession()
  const userId = session.status === 'authenticated' ? session.user.userId : 0
  const { store, state } = useProfileDraft()
  const { profile, draft, errors: fieldErrors, pending, error, outcome, upload, uploadError } = state
  const dirty = profileDirty(state)
  const [selection, setSelection] = useState<{ owner: typeof store; filenames: Partial<Record<'profile' | 'cover', string>> }>()
  const [removal, setRemoval] = useState<{ owner: typeof store; kind: PhotoKind; url: string } | null>(null)
  const confirmation = removal?.owner === store ? removal : null
  const selectedFilenames = selection?.owner === store ? selection.filenames : undefined
  const [section, setSection] = useState<Section>('personal')
  const [focusTarget, setFocusTarget] = useState('')
  const [loadError, setLoadError] = useState('')
  const [savedHere, setSavedHere] = useState(false)
  const [attempt, setAttempt] = useState(0)
  const editor = useRef<HTMLDivElement>(null)
  const sectionNav = useRef<HTMLElement>(null)
  const resolvedEditor = useRef<HTMLFormElement>(null)
  useLoadingDissolve(resolvedEditor, !profile && !loadError, Boolean(profile))
  useCoastalScroll(sectionNav, Boolean(profile))
  useSegmentIndicator(sectionNav, 'button[aria-pressed="true"]')
  const currentSection = sections[section]

  useEffect(() => {
    if (!userId || store.get().profile) return
    const controller = new AbortController()
    void api.myProfile(controller.signal).then(dto => {
      if (controller.signal.aborted) return
      if (dto.userId !== userId) {
        setLoadError('Unable to load your profile.')
        return
      }
      store.loaded(dto)
    }).catch(reason => {
      if (!controller.signal.aborted && !(reason instanceof ApiError && reason.status === 401)) {
        setLoadError('Unable to load your profile. Try again.')
      }
    })
    return () => controller.abort()
  }, [attempt, store, userId])

  useLayoutEffect(() => {
    if (focusTarget) focusEditorControl(editor.current?.querySelector<HTMLElement>('#' + focusTarget))
  }, [focusTarget, section])

  function showErrors(errors: Record<string, string>) {
    const key = (Object.keys(controls) as ProfileField[]).find(field => errors[field])
    if (!key) return
    const [next, id] = controls[key]
    setSection(next)
    setFocusTarget(id)
    if (next === section) editor.current?.querySelector<HTMLElement>('#' + id)?.focus()
  }

  function selectSection(next: Section, target = 'skybridge-section-title') {
    setSection(next)
    setFocusTarget(target)
    if (next === section) focusEditorControl(editor.current?.querySelector<HTMLElement>('#' + target))
  }

  function feedback(field: ProfileField) {
    const [, id] = controls[field]
    const hint = field === 'moveInMonth' || field === 'contactVisible'
    return {
      'aria-invalid': Boolean(fieldErrors[field]) || undefined,
      'aria-describedby': [hint ? id + '-hint' : '', fieldErrors[field] ? id + '-error' : ''].filter(Boolean).join(' ') || undefined,
    }
  }

  async function handlePhotoUpload(event: ChangeEvent<HTMLInputElement>, kind: PhotoKind) {
    const file = event.target.files?.[0]
    event.target.value = ''
    if (!file || photoBusy(store.get().upload[kind])) return
    setSelection(current => ({
      owner: store,
      filenames: { ...(current?.owner === store ? current.filenames : {}), [kind]: file.name },
    }))
    if (!ACCEPTED_TYPES.has(file.type)) {
      store.photo(kind, 'failed', 'Only PNG, JPEG, or WebP images are supported.')
      return
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      store.photo(kind, 'failed', 'Image file must be 5 MB or smaller.')
      return
    }
    store.photo(kind, 'uploading')
    try {
      const result = kind === 'profile' ? await api.uploadProfilePhoto(file) : await api.uploadCoverPhoto(file)
      if (!result?.url) {
        store.photo(kind, 'failed', 'The photograph update could not be confirmed.')
      } else if (store.photo(kind, 'saved', '', result.url)) {
        void session.refresh().catch(() => undefined)
      }
    } catch (reason) {
      store.photo(kind, 'failed', reason instanceof ApiError && reason.status < 500
        ? reason.message : 'The photograph update could not be confirmed.')
    }
  }

  async function confirmPhotoRemoval() {
    if (!confirmation) return
    const { kind, url } = confirmation
    const label = photoLabels[kind]
    setRemoval(null)
    if (photoBusy(store.get().upload[kind])) return
    store.photo(kind, 'removing')
    try {
      await (kind === 'profile' ? api.removePortrait(url) : api.removeCover(url))
      const picture = session.status === 'authenticated' ? session.user.picture : null
      const fallback = kind === 'profile' && picture !== url ? picture ?? null : null
      if (store.photo(kind, 'removed', '', fallback)) {
        setSelection(current => current?.owner === store
          ? { owner: store, filenames: { ...current.filenames, [kind]: undefined } } : current)
        requestAnimationFrame(() => {
          if (document.activeElement === document.body) {
            focusEditorControl(editor.current?.querySelector<HTMLElement>(`#upload-${kind}-photo`))
          }
        })
        if (kind === 'profile') void session.refresh().catch(() => undefined)
      }
    } catch (reason) {
      const message = reason instanceof ApiError && reason.status === 412
        ? `Your ${label} changed in another session. Reload your profile before trying again.`
        : `We couldn’t confirm removal of your ${label}. Try again.`
      store.photo(kind, 'failed', message)
    }
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    const { pending, profile: saved, draft: currentDraft } = store.get()
    if (pending || !saved) return
    const { name, campus, faculty, degree, yearOfStudy, gender, moveInMonth, bio, contactVisible, phone,
      facebookUrl, instagramUrl, whatsappNumber, contactEmail, xUrl, shareWhatsapp, shareContactEmail, shareX } = currentDraft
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
    const facebookChanged = facebookUrl !== (saved.facebookUrl ?? '')
    const instagramChanged = instagramUrl !== (saved.instagramUrl ?? '')
    if (facebookChanged && facebookUrl.trim() && !socialProfileLink('facebook', facebookUrl)) {
      nextErrors.facebookUrl = 'Enter a valid link from facebook.com using HTTPS.'
    }
    if (instagramChanged && instagramUrl.trim() && !socialProfileLink('instagram', instagramUrl)) {
      nextErrors.instagramUrl = 'Enter a valid link from instagram.com using HTTPS.'
    }
    for (const { field, normalize, max, error } of additionalContacts) {
      const value = currentDraft[field]
      if (value.trim() && (value.length > max || !normalize(value))) nextErrors[field] = error
    }

    if (Object.keys(nextErrors).length) {
      store.invalid(nextErrors)
      showErrors(nextErrors)
      return
    }
    const snapshot = store.begin()
    if (!snapshot) return
    setSavedHere(false)
    try {
      const updated = await api.updateMyProfile({
        name: name.trim(),
        campus: campus.trim(),
        faculty: faculty.trim(),
        degree: degree.trim(),
        yearOfStudy: parsedYear,
        gender: gender.trim(),
        moveInMonth: moveInMonth.trim(),
        bio: bio.trim(),
        contactVisible,
        phone: phone.trim(),
        facebookUrl: facebookChanged ? facebookUrl : undefined,
        instagramUrl: instagramChanged ? instagramUrl : undefined,
        whatsappNumber, contactEmail, xUrl, shareWhatsapp, shareContactEmail, shareX,
      })
      if (!updated || updated.userId !== userId) {
        store.failed(snapshot, 'uncertain', 'The save could not be confirmed. Your edits are still here.')
      } else if (store.saved(snapshot, updated)) {
        setSavedHere(true)
        void session.refresh().catch(() => undefined)
      }
    } catch (reason) {
      const rejected = reason instanceof ApiError && reason.status < 500
      const message = rejected ? reason.message : 'The save could not be confirmed. Your edits are still here.'
      const errors = store.failed(snapshot, rejected ? 'failed' : 'uncertain', message,
        reason instanceof ApiError ? reason.fieldErrors : undefined)
      if (editor.current) showErrors(errors)
    }
  }

  const entries = Object.entries(sections) as [Section, typeof sections[Section]][]
  const savedIdentity = profile?.name || session.user?.name || 'Student'
  return <AppShell title="My Profile" hidePageHeading>
    <div className="skybridge" onFocusCapture={clearMobileDock}>
      <SkybridgeArtwork />
      <div className="skybridge-grid">
        <aside className="skybridge-identity" aria-labelledby="skybridge-heading">
          <p className="skybridge-eyebrow">My Profile</p>
          <h1 id="skybridge-heading">Your journey.<br /><span>Your identity.</span></h1>
          <p className="skybridge-copy">Make your student profile your own.</p>
          <div inert={!profile} aria-hidden={!profile || undefined}>
            <div className="skybridge-student">
              <div className="skybridge-photo-pair">
                <div className="skybridge-student-photo">
                  <ProfilePhoto key={profile?.profilePhotoPath} src={profile?.profilePhotoPath} name={savedIdentity} />
                  <button className="btn btn--primary btn--sm skybridge-edit-photo" type="button"
                    aria-label="Edit profile photograph" onClick={() => selectSection('academic', 'upload-profile-photo')}>✎</button>
                </div>
                <div className="skybridge-student-photo">
                  <ProfilePhoto cover key={profile?.coverPhotoPath} src={profile?.coverPhotoPath} name={savedIdentity} />
                  <button className="btn btn--primary btn--sm skybridge-edit-photo" type="button"
                    aria-label="Edit cover photograph" onClick={() => selectSection('academic', 'upload-cover-photo')}>✎</button>
                </div>
              </div>
              <div className="skybridge-student-info">
                <h2>{savedIdentity}</h2>
                <Link className="skybridge-preview" to={`/people/${userId}`}>Preview public view <span aria-hidden="true">↗</span></Link>
                {dirty && <p className="skybridge-preview-hint">Preview shows the saved profile.</p>}
              </div>
            </div>
            <nav className="skybridge-sections" ref={sectionNav} data-coastal-scroll-group aria-label="Profile editing sections">
              {entries.map(([key, item], index) => (
                <button key={key} type="button" data-coastal-scroll aria-pressed={section === key} onClick={() => selectSection(key)}>
                  <span aria-hidden="true">0{index + 1}</span>{key === 'academic' ? 'Academic & photographs' : item.title}<FlowIcon name="arrow" />
                </button>
              ))}
            </nav>
          </div>
        </aside>
        <div className="skybridge-work" data-section={section} ref={editor}>
          {!profile ? (loadError ? <StatusBanner kind="danger">
            <p>{loadError}</p>
            <Button type="button" kind="secondary" onClick={() => { setLoadError(''); setAttempt(value => value + 1) }}>Retry profile</Button>
          </StatusBanner> : <div role="status" aria-label="Loading profile"><SkeletonCard /></div>) : (
          <form ref={resolvedEditor} onSubmit={event => void handleSubmit(event)} noValidate>
            <p className="skybridge-eyebrow">Your profile</p>
            <h2 id="skybridge-section-title" tabIndex={-1}>{currentSection.title}</h2>
            <p className="skybridge-copy">{currentSection.description}</p>
            {error && <StatusBanner kind="danger"><p>{error}</p></StatusBanner>}
            <div className="field-grid skybridge-fields" hidden={section !== 'personal'}>
              <Field span2 label="Display name" htmlFor="prof-name" error={fieldErrors.name}>
                <input
                  id="prof-name"
                  {...feedback('name')}
                  className="input"
                  maxLength={200}
                  value={draft.name}
                  onChange={(event) => store.edit('name', event.target.value)}
                />
              </Field>
              <Field label="Gender" htmlFor="prof-gender" error={fieldErrors.gender}>
                <select
                  id="prof-gender"
                  {...feedback('gender')}
                  className="select"
                  value={draft.gender}
                  onChange={(event) => store.edit('gender', event.target.value)}
                >
                  <option value="">Not specified</option>
                  <option value="MALE">Male</option>
                  <option value="FEMALE">Female</option>
                  <option value="OTHER">Other</option>
                </select>
              </Field>
              <Field label="Move-in month" htmlFor="prof-movein" hint="e.g. 2026-09" error={fieldErrors.moveInMonth}>
                <input
                  id="prof-movein"
                  {...feedback('moveInMonth')}
                  className="input"
                  maxLength={20}
                  placeholder="e.g. 2026-09"
                  value={draft.moveInMonth}
                  onChange={(event) => store.edit('moveInMonth', event.target.value)}
                />
              </Field>
              <Field
                label="Short bio"
                htmlFor="prof-bio"
                span2
                error={fieldErrors.bio}
                rightLabel={<span className="app-caption">{draft.bio.length}/800</span>}
              >
                <textarea
                  id="prof-bio"
                  {...feedback('bio')}
                  className="textarea"
                  maxLength={800}
                  value={draft.bio}
                  onChange={(event) => store.edit('bio', event.target.value)}
                />
              </Field>
            </div>
            <div className="field-grid skybridge-fields" hidden={section !== 'academic'}>
              <Field label="Campus / University" htmlFor="prof-campus" error={fieldErrors.campus}>
                <input
                  id="prof-campus"
                  {...feedback('campus')}
                  className="input"
                  maxLength={120}
                  value={draft.campus}
                  onChange={(event) => store.edit('campus', event.target.value)}
                />
              </Field>
              <Field label="Faculty" htmlFor="prof-faculty" error={fieldErrors.faculty}>
                <input
                  id="prof-faculty"
                  {...feedback('faculty')}
                  className="input"
                  maxLength={120}
                  value={draft.faculty}
                  onChange={(event) => store.edit('faculty', event.target.value)}
                />
              </Field>
              <Field label="Degree / Programme" htmlFor="prof-degree" error={fieldErrors.degree}>
                <input
                  id="prof-degree"
                  {...feedback('degree')}
                  className="input"
                  maxLength={200}
                  value={draft.degree}
                  onChange={(event) => store.edit('degree', event.target.value)}
                />
              </Field>
              <Field label="Year of study" htmlFor="prof-year" error={fieldErrors.yearOfStudy}>
                <input
                  id="prof-year"
                  {...feedback('yearOfStudy')}
                  type="number"
                  min={1}
                  max={10}
                  className="input"
                  value={draft.yearOfStudy}
                  onChange={(event) => store.edit('yearOfStudy', event.target.value)}
                />
              </Field>
            </div>
            <section className="skybridge-photos" hidden={section !== 'academic'} aria-labelledby="skybridge-uploads-title">
              <h3 id="skybridge-uploads-title">Photo uploads</h3>
              {(['profile', 'cover'] as const).map(kind => {
                const url = kind === 'profile' ? profile?.hasOwnPortrait && profile.profilePhotoPath : profile?.coverPhotoPath
                const busy = photoBusy(upload[kind])
                return (
                  <Fragment key={kind}>
                    <label className="skybridge-upload" htmlFor={`upload-${kind}-photo`}>
                      <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round">
                        <path d="M12 16V3m-5 5 5-5 5 5M3 14v6h18v-6" />
                      </svg>
                      <span id={`upload-${kind}-label`}>Upload {kind} photo</span>
                      <span aria-hidden="true" className="skybridge-upload-action">Choose file</span>
                      <span className="skybridge-upload-filename" id={`upload-${kind}-selection`}>
                        {selectedFilenames?.[kind] ?? 'No file chosen'}
                      </span>
                      <input id={`upload-${kind}-photo`} type="file" className="app-sr-only"
                        aria-labelledby={`upload-${kind}-label`}
                        aria-describedby={`skybridge-upload-guidance upload-${kind}-selection`}
                        accept="image/png,image/jpeg,image/webp" disabled={busy || confirmation?.kind === kind}
                        onChange={event => void handlePhotoUpload(event, kind)} />
                    </label>
                    {url && <Button type="button" kind="ghost" size="sm" className="skybridge-remove-photo"
                      aria-disabled={busy || undefined}
                      onClick={event => {
                        if (photoBusy(store.get().upload[kind])) return
                        event.currentTarget.focus()
                        setRemoval({ owner: store, kind, url })
                      }}>
                      Remove {photoLabels[kind]}
                    </Button>}
                  </Fragment>
                )
              })}
              <p id="skybridge-upload-guidance">PNG, JPEG, or WebP up to 5 MB. Photos save when uploaded.</p>
            </section>
            <div className="field-grid skybridge-fields skybridge-contact-fields" hidden={section !== 'contact'}>
            <label className="checkbox-row field--span2" htmlFor="prof-contact-visible">
              <input
                id="prof-contact-visible"
                type="checkbox"
                checked={draft.contactVisible}
                  {...feedback('contactVisible')}
                onChange={(event) => store.edit('contactVisible', event.target.checked)}
              />
              <div>
                <div className="field-label">Share contact details with accepted matches</div>
                <p id="prof-contact-visible-hint" className="field-hint">
                  WhatsApp, contact email and X also need their own Share choice.
                </p>
              </div>
            </label>


              <Field label="Phone number" htmlFor="prof-phone" error={fieldErrors.phone}>
                <input
                  id="prof-phone"
                  {...feedback('phone')}
                  className="input"
                  inputMode="tel"
                  maxLength={50}
                  value={draft.phone}
                  onChange={(event) => store.edit('phone', event.target.value)}
                />
              </Field>
              <Field label="Facebook profile URL" htmlFor="prof-facebook" error={fieldErrors.facebookUrl}>
                <input
                  id="prof-facebook"
                  {...feedback('facebookUrl')}
                  className="input"
                  maxLength={300}
                  placeholder="https://facebook.com/username"
                  value={draft.facebookUrl}
                  onChange={(event) => store.edit('facebookUrl', event.target.value)}
                />
              </Field>
              <Field label="Instagram profile URL" htmlFor="prof-instagram" error={fieldErrors.instagramUrl}>
                <input
                  id="prof-instagram"
                  {...feedback('instagramUrl')}
                  className="input"
                  maxLength={300}
                  placeholder="https://instagram.com/username"
                  value={draft.instagramUrl}
                  onChange={(event) => store.edit('instagramUrl', event.target.value)}
                />
              </Field>
              {additionalContacts.map(({ field, consent, label, shareLabel, inputMode, placeholder, max }) => {
                const [, id] = controls[field]
                const [, consentId] = controls[consent]
                return <Field key={field} label={label} htmlFor={id} error={fieldErrors[field]} rightLabel={
                  <label className="checkbox-row skybridge-contact-share" htmlFor={consentId}>
                    <input id={consentId} type="checkbox" aria-label={shareLabel}
                      checked={draft[consent]} disabled={!draft[field].trim()}
                      onChange={event => store.edit(consent, event.target.checked)} />
                    <span>Share</span>
                  </label>
                }>
                  <input id={id} {...feedback(field)} className="input" inputMode={inputMode}
                    autoCapitalize="none" maxLength={max} placeholder={placeholder}
                    value={draft[field]} onChange={event => store.edit(field, event.target.value)} />
                </Field>
              })}
            </div>
            {(['profile', 'cover'] as const).map(kind => (
              <Fragment key={kind}>
                <p className={upload[kind] === 'removed' ? 'skybridge-photo-status' : 'skybridge-upload-announcement'} role="status">
                  {upload[kind] === 'saved' && (kind === 'profile' ? 'Profile photo updated.' : 'Cover photo updated.')}
                  {upload[kind] === 'removed' && (kind === 'profile' ? 'Portrait removed.' : 'Cover removed.')}
                </p>
                {upload[kind] === 'failed' && <p className="skybridge-photo-status" role="alert">{uploadError[kind]}</p>}
                {upload[kind] === 'uploading' && <p className="skybridge-photo-status" role="status">Uploading {kind} photograph…</p>}
                {upload[kind] === 'removing' && <p className="skybridge-photo-status" role="status">Removing {photoLabels[kind]}…</p>}
              </Fragment>
            ))}
            <div className="skybridge-save">
              <p role="status">{pending ? 'Saving profile…'
                : outcome === 'saved' ? (dirty ? 'Profile saved. Newer edits remain unsaved.' : 'Profile saved.')
                : dirty ? 'Unsaved changes' : 'No unsaved changes'}</p>
              <Button type="submit" size="sm" loading={Boolean(pending)} successSweep={savedHere && outcome === 'saved'}>Save profile</Button>
            </div>
          </form>
          )}
        </div>
      </div>
    </div>
    <ModalDialog open={Boolean(confirmation)} className="skybridge-photo-confirmation"
      title={confirmation ? `Remove ${photoLabels[confirmation.kind]}?` : 'Remove photograph?'}
      onClose={() => setRemoval(null)}>
      {confirmation && <div className="app-stack-sm">
        <p>Remove this {photoLabels[confirmation.kind]} from your profile?</p>
        <div className="skybridge-remove-actions">
          <Button type="button" kind="secondary" onClick={() => setRemoval(null)}>Cancel</Button>
          <Button type="button" kind="danger" onClick={() => void confirmPhotoRemoval()}>
            Remove {photoLabels[confirmation.kind]}
          </Button>
        </div>
      </div>}
    </ModalDialog>
  </AppShell>
}
