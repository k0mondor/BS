import type { Statistics } from '../services/api'

export const types: Record<string, string> = { TRAVEL: '差旅', PURCHASE: '采购', REIMBURSEMENT: '报销' }
export const statuses: Record<string, string> = { DRAFT: '草稿', IN_REVIEW: '审批中', APPROVED: '已批准', REJECTED: '已驳回', WITHDRAWN: '已撤回' }

export function money(cents: string | number): string {
  const value = BigInt(cents)
  return `${(value / 100n).toLocaleString('zh-CN')}.${(value % 100n).toString().padStart(2, '0')}`
}

export default function StatisticsCharts({ data }: { data: Statistics }) {
  const counts = Object.entries(statuses).filter(([key]) => key !== 'DRAFT').map(([status, label]) => ({
    status, label, count: data.buckets.filter(bucket => bucket.status === status).reduce((sum, bucket) => sum + bucket.count, 0),
  }))
  const max = Math.max(1, ...counts.map(item => item.count))
  const days = new Map<string, number>()
  for (const item of data.daily) days.set(item.date, (days.get(item.date) || 0) + item.count)
  // 日期用 UTC 纯日期推进，避免浏览器所在时区和夏令时改变天数。
  const daily: { date: string; count: number }[] = []
  for (let day = new Date(`${data.from}T00:00:00Z`); day <= new Date(`${data.to}T00:00:00Z`); day.setUTCDate(day.getUTCDate() + 1)) {
    const date = day.toISOString().slice(0, 10)
    daily.push({ date, count: days.get(date) || 0 })
  }
  const maxDaily = Math.max(1, ...daily.map(item => item.count))
  const points = daily.map((item, index) => `${28 + index / Math.max(1, daily.length - 1) * 644},${132 - item.count / maxDaily * 100}`).join(' ')
  const total = counts.reduce((sum, item) => sum + item.count, 0)
  return <>
    <div className="chart-columns">
      <section className="chart-section" aria-labelledby="status-heading">
        <h2 id="status-heading">申请状态</h2><p className="section-note">共 {total.toLocaleString()} 份已提交申请 · 按当前状态</p>
        {counts.map(item => <div className="bar-row" key={item.status}>
          <span>{item.label}</span><div className="bar-track"><div className={`bar-fill status-${item.status.toLowerCase()}`} style={{ width: `${item.count / max * 100}%` }} /></div>
          <strong>{item.count.toLocaleString()}</strong>
        </div>)}
        {total === 0 && <p className="empty-note">这个日期范围内还没有已提交申请。</p>}
      </section>
      <section className="chart-section" aria-labelledby="amount-heading">
        <h2 id="amount-heading">已批准金额</h2><p className="section-note">人民币 · 按类型独立展示，不跨类型累计</p>
        <table className="amount-table"><thead><tr><th>业务类型</th><th>通过数量</th><th>金额（元）</th></tr></thead><tbody>
          {Object.entries(types).map(([type, label]) => {
            const approved = data.buckets.filter(item => item.type === type && item.status === 'APPROVED')
            const amount = approved.reduce((sum, item) => sum + BigInt(item.approvedAmountCents), 0n)
            return <tr key={type}><th scope="row">{label}</th><td>{approved.reduce((sum, item) => sum + item.count, 0)}</td><td>{money(amount.toString())}</td></tr>
          })}
        </tbody></table>
        <p className="section-note">差旅预算、采购批准额与报销额有不同含义，关联单据可能涉及同一笔业务。</p>
      </section>
    </div>
    <section className="trend-section" aria-labelledby="trend-heading"><h2 id="trend-heading">提交趋势</h2>
      <p className="section-note">北京时间每日提交数量，包含已驳回和已撤回申请</p>
      <p className="section-note">纵轴上限 {maxDaily} 份 · 横轴为提交日期</p>
      <svg viewBox="0 0 700 145" preserveAspectRatio="none" role="img" aria-label={`从 ${data.from} 到 ${data.to} 的申请提交趋势，共 ${total} 份`}>
        <line x1="28" y1="132" x2="672" y2="132" className="chart-axis" />
        <line x1="28" y1="32" x2="672" y2="32" className="chart-grid" />
        <polyline points={points} className="trend-line" />
        {daily.length === 1 && <circle cx="28" cy={132 - daily[0].count / maxDaily * 100} r="3" className="trend-point" />}
      </svg>
      <div className="trend-dates"><span>{data.from}</span><span>{data.to}</span></div>
      <details><summary>查看每日明细</summary><div className="daily-table"><table><thead><tr><th>日期</th><th>提交数量</th></tr></thead><tbody>
        {daily.map(item => <tr key={item.date}><td>{item.date}</td><td>{item.count}</td></tr>)}
      </tbody></table></div></details>
    </section>
  </>
}
