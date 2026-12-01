export type Session = { accessToken: string }
export type Me = { id: string; username: string; displayName: string; departmentId: string | null; roles: string[] }
export type Bucket = { type: string; status: string; count: number; approvedAmountCents: string }
export type Daily = { date: string; type: string; count: number; approvedAmountCents: string }
export type Statistics = {
  scope: 'PERSONAL' | 'DEPARTMENT'; departmentName: string | null; from: string; to: string
  timezone: string; computedAt: string; buckets: Bucket[]; daily: Daily[]
  tasks: { pending: number; done: number; cancelled: number } | null; allTimeDraftCount: number | null
}
export type ApplicationRow = {
  id: string; type: string; number: string; title: string | null; status: string; version: number
  amountCents: number | null; submittedAt: string | null; originalApplicationId: string | null
}
export type Page = { items: ApplicationRow[]; page: number; size: number; hasNext: boolean }

export class ApiError extends Error {
  constructor(public status: number, message: string) { super(message) }
}

export async function api<T>(path: string, token?: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  if (token) headers.set('Authorization', `Bearer ${token}`)
  if (init.body) headers.set('Content-Type', 'application/json')
  const response = await fetch(`/api/v1${path}`, { ...init, headers, credentials: 'same-origin', cache: 'no-store' })
  const body = await response.json().catch(() => null) as { message?: string; data: T } | null
  if (!response.ok) {
    const retry = response.headers.get('Retry-After')
    throw new ApiError(response.status, response.status === 429
      ? `登录尝试过于频繁，请在 ${retry || '稍后'} 秒后重试。`
      : body?.message || (response.status === 401 ? '登录已失效，请重新登录。' : '服务暂不可用，请稍后重试。'))
  }
  if (!body) throw new ApiError(response.status, '服务返回格式异常，请重试。')
  return body.data
}

export async function login(username: string, password: string): Promise<Session> {
  const csrf = await api<{ token: string; headerName: string }>('/auth/csrf')
  return api<Session>('/auth/login', undefined, {
    method: 'POST', headers: { [csrf.headerName]: csrf.token }, body: JSON.stringify({ username, password }),
  })
}
