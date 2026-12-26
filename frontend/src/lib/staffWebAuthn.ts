import { api, ApiError } from './api'

type PublicKeyId = { id: string; type: 'public-key' }
type AssertionOptions = Omit<PublicKeyCredentialRequestOptions, 'challenge' | 'allowCredentials'> & {
  challenge: string
  allowCredentials: PublicKeyId[]
}
type RegistrationOptions = Omit<PublicKeyCredentialCreationOptions, 'challenge' | 'user' | 'excludeCredentials'> & {
  challenge: string
  user: Omit<PublicKeyCredentialUserEntity, 'id'> & { id: string }
  excludeCredentials: PublicKeyId[]
}

function decode(value: string) {
  return Uint8Array.from(atob(value.replaceAll('-', '+').replaceAll('_', '/')), char => char.charCodeAt(0))
}

function encode(value: ArrayBuffer) {
  return btoa(String.fromCharCode(...new Uint8Array(value))).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '')
}

function descriptors(list: PublicKeyId[]) {
  return list.map(({ type, id }) => ({ type, id: decode(id) }))
}

export type StaffState = {
  configured: boolean
  available: boolean
  active: boolean
  fresh: boolean
  requiredVerifiedAuthenticators?: number
  keys: { id: string; verified: boolean; backupEligible: boolean; pinned?: boolean }[]
}

export type StaffRegistrationMethod = 'default' | 'android'

export function staffState(signal?: AbortSignal) {
  return api.read<StaffState>('/api/auth/staff', signal)
}

export async function assertStaffKey(purpose: 'sign-in' | 'step-up') {
  const path = '/api/auth/staff/' + purpose
  const options = await api.mutate<AssertionOptions>(path + '/options', 'POST')
  if (!options) throw new Error('Staff verification is unavailable.')
  const credential = await navigator.credentials.get({
    publicKey: { ...options, challenge: decode(options.challenge), allowCredentials: descriptors(options.allowCredentials) },
  })
  if (!(credential instanceof PublicKeyCredential) || !(credential.response instanceof AuthenticatorAssertionResponse)) {
    throw new Error('Staff verification was cancelled.')
  }
  const { response } = credential
  await api.mutate(path + '/finish', 'POST', {
    id: encode(credential.rawId),
    clientDataJSON: encode(response.clientDataJSON),
    authenticatorData: encode(response.authenticatorData),
    signature: encode(response.signature),
    userHandle: response.userHandle ? encode(response.userHandle) : null,
  })
}

export async function registerStaffKey(
  authorization: string, clearAuthorization: () => void, method: StaffRegistrationMethod = 'default',
) {
  const path = '/api/auth/staff/register'
  const options = await api.mutate<RegistrationOptions>(path + '/options', 'POST', { authorization })
  clearAuthorization()
  if (!options) throw new Error('Staff enrollment is unavailable.')
  const publicKey: PublicKeyCredentialCreationOptions & { hints?: string[] } = {
    ...options,
    challenge: decode(options.challenge),
    user: { ...options.user, id: decode(options.user.id) },
    excludeCredentials: descriptors(options.excludeCredentials),
  }
  if (method === 'android') {
    publicKey.authenticatorSelection = {
      ...publicKey.authenticatorSelection,
      authenticatorAttachment: 'cross-platform',
      residentKey: 'preferred',
    }
    publicKey.hints = ['hybrid']
  }
  const credential = await navigator.credentials.create({ publicKey })
  if (!(credential instanceof PublicKeyCredential) || !(credential.response instanceof AuthenticatorAttestationResponse)) {
    throw new Error('Staff enrollment was cancelled.')
  }
  await api.mutate(path + '/finish', 'POST', {
    id: encode(credential.rawId),
    attestationObject: encode(credential.response.attestationObject),
    clientDataJSON: encode(credential.response.clientDataJSON),
  })
}

export function removeStaffKey(id: string, lost: boolean) {
  return api.mutate('/api/auth/staff/remove', 'POST', { id, lost })
}

export function staffError(error: unknown) {
  if (error instanceof ApiError && error.status === 429) return 'Too many attempts. Please wait and try again.'
  if (error instanceof DOMException && (error.name === 'NotAllowedError' || error.name === 'AbortError')) {
    return 'Authenticator verification was cancelled or timed out.'
  }
  return 'Staff verification could not be completed. Check your authenticator or sign in again.'
}
