# OCR 识别与用户确认

仅实现后端和私有识别服务，未制作上传/确认页面。报销附件 → 持久化识别任务 → 本地 Tesseract → 查询建议 → 用户修改并确认 → 更新草稿 → 正常提交。机器结果不直接成为报销金额或票据号码。

## 接口

全部需要登录，写请求还需有效员工身份、本人报销草稿及最新版本。Cookie 请求沿用既有 CSRF 规则；显式 Bearer 沿用现有策略。

1. `POST /api/v1/applications/reimbursement/{id}/ocr`

   Header：`Idempotency-Key: receipt-ocr-20261202-001`。

   Body：`{"attachmentId":"<附件 UUID>","expectedVersion":2}`。附件必须属于这份申请。返回任务 ID、状态等；创建任务不增加申请版本。相同 key 和内容返回同一任务，不同内容返回 409。每份申请最多创建 100 个任务（包括已完成任务）。

2. `GET /api/v1/receipt-ocr/{jobId}`

   返回 `PENDING / PROCESSING / SUCCEEDED / FAILED`、尝试次数、安全错误码、识别原文和建议字段（`receiptNumber / occurredOn / amountCents`），以及 `confirmedVersion`。需要当前申请的阅读权限；未分配的同岗位人员或管理员不能读取票据正文。未成功时 recognition 为 null。

3. `POST /api/v1/receipt-ocr/{jobId}/confirm`

   Header：新的 `Idempotency-Key`。Body：

   ```json
   {"expectedVersion":2,"expenseId":"<费用 UUID>","receiptNumber":"AB123456","occurredOn":"2026-12-01","amountCents":12345}
   ```

   确认字段由用户明确提交，可以修正机器建议；号码允许 null，日期/金额必须符合既有报销规则。费用必须仍关联该任务的附件，不能为无票费用。只替换该费用的号码、日期和金额，其他费用及原文不变；总额由后端重算。草稿增加一个版本，确认字段、时间与结果版本同事务留存，识别原始结果保留。相同确认 key/内容重放返回原结果；一个任务不能再次确认不同内容。以后需要调整可走正常草稿编辑接口。

已提交、撤回、驳回或已删除的材料不能通过旧 OCR 结果覆盖。草稿编辑期间版本变化返回 409，需刷新后确认。草稿或附件删除会级联删除相应 OCR 任务；提交后的附件沿用不可修改规则。

OCR 未开启时新建任务返回 `503 OCR_UNAVAILABLE`；已有结果仍可读取，已成功结果仍可人工确认。

## 调度、失败恢复与边界

- V16 数据库任务队列，`FOR UPDATE SKIP LOCKED` 短事务领取，90 秒租约、随机令牌、最多 3 次尝试。过期租约可被其他实例恢复；旧线程不能覆盖新结果。
- 有界线程池 2 线程/2 队列，获得执行槽位后才领取数据库任务。网络识别不在业务事务中执行，总请求上限 45 秒、响应体上限 64 KiB；拒绝策略不会把远程 OCR 转到请求线程运行。停机等待在途任务，未完成任务由租约恢复。
- 附件读取后再次核对 SHA-256。429、超时、网络及 5xx 退避重试；非法材料、认证错误等终止，失败原因不保存票据原文或密钥。识别只产生建议，重复执行不产生报销写入。
- 确认事务锁顺序为申请→任务，业务版本增加和确认审计一起提交或回滚；并发确认只更新草稿一次。
- 创建/确认使用 READ COMMITTED；取得申请锁后读取最新正文，防止较早任务查询的快照导致并发编辑丢失。
- `approval.ocr.threads.active`、`approval.ocr.queue.size` 记录执行器指标。失败任务可通过原查询接口查看，修复材料或服务后以新 key 创建新任务；不无限自动重试。

## 本地识别服务

`tools/ocr-service` 是私有 Python HTTP 网关，调用 Tesseract `chi_sim+eng`，PDF 使用 Poppler 渲染。JPEG/PNG/PDF 文件最大 10 MiB，图片最多 2000 万像素，PDF 最多 3 页，单次最多并发 2 个识别；临时文件随请求清理，不保存上传票据。Compose 限制内存/CPU/PID，使用非 root、只读文件系统和临时目录。令牌需要至少 24 位，不提交到仓库。

在项目根目录 PowerShell 启动：

```powershell
$env:OCR_SERVICE_TOKEN = '<自己生成的至少24位随机令牌>'
docker compose -f tools/ocr-service/compose.yaml up -d --build

# 在启动后端的同一个终端配置；后端以 mysql profile 运行，数据库/JWT 参数沿用原配置。
$env:OCR_ENABLED = 'true'
$env:OCR_ENDPOINT = 'http://127.0.0.1:8090/recognize'
$env:OCR_ALLOW_LOCAL_HTTP = 'true'
```

后端同样读取 `OCR_SERVICE_TOKEN`。本机 HTTP 仅在显式允许且地址为 localhost/127.0.0.1 时接受；其他服务端点必须 HTTPS。地址由运维固定配置，不接受用户 URL，不跟随重定向。Compose 仅绑定本机端口。后端也运行在容器时，需要部署 HTTPS 内部入口并配置该地址。

停止：`docker compose -f tools/ocr-service/compose.yaml down`。不会删除 MySQL 或其他项目容器。

这不是发票验真平台。普通 OCR 对模糊、倾斜、手写、复杂表格会有误差，号码/日期/金额建议是文本规则提取，可能为空或不准确。用户确认后仍走既有重复票据预警、审批和权限链路。未接入商业 OCR、税务验真、自动报销或前端确认界面。

技术依据：[Tesseract 命令行](https://tesseract-ocr.github.io/tessdoc/Command-Line-Usage.html)、[Pillow 发行说明](https://pillow.readthedocs.io/en/stable/releasenotes/index.html)。

## 验证方式

本次完成全量 `clean verify -Pmysql-it`，随后针对最终并发编辑修复重跑单元测试与 OCR 集成测试。合计 171 项 Java 测试，0 失败、0 错误、0 跳过；OCR 集成测试 11 项包含真实网关闭环。另有私有网关 4 项 Python 验收测试通过（覆盖 PNG/JPEG/PDF）。未做生产容量或真实发票准确率评估。

- `ReceiptOcrIT`：独立 MySQL 验证人工确认、识别与确认分离、幂等、权限、旧版本、退避、永久失败、过期租约、附件完整性、并发确认、事务回滚。确定性引擎替身用于故障测试，不冒充 OCR 准确率验证。
- `HttpOcrEngineTest`：HTTP 鉴权及数据协议、状态码分类、响应体大小、读体总超时、配置与结果字段验证。
- 实际构建并运行 `bs-invoice-ocr:local`，`smoke_test.py` 对合成 PNG/JPEG/PDF 票据识别成功，同时验证错误令牌、坏图片、超过页数的 PDF；不是实际发票数据集上的准确率评估。
- 可在完整 Maven 集成测试中传入 `-Dtest.ocr.endpoint=http://127.0.0.1:18090/recognize`，执行真实 PNG 上传→Java HTTP 适配器→Tesseract→用户确认→报销提交闭环。该验收测试使用源码中的合成测试令牌，正式服务必须使用私有随机令牌。未传此属性时仅跳过这条需要外部网关的验收测试。
