# 企业审批系统

课程项目，当前处于后端框架搭建阶段。

- `backend/`：Java 21、Spring Boot、Maven 六模块工程。
- `web/`：仅目录与空文件占位，尚未初始化前端依赖或页面。
- `docs/`：设计、需求决策与开发记录。

首次使用请看 [框架启动与阅读指南](docs/框架启动与阅读指南.md)。

## 快速启动

确认 `java -version` 与 `mvn -version` 都使用 Java 21，然后在项目根目录执行：

```powershell
cd backend
mvn verify
java -jar approval-bootstrap/target/approval-bootstrap-0.1.0-SNAPSHOT.jar
```

默认模式不连接数据库。访问 `http://localhost:8080/api/v1/system/status` 检查运行状态。
连接本机 MySQL 容器的步骤见启动指南。当前没有登录、审批等业务实现。
