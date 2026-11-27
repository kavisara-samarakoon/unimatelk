type WriteMethod = 'POST' | 'PUT' | 'PATCH' | 'DELETE'
type Csrf = { headerName: string; token: string }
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
}
type Login = { email: string; password: string }
type Signup = Login & { name: string }

export class ApiError extends Error {
  readonly status: number

  constructor(status: number) {
    super(status === 401 ? 'Authentication required or credentials rejected'
      : status === 403 ? 'Request forbidden' : 'Request failed (' + status + ')')
    this.name = 'ApiError'
    this.status = status
  }
}

export function createApiClient(fetcher: typeof fetch = globalThis.fetch.bind(globalThis)) {
  async function request(path: string, options: RequestInit = {}) {
    const response = await fetcher(path, { ...options, credentials: 'same-origin' })
    if (!response.ok) throw new ApiError(response.status)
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

  async function read<T>(path: string, signal?: AbortSignal): Promise<T> {
    checkPath(path)
    const response = await request(path, { method: 'GET', signal, redirect: 'error' })
    return response.json()
  }

  async function send(path: string, method: WriteMethod, body?: object, signal?: AbortSignal) {
    const { headerName, token } = await csrf(signal)
    const headers = new Headers({ [headerName]: token })
    const json = body !== undefined && !(body instanceof FormData)
    if (json) headers.set('Content-Type', 'application/json')
    return request(path, {
      method, headers, signal,
      redirect: path === '/logout' ? 'follow' : 'error',
      body: json ? JSON.stringify(body) : body as FormData | undefined,
    })
  }

  async function changeSession(path: string, body?: Login | Signup) {
    await send(path, 'POST', body)
    // Each later mutation also obtains its own token. Never replay a session change.
    await csrf()
  }

  return {
    read,
    async mutate<T>(path: string, method: WriteMethod, body?: object, signal?: AbortSignal): Promise<T | undefined> {
      checkPath(path)
      const response = await send(path, method, body, signal)
      return response.status === 204 ? undefined : response.json()
    },
    currentUser: (signal?: AbortSignal) => read<CurrentUser>('/api/me', signal),
    login: (body: Login) => changeSession('/api/auth/login', body),
    signup: (body: Signup) => changeSession('/api/auth/signup', body),
    logout: () => changeSession('/logout'),
  }
}

export const api = createApiClient()
