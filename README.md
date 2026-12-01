# 企业审批系统

课程项目，当前已搭建前后端基础框架。

- `backend/`：Java 21、Spring Boot、Maven 六模块工程。
- `web/`：React、TypeScript、Vite 基础工程，尚未实现业务页面或引入 UI 组件库。
- `docs/`：设计、需求决策与开发记录。

首次使用请看 [框架启动与阅读指南](docs/框架启动与阅读指南.md)。

## 快速启动

采购与报销后端已接入共用审批、权限、附件、幂等和 Outbox；字段、接口与限制见 [采购实现](docs/采购后端实现.md) 和 [报销实现](docs/报销后端实现.md)。前端业务页面仍待实现。

Redis 登录限流的配置、故障策略与边界见 [第八批后端实现](docs/第八批后端实现.md)。

确认 `java -version` 与 `mvn -version` 都使用 Java 21，然后在项目根目录执行：

```powershell
cd backend
mvn verify
java -jar approval-bootstrap/target/approval-bootstrap-0.1.0-SNAPSHOT.jar
```

默认模式不连接数据库。访问 `http://localhost:8080/api/v1/system/status` 检查运行状态。
连接本机 MySQL 容器的步骤见启动指南。mysql 模式还需配置 JWT 密钥，见 [第二批后端实现](docs/第二批后端实现.md)。差旅审批接口已实现，范围见下方各批文档。

第一批用户与组织基础实现及本地初始化方式见 [第一批后端实现](docs/第一批后端实现.md)。

注册、管理员待确认列表和部门确认见 [第三批后端实现](docs/第三批后端实现.md)。Cookie 写请求需 CSRF，管理接口需管理员 Bearer 令牌；显式 Bearer 请求的 CSRF 策略见第四批说明。

差旅草稿、本人查询、版本控制与测试见 [第四批后端实现](docs/第四批后端实现.md)。后续技术方向见 [技术深化路线](docs/技术深化路线.md)。

私有附件、提交幂等、审批人快照与任务生成见 [第五批后端实现](docs/第五批后端实现.md)。已有演示数据库需核对新规则的岗位配置。

待办／已办、批准／驳回／撤回、历史和站内通知见 [第六批后端实现](docs/第六批后端实现.md)，包含并发控制、办理幂等、有限锁重试与测试说明。

Outbox 租约领取、HTTP 事件投递、有界线程池、退避重试与故障恢复见 [第七批后端实现](docs/第七批后端实现.md)。默认关闭外部投递；启用需要接收端地址与令牌，接收端须按事件 ID 去重。尚未接入真实邮件服务。

另开终端启动前端：

```powershell
cd C:\Users\32349\BS\web
npm ci
npm run dev
```

访问 `http://127.0.0.1:5173`。当前根组件为空，空白页面是预期结果。
开发 API 代理默认指向 `http://127.0.0.1:8081`，后端使用其他端口时需调整，详见 [前端说明](web/README.md)。
