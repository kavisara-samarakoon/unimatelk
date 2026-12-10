import { createContext, useContext, useLayoutEffect, useState, useSyncExternalStore, type ReactNode } from 'react'
import { type MyProfile } from './api'
import { useSession } from './session'

export function profileFields(profile?: MyProfile) {
  return {
    name: profile?.name ?? '',
    campus: profile?.campus ?? '',
    faculty: profile?.faculty ?? '',
    degree: profile?.degree ?? '',
    yearOfStudy: String(profile?.yearOfStudy ?? 1),
    gender: profile?.gender ?? '',
    moveInMonth: profile?.moveInMonth ?? '',
    bio: profile?.bio ?? '',
    contactVisible: Boolean(profile?.contactVisible),
    phone: profile?.phone ?? '',
    facebookUrl: profile?.facebookUrl ?? '',
    instagramUrl: profile?.instagramUrl ?? '',
    whatsappNumber: profile?.whatsappNumber ?? '',
    contactEmail: profile?.contactEmail ?? '',
    xUrl: profile?.xUrl ?? '',
    shareWhatsapp: Boolean(profile?.shareWhatsapp),
    shareContactEmail: Boolean(profile?.shareContactEmail),
    shareX: Boolean(profile?.shareX),
  }
}

type Fields = ReturnType<typeof profileFields>
export type ProfileField = keyof Fields
const consentForValue: Partial<Record<ProfileField, 'shareWhatsapp' | 'shareContactEmail' | 'shareX'>> = {
  whatsappNumber: 'shareWhatsapp', contactEmail: 'shareContactEmail', xUrl: 'shareX',
}
const keys = Object.keys(profileFields()) as ProfileField[]
type Snapshot = { fields: Fields; revisions: Partial<Record<ProfileField, number>> }
type State = {
  profile: MyProfile | null
  draft: Fields
  revisions: Snapshot['revisions']
  pending: Snapshot | null
  outcome: 'saved' | 'failed' | 'uncertain' | null
  errors: Record<string, string>
  error: string
  upload: Record<'profile' | 'cover', 'uploading' | 'removing' | 'saved' | 'removed' | 'failed' | null>
  uploadError: Record<'profile' | 'cover', string>
}
type Photo = keyof State['upload']

export function profileDirty({ profile, draft }: Pick<State, 'profile' | 'draft'>) {
  if (!profile) return false
  const saved = profileFields(profile)
  return keys.some(key => saved[key] !== draft[key])
}

function createDraftStore() {
  const initial: State = {
    profile: null, draft: profileFields(), revisions: {}, pending: null, outcome: null, errors: {}, error: '',
    upload: { profile: null, cover: null }, uploadError: { profile: '', cover: '' },
  }
  const listeners = new Set<() => void>()
  let state = initial
  let active = true
  function patch(next: Partial<State>) {
    if (!active) return
    state = { ...state, ...next }
    listeners.forEach(listener => listener())
  }
  function reconcileField<K extends ProfileField>(key: K, draft: Fields, canonical: Fields) {
    draft[key] = canonical[key]
  }
  return {
    get: () => state,
    subscribe(listener: () => void) {
      listeners.add(listener)
      return () => { listeners.delete(listener) }
    },
    bind() {
      active = true
      const protect = (event: BeforeUnloadEvent) => {
        if (!profileDirty(state)) return
        event.preventDefault()
        event.returnValue = true
      }
      const syncProtection = () => {
        if (profileDirty(state)) window.addEventListener('beforeunload', protect)
        else window.removeEventListener('beforeunload', protect)
      }
      syncProtection()
      listeners.add(syncProtection)
      return () => {
        active = false
        state = initial
        listeners.delete(syncProtection)
        window.removeEventListener('beforeunload', protect)
      }
    },
    loaded(profile: MyProfile) {
      if (!state.profile) patch({ profile, draft: profileFields(profile) })
    },
    edit<K extends ProfileField>(key: K, value: Fields[K]) {
      if (state.draft[key] === value) return
      const errors = { ...state.errors }
      delete errors[key]
      const draft = { ...state.draft, [key]: value }
      const revisions = { ...state.revisions, [key]: (state.revisions[key] ?? 0) + 1 }
      const consent = consentForValue[key]
      // A different destination requires a fresh choice. Keep its revision independent of an in-flight save.
      if (consent) {
        draft[consent] = false
        revisions[consent] = (revisions[consent] ?? 0) + 1
      }
      patch({ draft, revisions, errors })
    },
    invalid(errors: State['errors']) {
      patch({ errors, error: 'Fix the highlighted profile fields before saving.', outcome: 'failed' })
    },
    begin() {
      if (!active || !state.profile || state.pending) return null
      const pending = { fields: state.draft, revisions: state.revisions }
      patch({ pending, error: '', errors: {}, outcome: null })
      return pending
    },
    saved(pending: Snapshot, updated: MyProfile) {
      const previous = state.profile
      if (!active || state.pending !== pending || !previous || updated.userId !== previous.userId) return false
      // The text save never owns either photograph, even if its response includes older URLs.
      const profile = {
        ...updated,
        profilePhotoPath: previous.profilePhotoPath,
        coverPhotoPath: previous.coverPhotoPath,
        hasOwnPortrait: previous.hasOwnPortrait,
      }
      const canonical = profileFields(profile)
      const draft = { ...state.draft }
      for (const key of keys) {
        if (pending.revisions[key] === state.revisions[key]) reconcileField(key, draft, canonical)
      }
      patch({ profile, draft, pending: null, outcome: 'saved' })
      return true
    },
    failed(pending: Snapshot, outcome: 'failed' | 'uncertain', error: string, errors: State['errors'] = {}) {
      if (state.pending !== pending) return {}
      const relevant = Object.fromEntries(Object.entries(errors).filter(([key]) =>
        keys.includes(key as ProfileField) && pending.revisions[key as ProfileField] === state.revisions[key as ProfileField]))
      patch({ pending: null, outcome, error, errors: relevant })
      return relevant
    },
    photo(kind: Photo, status: State['upload'][Photo], error = '', url?: string | null) {
      if (!active) return false
      let profile = state.profile
      if (profile && url !== undefined) {
        profile = kind === 'profile'
          ? { ...profile, profilePhotoPath: url, hasOwnPortrait: status === 'saved' }
          : { ...profile, coverPhotoPath: url }
      }
      patch({
        profile,
        upload: { ...state.upload, [kind]: status },
        uploadError: { ...state.uploadError, [kind]: error },
      })
      return true
    },
  }
}

const DraftContext = createContext<ReturnType<typeof createDraftStore> | null>(null)

export function ProfileDraftProvider({ children }: { children: ReactNode }) {
  const session = useSession()
  const owner = session.status === 'authenticated' ? session.user.userId : null
  const [account, setAccount] = useState(() => ({ owner, store: createDraftStore() }))
  if (account.owner !== owner) setAccount({ owner, store: createDraftStore() })
  useLayoutEffect(() => account.store.bind(), [account])
  return <DraftContext.Provider value={account.store}>{children}</DraftContext.Provider>
}

export function useProfileDraftStore() {
  const store = useContext(DraftContext)
  if (!store) throw new Error('Missing profile draft provider')
  return store
}

export function useProfileDraft() {
  const store = useProfileDraftStore()
  return { store, state: useSyncExternalStore(store.subscribe, store.get) }
}
