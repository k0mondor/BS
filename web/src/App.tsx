import { useCallback, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import StatisticsPage from './pages/StatisticsPage'
import { api, login } from './services/api'
import type { Me } from './services/api'

export default function App() {
  const [session, setSession] = useState<{ token: string; me: Me } | null>(null)
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const tokenRef = useRef<string | null>(null)
  const logout = useCallback(() => {
    const token = tokenRef.current
    tokenRef.current = null
    setSession(null)
    if (token) void api('/auth/logout', token, { method: 'POST' }).catch(() => {
      setError('已退出当前页面，但服务器尚未确认注销。请恢复网络后重新登录并退出。')
    })
  }, [])
  async function submit(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError('')
    try {
      const grant = await login(username, password)
      const me = await api<Me>('/me', grant.accessToken)
      tokenRef.current = grant.accessToken
      setPassword(''); setSession({ token: grant.accessToken, me })
    } catch (failure) { setError(failure instanceof Error ? failure.message : '登录失败，请重试。') }
    finally { setBusy(false) }
  }
  if (session) return <StatisticsPage token={session.token} me={session.me} onLogout={logout} />
  return <main className="login-page"><div className="login-introduction"><p className="wordmark">企业审批</p><h1>申请进度，<br />一目了然。</h1><p>登录后查看个人申请、待办与统计。<br />部门负责人可查看本部门汇总。</p></div>
    <form className="login-form" onSubmit={submit}><h2>登录查看统计</h2>
      <label>用户名<input autoComplete="username" value={username} onChange={event => setUsername(event.target.value)} required maxLength={64} /></label>
      <label>密码<input type="password" autoComplete="current-password" value={password} onChange={event => setPassword(event.target.value)} required maxLength={72} /></label>
      {error && <p className="error-message" role="alert">{error}</p>}
      <button className="primary-button" disabled={busy}>{busy ? '正在登录…' : '登录'}</button>
      <p className="section-note">请使用已注册的企业账号。刷新页面后需要重新登录。</p>
    </form></main>
}
