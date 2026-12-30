type WriteMethod = 'POST' | 'PUT' | 'PATCH' | 'DELETE'
type Csrf = { headerName: string; token: string; parameterName?: string }
export const notificationChanged = 'unimatelk:notifications-changed'

export type NotificationItem = {
  id: string
  kind: 'ROOMMATE_REQUEST' | 'SOCIAL_REQUEST' | 'ROOMMATE_REOPENED' | 'SOCIAL_REOPENED' |
    'REQUEST_ACCEPTED' | 'REQUEST_DECLINED' | 'REPORT_RESOLVED' | 'ACCOUNT_RESTRICTED' | 'ACCOUNT_RESTORED'
  createdAt: string
  read: boolean
}

type NotificationPage = { items: NotificationItem[]; nextBefore: string | null; unreadCount: number }
export type CurrentUser = {
  authenticated: true
  id: number
  userId: number
  name: string
  email: string
  picture: string | null
  role: string
  status: 'ACTIVE'
  approvedAdmin: boolean
  staffMfa?: boolean
  accountSecurity?: 'LOCAL' | 'GOOGLE'
}
export type DirectoryResults = {
  items: { userId: number; name: string; campus: string | null;
    degree: string | null; profilePhotoPath: string | null }[]
  page: number
  hasNext: boolean
}
export type EmailChangeSettings = {
  currentEmail: string
  verified: boolean
  changeAvailable: boolean
  pending: { newEmail: string; issuedAt: string; expiresAt: string } | null
  retryAt: string | null
}
type Login = { email: string; password: string }
type Signup = Login & { name: string }
export type IdentitySessionState = 'anonymous' | 'verification_required' | 'restricted' | 'authenticated'

type ExtendedContactValues = {
  whatsappNumber?: string | null
  contactEmail?: string | null
  xUrl?: string | null
}

type ContactConsent = {
  shareWhatsapp?: boolean
  shareContactEmail?: boolean
  shareX?: boolean
}

export type MyProfile = ExtendedContactValues & ContactConsent & {
  userId: number
  name: string
  campus?: string | null
  faculty?: string | null
  degree?: string | null
  yearOfStudy?: number | null
  gender?: string | null
  moveInMonth?: string | null
  bio?: string | null
  profilePhotoPath?: string | null
  coverPhotoPath?: string | null
  hasOwnPortrait?: boolean
  contactVisible?: boolean | null
  phone?: string | null
  facebookUrl?: string | null
  instagramUrl?: string | null
}

export type UpsertProfileInput = ExtendedContactValues & ContactConsent & {
  name?: string
  campus?: string
  faculty?: string
  degree?: string
  yearOfStudy?: number | null
  gender?: string
  moveInMonth?: string
  bio?: string
  contactVisible?: boolean | null
  phone?: string
  facebookUrl?: string
  instagramUrl?: string
}

export type PublicProfile = ExtendedContactValues & {
  userId: number
  name: string
  campus?: string | null
  faculty?: string | null
  degree?: string | null
  yearOfStudy?: number | null
  gender?: string | null
  moveInMonth?: string | null
  bio?: string | null
  profilePhotoPath?: string | null
  coverPhotoPath?: string | null
  contactVisible: boolean
  phone?: string | null
  facebookUrl?: string | null
  instagramUrl?: string | null
}

export type PreferencesDto = {
  sleepSchedule: number | null
  cleanliness: number | null
  noiseTolerance: number | null
  guests: number | null
  smokingOk: boolean | null
  drinkingOk: boolean | null
  introvert: number | null
}

export type MatchComparison = {
  matchPercent: number | null
  comparablePreferenceCount: number
  totalPreferenceCount: number
  whyMatched: string[]
}

export type MatchCard = MatchComparison & {
  userId: number
  name: string
  campus?: string | null
  degree?: string | null
  yearOfStudy?: number | null
  gender?: string | null
  profilePhotoPath?: string | null
}

export type MatchFeedResponse = {
  items: MatchCard[]
  page: number
  size: number
  total: number
  roommateSearchPaused?: boolean
}

export type ExplainMatchResponse = MatchComparison & {
  userId: number
}

export type MatchFeedFilters = {
  campus?: string
  degree?: string
  year?: number | string
  keyword?: string
  page?: number
  size?: number
}

export type ConnectionPurpose = 'ROOMMATE' | 'SOCIAL'
export type RoommateAvailability = 'SEEKING' | 'PAUSED'

export type MatchRequestDto = {
  id: number
  fromUserId: number
  fromName: string
  fromPicture?: string | null
  toUserId: number
  toName: string
  purpose: ConnectionPurpose | null
  status: 'PENDING' | 'ACCEPTED' | 'REJECTED' | 'CANCELLED'
  createdAt: string
  roommateAcceptancePaused?: boolean
}

export type FriendDto = {
  id: number
  name: string
  picture?: string | null
  role: string
  status: string
}

export type ChatRoomCard = {
  roomId: number
  otherUserId: number | null
  archived?: boolean
  muted?: boolean
  otherName: string
  otherPicture?: string | null
  lastMessage?: string | null
  lastAt?: string | null
  unreadCount?: number
  recentUnreadMessageIds?: number[]
  messageRevision?: number
}

export type ChatMessageDto = {
  id: number
  roomId: number
  senderUserId: number | null
  senderName: string
  type: 'TEXT' | 'IMAGE' | string
  content?: string | null
  attachmentUrl?: string | null
  createdAt: string
  replyToMessageId?: number
  quote?: { senderName: string; excerpt: string }
}

export type ChatMessagePage = {
  items: ChatMessageDto[]
  page: number
  size: number
  total: number
  throughId?: number
  newerCount?: number
  messageRevision?: number
}

export type ChatHistoryWindow = { afterId: number; throughId?: number }

export type BlockedUserCard = {
  blockedUserId: number
  blockedName: string
  createdAt: string
}

export type SafetyReportInput = {
  reason: string
  details?: string
}

export type AdminUserRole = 'STUDENT' | 'ADMIN' | 'MAIN_ADMIN'
export type AdminUserStatus = 'ACTIVE' | 'TEMP_BLOCKED' | 'BANNED'

export type AdminUserItem = {
  id: number
  name: string
  email: string | null
  role: AdminUserRole | string
  eligibleForAdminAccess?: boolean
  meetsAdminMembershipRequirements: boolean
  status: AdminUserStatus | 'DELETED'
  authProvider: string | null
  createdAt?: string | null
  lastActiveAt?: string | null
}

type AdminUserUpdate = {
  ok: boolean
  eligibleForAdminAccess?: boolean
  meetsAdminMembershipRequirements: boolean
}

export type AdminReportStatus = 'OPEN' | 'RESOLVED'

export type AdminReportItem = {
  id: number
  reporterUserId?: number | null
  reporterEmail?: string | null
  reportedUserId?: number | null
  reportedEmail?: string | null
  reportedRole?: AdminUserRole | null
  reason: string
  details?: string | null
  status: AdminReportStatus | string
  createdAt: string
  resolvedAt?: string | null
  resolvedByUserId?: number | null
}

export type ModerationCaseCard = {
  id: number
  reportedUserId: number
  reportedEmail?: string | null
  reportedName?: string | null
  userStatus: string
  caseStatus: string
  action?: string | null
  resolutionNote?: string | null
  createdAt: string
  resolvedAt?: string | null
  resolvedBy?: string | null
}

export type AdminResolveAction = 'NO_ACTION' | 'TEMP_BLOCK' | 'BAN' | 'UNBLOCK'

export type AdminPagedResponse<T> = {
  items: T[]
  page: number
  size: number
  totalItems: number
  totalPages: number
}

const textEncoder = new TextEncoder()
export const MAX_PASSWORD_UTF8_BYTES = 72

export function stripIdentityWhitespace(value: string) {
  // Java String.strip includes U+001C–U+001F and excludes the nonbreaking spaces and BOM.
  const whitespace = (character: string) => {
    const code = character.charCodeAt(0)
    return (code >= 0x1c && code <= 0x1f) || (/\s/u.test(character) && !'\u00a0\u2007\u202f\ufeff'.includes(character))
  }
  let start = 0
  let end = value.length
  while (start < end && whitespace(value[start]!)) start++
  while (end > start && whitespace(value[end - 1]!)) end--
  return value.slice(start, end)
}

export function checkPasswordPolicy(password: string): {
  valid: boolean
  codePoints: number
  utf8Bytes: number
  reason?: string
} {
  const codePoints = [...password].length
  const utf8Bytes = textEncoder.encode(password).length
  if (codePoints < 8) {
    return { valid: false, codePoints, utf8Bytes, reason: 'Password must be at least 8 characters.' }
  }
  if (utf8Bytes > MAX_PASSWORD_UTF8_BYTES) {
    return {
      valid: false,
      codePoints,
      utf8Bytes,
      reason: `Password exceeds the ${MAX_PASSWORD_UTF8_BYTES}-byte BCrypt limit (${utf8Bytes}/${MAX_PASSWORD_UTF8_BYTES} UTF-8 bytes).`,
    }
  }
  if (!stripIdentityWhitespace(password) || /[\uD800-\uDFFF]/u.test(password)) {
    return { valid: false, codePoints, utf8Bytes, reason: 'Enter a valid password.' }
  }
  return { valid: true, codePoints, utf8Bytes }
}

const UNSAFE_URL_SCHEME = /^(?:javascript|data|vbscript):/i

export function isSafeProfileUrl(raw: string): boolean {
  const trimmed = raw.trim()
  if (!trimmed) return true
  for (let i = 0; i < trimmed.length; i += 1) {
    const code = trimmed.charCodeAt(i)
    if (code <= 0x1f || code === 0x7f) return false
  }
  if (UNSAFE_URL_SCHEME.test(trimmed)) return false
  return true
}

export function isProfileOnboardingComplete(profile: MyProfile | null | undefined): boolean {
  if (!profile) return false
  return Boolean(profile.campus?.trim() && profile.degree?.trim() && profile.gender?.trim())
}

export function countConfiguredPreferences(prefs: Partial<PreferencesDto> | null | undefined): number {
  if (!prefs) return 0
  const values = [
    prefs.sleepSchedule,
    prefs.cleanliness,
    prefs.noiseTolerance,
    prefs.guests,
    prefs.smokingOk,
    prefs.drinkingOk,
    prefs.introvert,
  ]
  return values.filter((v) => v !== null && v !== undefined).length
}

export function buildQuery(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined) continue
    const str = String(value).trim()
    if (str === '') continue
    search.set(key, str)
  }
  const encoded = search.toString()
  return encoded ? `?${encoded}` : ''
}

function defaultStatusMessage(status: number): string {
  if (status === 401) return 'Authentication required or credentials rejected'
  if (status === 403) return 'Request forbidden'
  if (status === 413) return 'Uploaded file exceeds the 5 MB limit'
  return `Request failed (${status})`
}

export class ApiError extends Error {
  readonly status: number
  readonly serverMessage: string | undefined
  readonly fieldErrors: Record<string, string> | undefined
  readonly code: string | undefined

  constructor(
    status: number,
    serverMessage?: string,
    fieldErrors?: Record<string, string>,
    code?: string,
  ) {
    const clean = serverMessage?.trim()
    super(clean || defaultStatusMessage(status))
    this.name = 'ApiError'
    this.status = status
    this.serverMessage = clean || undefined
    this.fieldErrors = fieldErrors
    this.code = code
  }
}

async function parseErrorResponse(response: Response): Promise<ApiError> {
  let serverMessage: string | undefined
  let fieldErrors: Record<string, string> | undefined
  let code: string | undefined
  try {
    const text = await response.text()
    if (text) {
      const parsed = JSON.parse(text) as {
        message?: unknown
        error?: unknown
        code?: unknown
        errors?: Record<string, unknown>
      }
      if (typeof parsed.message === 'string' && parsed.message.trim()) {
        serverMessage = parsed.message.trim()
      } else if (typeof parsed.error === 'string' && parsed.error.trim()) {
        serverMessage = parsed.error.trim()
      }
      if (typeof parsed.code === 'string') code = parsed.code
      if (parsed.errors && typeof parsed.errors === 'object' && !Array.isArray(parsed.errors)) {
        const cleanErrors: Record<string, string> = {}
        for (const [k, v] of Object.entries(parsed.errors)) {
          if (typeof v === 'string' && v.trim()) cleanErrors[k] = v.trim()
        }
        if (Object.keys(cleanErrors).length > 0) fieldErrors = cleanErrors
      }
    }
  } catch {
    // Non-JSON error bodies fall back to status-based messages.
  }
  return new ApiError(response.status, serverMessage, fieldErrors, code)
}

type WorkspaceRequestOwner = {
  isCurrent: () => boolean
  expire: () => void
}

let captureSessionOwner: () => WorkspaceRequestOwner | undefined = () => undefined

export function registerSessionRequestOwner(capture: typeof captureSessionOwner) {
  captureSessionOwner = capture
  return () => {
    if (captureSessionOwner === capture) captureSessionOwner = () => undefined
  }
}

export function createApiClient(
  fetcher: typeof fetch = globalThis.fetch.bind(globalThis),
  captureOwner: typeof captureSessionOwner = () => undefined,
) {
  async function request(path: string, options: RequestInit = {}, owner?: WorkspaceRequestOwner, privateErrors = false) {
    const response = await fetcher(path, { ...options, credentials: 'same-origin' })
    if (owner && !owner.isCurrent()) throw new DOMException('Session changed', 'AbortError')
    if (response.status === 401) owner?.expire()
    if (!response.ok) {
      throw privateErrors ? new ApiError(response.status) : await parseErrorResponse(response)
    }
    return response
  }

  async function csrf(signal?: AbortSignal): Promise<Csrf> {
    const response = await request('/api/csrf', { cache: 'no-store', signal, redirect: 'error' })
    return response.json()
  }

  function checkPath(path: string) {
    const url = new URL(path, 'https://unimatelk.invalid')
    if (!path.startsWith('/api/') || !url.pathname.startsWith('/api/') ||
      url.origin !== 'https://unimatelk.invalid' || path.includes('\\')) {
      throw new TypeError('Expected a same-origin API path')
    }
  }

  async function read<T>(path: string, signal?: AbortSignal, protectedRequest = true): Promise<T> {
    checkPath(path)
    const owner = protectedRequest ? captureOwner() : undefined
    const response = await request(path, { method: 'GET', signal, redirect: 'error' }, owner)
    return response.json()
  }

  async function send(path: string, method: WriteMethod, body?: object, signal?: AbortSignal,
                      owner?: WorkspaceRequestOwner, ifMatch?: string, privateErrors = false) {
    const { headerName, token } = await csrf(signal)
    if (owner && !owner.isCurrent()) throw new DOMException('Session changed', 'AbortError')
    const headers = new Headers({ [headerName]: token })
    if (ifMatch !== undefined) headers.set('If-Match', ifMatch)
    const json = body !== undefined && !(body instanceof FormData)
    if (json) headers.set('Content-Type', 'application/json')
    return request(path, {
      method, headers, signal,
      redirect: path === '/logout' ? 'follow' : 'error',
      ...(privateErrors && { cache: 'no-store', referrerPolicy: 'no-referrer' }),
      body: json ? JSON.stringify(body) : body as FormData | undefined,
    }, owner, privateErrors)
  }

  async function changeSession(path: string, body: Login | Signup) {
    const response = await send(path, 'POST', body)
    if (response.status !== 200) throw new Error('Unexpected session change response.')
    // Each later mutation also obtains its own token. Never replay a session change.
    await csrf()
  }

  async function mutate<T>(path: string, method: WriteMethod, body?: object, signal?: AbortSignal): Promise<T | undefined> {
    checkPath(path)
    const response = await send(path, method, body, signal, captureOwner())
    if (typeof window !== 'undefined' && /^\/api\/(?:requests\/|safety\/|reports\/|my\/roommate-availability$)/.test(path)) {
      window.dispatchEvent(new Event(notificationChanged))
    }
    return response.status === 204 ? undefined : response.json()
  }

  async function removePhoto(path: '/api/profile/me/profile-photo' | '/api/profile/me/cover-photo', url: string) {
    const response = await send(path, 'DELETE', undefined, undefined, captureOwner(), JSON.stringify(url))
    if (response.status !== 204) throw new Error('The photograph removal could not be confirmed.')
  }

  async function enrollmentRequest(path: string, body: object, expectedStatus: number, signal?: AbortSignal) {
    const response = await send(path, 'POST', body, signal, undefined, undefined, true)
    if (response.status !== expectedStatus) throw new Error('Unexpected enrollment response.')
  }

  async function revokeSessions(path: string, body?: object, signal?: AbortSignal) {
    const response = await send(path, 'POST', body, signal, captureOwner(), undefined, true)
    if (response.status !== 204) throw new Error('Session revocation could not be confirmed.')
  }

  async function updateEmailChange(action: 'request' | 'resend' | 'cancel', body: object, signal?: AbortSignal) {
    const response = await send('/api/auth/email-change/' + action, 'POST', body, signal, captureOwner(), undefined, true)
    if (response.status !== (action === 'cancel' ? 200 : 202)) throw new Error('Unexpected email-change response.')
    return response.json() as Promise<EmailChangeSettings>
  }

  return {
    csrf,
    read,
    mutate,
    notifications: (before: string | null, signal?: AbortSignal) =>
      read<NotificationPage>('/api/notifications' + (before ? '?before=' + encodeURIComponent(before) : ''), signal),
    unreadNotifications: (signal?: AbortSignal) =>
      read<{ unreadCount: number }>('/api/notifications/unread', signal),
    markNotificationRead: (id: string) =>
      mutate(`/api/notifications/${encodeURIComponent(id)}/read`, 'POST'),
    currentUser: (signal?: AbortSignal) => read<CurrentUser>('/api/me', signal, false),
    identitySession: async (signal?: AbortSignal): Promise<IdentitySessionState | null> => {
      try {
        const response = await request('/api/auth/session', { cache: 'no-store', signal, redirect: 'error' }, undefined, true)
        const contentType = response.headers.get('Content-Type')?.trim() ?? ''
        const jsonMediaType = /^application\/json(?:[ \t]*;[ \t]*[!#$%&'*+.^_`|~\da-z-]+=(?:[!#$%&'*+.^_`|~\da-z-]+|"(?:[^"\\\r\n]|\\[^\r\n])*"))*$/i
        if (response.status !== 200 || !jsonMediaType.test(contentType)) throw new Error('Unexpected session response.')

        const payload: unknown = await response.json()
        if (!payload || typeof payload !== 'object' || Array.isArray(payload) ||
            !Object.hasOwn(payload, 'state') || Object.keys(payload).length !== 1) {
          throw new Error('Unexpected session response.')
        }
        const { state } = payload as { state: unknown }
        if (state === 'anonymous' || state === 'verification_required' || state === 'restricted' || state === 'authenticated') {
          return state
        }
        throw new Error('Unexpected session response.')
      } catch (error) {
        // Compatibility has no mapping. Its API guard returns 401 signed out and 404 signed in.
        if (error instanceof ApiError && (error.status === 401 || error.status === 404)) return null
        throw error
      }
    },
    verifyWorkspaceSession: (signal?: AbortSignal) => read<CurrentUser>('/api/me', signal),
    googleAvailability: async (signal: AbortSignal) => {
      const response = await request('/api/auth/google-availability',
        { cache: 'no-store', redirect: 'error', signal }, undefined, true)
      if (response.status !== 200 ||
          response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase() !== 'application/json') return false
      const payload: unknown = await response.json()
      return Boolean(payload && typeof payload === 'object' && !Array.isArray(payload) &&
        Object.keys(payload).length === 1 && Object.hasOwn(payload, 'enabled') &&
        (payload as { enabled: unknown }).enabled === true)
    },
    login: (body: Login) => changeSession('/api/auth/login', body),
    signup: (body: Signup) => changeSession('/api/auth/signup', body),
    startEnrollment: (email: string) => enrollmentRequest('/api/auth/signup', { email }, 202),
    resendEnrollment: (email: string) => enrollmentRequest('/api/auth/verification/resend', { email }, 202),
    confirmEnrollment: (body: { token: string; name: string; password: string }, signal: AbortSignal) =>
      enrollmentRequest('/api/auth/verification/confirm', body, 204, signal),
    recoveryAvailability: (signal?: AbortSignal) =>
      read<{ enabled: boolean }>('/api/auth/recovery-availability', signal, false),
    requestPasswordReset: async (email: string) => {
      const response = await send('/api/auth/forgot', 'POST', { email, modern: true })
      if (response.status !== 202) throw new Error('The recovery request could not be confirmed.')
    },
    resetPassword: async (token: string, newPassword: string) => {
      const response = await send('/api/auth/reset', 'POST', { token, newPassword })
      if (response.status !== 204) throw new Error('The password change could not be confirmed.')
    },
    changePassword: (body: { currentPassword: string; newPassword: string; confirmPassword: string }) =>
      revokeSessions('/api/auth/change-password', body),
    signOutAll: () => revokeSessions('/api/auth/logout-all'),
    emailChangeSettings: (signal?: AbortSignal) => read<EmailChangeSettings>('/api/auth/email-change', signal),
    requestEmailChange: (body: { newEmail: string; currentPassword: string }, signal?: AbortSignal) =>
      updateEmailChange('request', body, signal),
    resendEmailChange: (body: { issuedAt: string; currentPassword: string }, signal?: AbortSignal) =>
      updateEmailChange('resend', body, signal),
    cancelEmailChange: (issuedAt: string, signal?: AbortSignal) => updateEmailChange('cancel', { issuedAt }, signal),
    confirmEmailChange: (token: string, currentPassword: string, signal: AbortSignal) =>
      revokeSessions('/api/auth/email-change/confirm', { token, currentPassword }, signal),
    deleteLocalAccount: (currentPassword: string, acknowledgement: string) =>
      revokeSessions('/api/auth/account-deletion/local', { currentPassword, acknowledgement }),
    requestGoogleDeletion: (acknowledgement: string) =>
      enrollmentRequest('/api/auth/account-deletion/google/request', { acknowledgement }, 202),
    confirmGoogleDeletion: (token: string, acknowledgement: string, signal: AbortSignal) =>
      revokeSessions('/api/auth/account-deletion/google/confirm', { token, acknowledgement }, signal),
    logout: async () => {
      await send('/logout', 'POST')
    },
    myProfile: (signal?: AbortSignal) => read<MyProfile>('/api/my/profile', signal),
    updateMyProfile: (body: UpsertProfileInput, signal?: AbortSignal) =>
      mutate<MyProfile>('/api/my/profile', 'PUT', body, signal),
    uploadProfilePhoto: (file: File, signal?: AbortSignal) => {
      const form = new FormData()
      form.append('file', file)
      return mutate<{ url: string }>('/api/profile/me/profile-photo', 'POST', form, signal)
    },
    uploadCoverPhoto: (file: File, signal?: AbortSignal) => {
      const form = new FormData()
      form.append('file', file)
      return mutate<{ url: string }>('/api/profile/me/cover-photo', 'POST', form, signal)
    },
    removePortrait: (url: string) => removePhoto('/api/profile/me/profile-photo', url),
    removeCover: (url: string) => removePhoto('/api/profile/me/cover-photo', url),
    publicProfile: (userId: number, signal?: AbortSignal) =>
      read<PublicProfile>(`/api/profiles/${encodeURIComponent(String(userId))}?view=peer`, signal),
    myPublicId: (signal?: AbortSignal) => read<{ publicId: string }>('/api/users/me/public-id', signal),
    discoverStudents: (mode: 'publicId' | 'keyword', value: string, page: number, signal?: AbortSignal) =>
      read<DirectoryResults>(`/api/users/discover${buildQuery({ [mode]: value, page })}`, signal),
    myPreferences: (signal?: AbortSignal) => read<PreferencesDto>('/api/my/prefs', signal),
    updateMyPreferences: (body: Partial<PreferencesDto>, signal?: AbortSignal) =>
      mutate<PreferencesDto>('/api/my/prefs', 'PUT', body, signal),
    roommateAvailability: (signal?: AbortSignal) =>
      read<{ state: RoommateAvailability }>('/api/my/roommate-availability', signal),
    updateRoommateAvailability: (state: RoommateAvailability, signal?: AbortSignal) =>
      mutate<{ state: RoommateAvailability }>('/api/my/roommate-availability', 'PUT', { state }, signal),
    matchFeed: (filters: MatchFeedFilters = {}, signal?: AbortSignal) => {
      const query = buildQuery({
        campus: filters.campus,
        degree: filters.degree,
        year: filters.year,
        keyword: filters.keyword,
        page: filters.page ?? 0,
        size: filters.size ?? 10,
      })
      return read<MatchFeedResponse>(`/api/matches/feed${query}`, signal)
    },
    explainMatch: (userId: number, signal?: AbortSignal) =>
      read<ExplainMatchResponse>(`/api/matches/explain/${encodeURIComponent(String(userId))}`, signal),
    incomingRequests: (signal?: AbortSignal) => read<MatchRequestDto[]>('/api/requests/incoming', signal),
    outgoingRequests: (signal?: AbortSignal) => read<MatchRequestDto[]>('/api/requests/outgoing', signal),
    sendMatchRequest: (toUserId: number, purpose: ConnectionPurpose, signal?: AbortSignal) =>
      mutate<MatchRequestDto>(`/api/requests/${encodeURIComponent(String(toUserId))}`, 'POST', { purpose }, signal),
    acceptMatchRequest: (requestId: number, signal?: AbortSignal) =>
      mutate<MatchRequestDto>(`/api/requests/${encodeURIComponent(String(requestId))}/accept`, 'POST', undefined, signal),
    rejectMatchRequest: (requestId: number, signal?: AbortSignal) =>
      mutate<MatchRequestDto>(`/api/requests/${encodeURIComponent(String(requestId))}/reject`, 'POST', undefined, signal),
    cancelMatchRequest: (requestId: number, signal?: AbortSignal) =>
      mutate<MatchRequestDto>(`/api/requests/${encodeURIComponent(String(requestId))}`, 'DELETE', undefined, signal),
    friends: (signal?: AbortSignal) => read<FriendDto[]>('/api/friends', signal),
    chatRooms: (signal?: AbortSignal) => read<ChatRoomCard[]>('/api/chat/rooms', signal),
    setConversationMute: (roomId: number, muted: boolean) =>
      mutate<void>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/mute`, 'PUT', { muted }),
    chatMessages: (roomId: number, page = 0, size = 30, signal?: AbortSignal, window?: ChatHistoryWindow) => {
      const query = buildQuery({ page, size, ...window })
      return read<ChatMessagePage>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/messages${query}`, signal)
    },
    sendChatText: (roomId: number, content: string, signal?: AbortSignal, replyToMessageId?: number) =>
      mutate<ChatMessageDto>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/messages`, 'POST', { content, replyToMessageId }, signal),
    chatOriginal: (roomId: number, id: number, signal?: AbortSignal) =>
      read<ChatMessageDto>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/messages/${encodeURIComponent(String(id))}`, signal),
    deleteChatMessage: (roomId: number, id: number, everyone: boolean, signal?: AbortSignal) =>
      mutate<void>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/messages/${encodeURIComponent(String(id))}?everyone=${everyone}`,
        'DELETE', undefined, signal),
    acknowledgeChatRead: (roomId: number, messageIds: number[], signal?: AbortSignal) =>
      mutate<void>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/read`, 'POST', { messageIds }, signal),
    uploadChatImage: (roomId: number, file: File, signal?: AbortSignal, replyToMessageId?: number) => {
      const form = new FormData()
      form.append('file', file)
      if (replyToMessageId !== undefined) form.append('replyToMessageId', String(replyToMessageId))
      return mutate<ChatMessageDto>(`/api/chat/rooms/${encodeURIComponent(String(roomId))}/image`, 'POST', form, signal)
    },
    blockedUsers: (signal?: AbortSignal) => read<BlockedUserCard[]>('/api/safety/blocks', signal),
    blockUser: (userId: number, signal?: AbortSignal) =>
      mutate<BlockedUserCard>(`/api/safety/block/${encodeURIComponent(String(userId))}`, 'POST', undefined, signal),
    unblockUser: (userId: number, signal?: AbortSignal) =>
      mutate<{ ok: boolean }>(`/api/safety/block/${encodeURIComponent(String(userId))}`, 'DELETE', undefined, signal),
    reportUser: (userId: number, body: SafetyReportInput, signal?: AbortSignal) =>
      mutate<{ ok: boolean; reportId: number }>(`/api/safety/report/${encodeURIComponent(String(userId))}`, 'POST', body, signal),
    adminUsers: (
      filters: { query?: string; status?: string; role?: string; page?: number; size?: number } = {},
      signal?: AbortSignal,
    ) => {
      const query = buildQuery(filters)
      return read<AdminPagedResponse<AdminUserItem>>(`/api/admin/users${query}`, signal)
    },
    adminUser: (userId: number, signal?: AbortSignal) =>
      read<AdminUserItem>(`/api/admin/users/${encodeURIComponent(String(userId))}`, signal),
    adminUpdateUserRole: (userId: number, role: Exclude<AdminUserRole, 'MAIN_ADMIN'>, signal?: AbortSignal) =>
      mutate<AdminUserUpdate>(`/api/admin/users/${encodeURIComponent(String(userId))}/role`, 'PATCH', { role }, signal),
    adminUpdateUserStatus: (userId: number, status: AdminUserStatus, signal?: AbortSignal) =>
      mutate<AdminUserUpdate>(`/api/admin/users/${encodeURIComponent(String(userId))}/status`, 'PATCH', { status }, signal),
    adminReports: (
      filters: { status?: AdminReportStatus; query?: string; page?: number; size?: number } = {},
      signal?: AbortSignal,
    ) => {
      const query = buildQuery({
        status: filters.status ?? 'OPEN',
        query: filters.query,
        page: filters.page ?? 0,
        size: filters.size ?? 20,
      })
      return read<AdminPagedResponse<AdminReportItem>>(`/api/admin/reports${query}`, signal)
    },
    adminResolveReport: (
      reportId: number,
      body: { action: AdminResolveAction; note?: string },
      signal?: AbortSignal,
    ) => mutate<{ ok: boolean }>(`/api/admin/reports/${encodeURIComponent(String(reportId))}/resolve`, 'POST', body, signal),
    adminCases: (
      filters: { status?: AdminReportStatus; page?: number; size?: number } = {},
      signal?: AbortSignal,
    ) => {
      const query = buildQuery({
        status: filters.status ?? 'OPEN',
        page: filters.page ?? 0,
        size: filters.size ?? 20,
      })
      return read<AdminPagedResponse<ModerationCaseCard>>(`/api/admin/cases${query}`, signal)
    },
  }
}

export const api = createApiClient(undefined, () => captureSessionOwner())
