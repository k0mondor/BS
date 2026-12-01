// 受控 API 替身验证页面行为和布局；真实权限与金额由 QueryIT 的 MySQL 测试验证。
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright')
const assert = require('node:assert/strict')
const path = require('node:path')
const fs = require('node:fs/promises')

async function run() {
  const output = path.resolve(process.env.QA_OUTPUT || '../backend/approval-bootstrap/target/statistics-qa')
  await fs.mkdir(output, { recursive: true })
  const browser = await chromium.launch({ headless: true, ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}) })
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1050 } })
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    let mode = 'normal'
    const searches = []
    await page.route('**/api/v1/**', async route => {
      const url = new URL(route.request().url())
      const send = (data, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify({ data, message: status === 403 ? '仅当前部门的在用负责人可查询部门汇总' : undefined }) })
      if (url.pathname.endsWith('/auth/csrf')) return send({ token: 'test-csrf', headerName: 'X-CSRF-TOKEN' })
      if (url.pathname.endsWith('/auth/login')) return send({ accessToken: 'browser-test-token' })
      if (url.pathname.endsWith('/auth/logout')) return send({ loggedOut: true })
      if (url.pathname.endsWith('/me')) return send({ id: '1', displayName: '测试负责人', username: 'test.manager', departmentId: '1', roles: ['EMPLOYEE', 'DEPARTMENT_MANAGER'] })
      if (url.pathname.endsWith('/statistics')) {
        if (mode === 'expired') return send(null, 401)
        if (url.searchParams.get('scope') === 'DEPARTMENT') return send(null, 403)
        const empty = mode === 'empty'
        return send({ scope: 'PERSONAL', departmentName: null, from: url.searchParams.get('from'), to: url.searchParams.get('to'), timezone: 'Asia/Shanghai', computedAt: '2026-12-02T00:00:00Z',
          buckets: empty ? [] : [{ type: 'PURCHASE', status: 'APPROVED', count: 91, approvedAmountCents: '9100000000000000' }, { type: 'TRAVEL', status: 'IN_REVIEW', count: 3, approvedAmountCents: '0' }],
          daily: empty ? [] : [{ date: '2026-12-01', type: 'PURCHASE', count: 91, approvedAmountCents: '9100000000000000' }], tasks: { pending: 3, done: 2, cancelled: 1 }, allTimeDraftCount: 1 })
      }
      if (url.pathname.endsWith('/applications')) {
        searches.push(Object.fromEntries(url.searchParams))
        const number = Number(url.searchParams.get('page'))
        return send({ items: mode === 'empty' ? [] : [{ id: `app-${number}`, type: 'PURCHASE', number: `PO-test-${number}`, title: `测试采购 ${number}`, status: 'APPROVED', version: 3, amountCents: 12345, submittedAt: '2026-12-01T01:00:00Z' }], page: number, size: 10, hasNext: number === 1 })
      }
      if (url.pathname.endsWith('/history')) return send({ items: [{ action: 'APPROVE', actorName: '测试审批人', comment: '同意', createdAt: '2026-12-01T02:00:00Z' }] })
      throw new Error(`Unexpected request ${url.pathname}`)
    })
    const login = async () => {
      await page.getByLabel('用户名', { exact: true }).fill('test.manager')
      await page.getByLabel('密码', { exact: true }).fill('test-password-only')
      await page.getByRole('button', { name: '登录', exact: true }).click()
      await page.getByRole('heading', { name: '申请状态', exact: true }).waitFor()
    }
    await page.goto(process.env.QA_URL || 'http://127.0.0.1:5173')
    await page.screenshot({ path: path.join(output, 'login-desktop.png'), fullPage: true })
    await login()
    await page.getByRole('heading', { name: '测试采购 1', exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '我的申请与待办', exact: true }).getAttribute('aria-pressed'), 'true')
    await page.getByText('91,000,000,000,000.00', { exact: true }).waitFor()
    await page.screenshot({ path: path.join(output, 'statistics-desktop.png'), fullPage: true })
    await page.setViewportSize({ width: 390, height: 844 })
    await page.screenshot({ path: path.join(output, 'statistics-mobile.png'), fullPage: true })
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true, 'mobile horizontal overflow')
    await page.getByLabel('标题或编号').fill('100%_literal')
    await page.getByRole('button', { name: '查询', exact: true }).click()
    await page.getByRole('heading', { name: '测试采购 1', exact: true }).waitFor()
    assert.equal(searches.at(-1).keyword, '100%_literal')
    await page.getByRole('button', { name: '下一页', exact: true }).click()
    await page.getByRole('heading', { name: '测试采购 2', exact: true }).waitFor()
    await page.getByRole('button', { name: '查看审批历史', exact: true }).click()
    await page.getByText('测试审批人', { exact: true }).waitFor()
    await page.getByRole('button', { name: '本部门汇总', exact: true }).click()
    await page.getByRole('button', { name: '返回我的申请', exact: true }).waitFor()
    await page.getByRole('button', { name: '返回我的申请', exact: true }).click()
    await page.getByRole('heading', { name: '申请状态', exact: true }).waitFor()
    mode = 'empty'
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await page.getByText('这个日期范围内还没有已提交申请。', { exact: true }).waitFor()
    await page.screenshot({ path: path.join(output, 'statistics-empty-mobile.png'), fullPage: true })
    mode = 'expired'
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await page.getByRole('heading', { name: '登录查看统计', exact: true }).waitFor()
    assert.deepEqual(errors, [])
    console.log('PASS: login, default scope, exact amount, search, pagination, history, denied department, empty, expired session, mobile overflow, browser errors')
    console.log(`Screenshots: ${output}`)
  } finally { await browser.close() }
}
run().catch(error => { console.error(error); process.exitCode = 1 })
