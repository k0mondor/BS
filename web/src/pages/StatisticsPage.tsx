import { useCallback, useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import StatisticsCharts, { money, statuses, types } from '../components/StatisticsCharts'
import { api, ApiError } from '../services/api'
import type { Me, Page, Statistics } from '../services/api'

function beijingDate() { return new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date()) }
function initialFrom() { const date = new Date(`${beijingDate()}T00:00:00Z`); date.setUTCDate(date.getUTCDate() - 29); return date.toISOString().slice(0, 10) }

export default function StatisticsPage({ token, me, onLogout }: { token: string; me: Me; onLogout: () => void }) {
  const [scope, setScope] = useState('PERSONAL')
  const [from, setFrom] = useState(initialFrom)
  const [to, setTo] = useState(beijingDate)
  const [type, setType] = useState('')
  const [statistics, setStatistics] = useState<Statistics | null>(null)
  const [page, setPage] = useState<Page | null>(null)
  const [keyword, setKeyword] = useState('')
  const [status, setStatus] = useState('')
  const [query, setQuery] = useState({ keyword: '', status: '', page: 1 })
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [departmentDenied, setDepartmentDenied] = useState(false)
  const [selection, setSelection] = useState<{ id: string; number: string; history: { action: string; actorName: string; comment: string; createdAt: string }[] } | null>(null)
  const sequence = useRef(0)

  const load = useCallback(async () => {
    const current = ++sequence.current
    setError(''); setDepartmentDenied(false); setBusy(true); setStatistics(null); setPage(null); setSelection(null)
    const params = new URLSearchParams({ scope, from, to })
    if (type) params.set('type', type)
    try {
      const data = await api<Statistics>(`/statistics?${params}`, token)
      if (sequence.current !== current) return
      setStatistics(data)
      if (scope === 'PERSONAL') {
        const search = new URLSearchParams({ from, to, page: String(query.page), size: '10', dateBy: 'SUBMITTED' })
        if (type) search.set('type', type)
        if (query.status) search.set('status', query.status)
        if (query.keyword) search.set('keyword', query.keyword)
        const rows = await api<Page>(`/applications?${search}`, token)
        if (sequence.current === current) setPage(rows)
      }
    } catch (failure) {
      if (sequence.current !== current) return
      if (failure instanceof ApiError && failure.status === 401) { onLogout(); return }
      if (failure instanceof ApiError && failure.status === 403 && scope === 'DEPARTMENT') setDepartmentDenied(true)
      setError(failure instanceof Error ? failure.message : '加载失败，请重试。')
    } finally { if (sequence.current === current) setBusy(false) }
  }, [token, scope, from, to, type, query, onLogout])

  useEffect(() => { void load(); return () => { sequence.current++ } }, [load])

  function search(event: FormEvent) { event.preventDefault(); setQuery({ keyword: keyword.trim(), status, page: 1 }) }
  async function history(id: string, number: string) {
    const current = sequence.current
    setError(''); setSelection(null)
    try {
      const data = await api<{ items: { action: string; actorName: string; comment: string; createdAt: string }[] }>(`/applications/${id}/history?page=1&size=100`, token)
      if (sequence.current === current) setSelection({ id, number, history: data.items })
    } catch (failure) {
      if (sequence.current !== current) return
      if (failure instanceof ApiError && failure.status === 401) { onLogout(); return }
      setError(failure instanceof Error ? failure.message : '无法读取历史。')
    }
  }
  const canDepartment = me.roles.includes('DEPARTMENT_MANAGER')
  return <div className="workspace">
    <header className="site-header"><a href="#main" className="wordmark">企业审批<span>查询与统计</span></a>
      <div className="account"><span>{me.displayName}</span><button className="text-button" onClick={onLogout}>退出登录</button></div>
    </header>
    <main id="main">
      <div className="page-heading"><div><h1>看清每一份申请。</h1><p>查看进度，了解申请分布与已批准金额。</p></div>
        <button className="secondary-button" disabled={busy} onClick={() => void load()}>{busy ? '正在更新…' : '刷新数据'}</button></div>
      <nav className="scope-tabs" aria-label="统计范围">
        <button aria-pressed={scope === 'PERSONAL'} onClick={() => { setScope('PERSONAL'); setQuery(current => ({ ...current, page: 1 })) }}>我的申请与待办</button>
        {canDepartment && <button aria-pressed={scope === 'DEPARTMENT'} onClick={() => { setScope('DEPARTMENT'); setDepartmentDenied(false) }}>本部门汇总</button>}
      </nav>
      <div className="filters"><label>开始日期<input type="date" value={from} max={to} onChange={event => { setFrom(event.target.value); setQuery(current => ({ ...current, page: 1 })) }} /></label>
        <label>结束日期<input type="date" value={to} min={from} onChange={event => { setTo(event.target.value); setQuery(current => ({ ...current, page: 1 })) }} /></label>
        <label>业务类型<select value={type} onChange={event => { setType(event.target.value); setQuery(current => ({ ...current, page: 1 })) }}><option value="">全部类型</option>{Object.entries(types).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
      </div>
      <p className="basis-note">按北京时间提交日期筛选，包含起止日期，最长 366 天。状态和金额反映当前审批结果，草稿不计入图表。</p>
      {error && <div className="error-message" role="alert"><p>{error}</p>{departmentDenied ? <button className="text-button" onClick={() => setScope('PERSONAL')}>返回我的申请</button> : <button className="text-button" onClick={() => void load()}>重试加载</button>}</div>}
      {busy && <p className="loading-message" role="status">正在读取申请与统计…</p>}
      {statistics && !busy && <>
        {statistics.departmentName && <p className="department-note">{statistics.departmentName} · 仅显示汇总，不扩大业务正文访问权限</p>}
        {statistics.tasks && <section className="task-strip" aria-label="我的待办统计">
          <div><span>待处理</span><strong>{statistics.tasks.pending}</strong></div><div><span>已办理节点</span><strong>{statistics.tasks.done}</strong></div>
          <div><span>已失效节点</span><strong>{statistics.tasks.cancelled}</strong></div><div><span>全部草稿</span><strong>{statistics.allTimeDraftCount}</strong></div>
          <p>待办按所选期间内提交的申请统计；草稿为当前类型下的全部草稿。</p>
        </section>}
        <StatisticsCharts data={statistics} />
        <p className="updated-note">数据计算于 {new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'medium', timeStyle: 'medium' }).format(new Date(statistics.computedAt))}（北京时间）</p>
      </>}
      {scope === 'PERSONAL' && <section className="application-section" aria-labelledby="list-heading"><h2 id="list-heading">我的已提交申请</h2>
        <form className="search-form" onSubmit={search}><label>标题或编号<input value={keyword} maxLength={100} onChange={event => setKeyword(event.target.value)} placeholder="搜索申请" /></label>
          <label>当前状态<select value={status} onChange={event => setStatus(event.target.value)}><option value="">全部状态</option>{Object.entries(statuses).filter(([key]) => key !== 'DRAFT').map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
          <button className="primary-button" disabled={busy}>查询</button></form>
        {page && <><div className="application-list">{page.items.length ? page.items.map(row => <article className="application-row" key={row.id}>
          <div><span className="row-type">{types[row.type]}</span><h3>{row.title || '未填写标题'}</h3><p className="application-number">{row.number}</p></div>
          <div className="row-result"><span>{statuses[row.status]}</span><strong>{row.amountCents === null ? '—' : `¥${money(row.amountCents)}`}</strong>
            <button className="text-button" onClick={() => void history(row.id, row.number)}>查看审批历史</button></div>
        </article>) : <p className="empty-note">没有符合条件的申请，试试调整日期或关键词。</p>}</div>
          <div className="pagination"><button className="secondary-button" disabled={query.page === 1 || busy} onClick={() => setQuery(current => ({ ...current, page: current.page - 1 }))}>上一页</button><span>第 {page.page} 页</span><button className="secondary-button" disabled={!page.hasNext || busy} onClick={() => setQuery(current => ({ ...current, page: current.page + 1 }))}>下一页</button></div></>}
        {selection && <section className="history-panel" aria-label="审批历史"><div className="history-heading"><h3>审批历史</h3><button className="text-button" onClick={() => setSelection(null)}>收起</button></div><p className="application-number">{selection.number}</p>
          <ol>{selection.history.map((item, index) => <li key={index}><strong>{({ SUBMITTED: '已提交', APPROVE: '批准', REJECT: '驳回', WITHDRAW: '撤回' } as Record<string, string>)[item.action] || item.action}</strong><span>{item.actorName}</span>{item.comment && <p>{item.comment}</p>}<time>{new Date(item.createdAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' })}</time></li>)}</ol>
        </section>}
      </section>}
    </main><footer>企业审批 · 数据仅在当前授权范围内展示</footer>
  </div>
}
