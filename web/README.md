# 网页前端

React + TypeScript + Vite，不使用 UI 组件库。当前仅初始化工程，不包含业务页面；启动后显示空白页面是预期结果。

## 开发

在本目录执行：

```powershell
npm ci
npm run dev
```

浏览器打开 `http://127.0.0.1:5173`。使用已有锁文件时，`npm ci` 安装完全一致的依赖。

## 检查与构建

```powershell
npm run typecheck
npm run build
npm run preview
```

`build` 先检查 TypeScript，再输出到 `dist/`。`preview` 在 `http://127.0.0.1:4173` 预览构建结果，不是生产部署服务器。

## 目录

- `index.html`：网页入口，包含 React 挂载节点。
- `src/main.tsx`：把 React 应用挂载到网页。
- `src/App.tsx`：应用根组件，暂不渲染内容。
- `src/pages/`：业务页面，暂为空。
- `src/components/`：共享组件，暂为空。
- `src/services/`：后续接口调用，暂为空。
- `src/types/`：共享类型，暂为空。
- `src/styles/global.css`：保留为空，后续确定视觉后编写。
- `public/`：不经模块处理的静态文件。
- `vite.config.ts`：React 插件、开发端口和 API 代理。
- `tsconfig*.json`：浏览器代码与 Node 配置文件各自的 TypeScript 检查规则。
- `package.json`：npm 脚本、运行依赖与开发依赖。
- `package-lock.json`：锁定具体依赖版本，提交到 Git。

## 后端代理

开发服务器将 `/api` 请求转发到 `http://127.0.0.1:8081`，路径保持不变。
例如 `/api/v1/system/status` 转发到后端同名接口。该代理不负责认证授权。

需要使用 8080 等其他端口时，复制 `.env.example` 为 `.env.local`，修改 `API_PROXY_TARGET` 并重启 Vite。
不要把密码或令牌写进任何 `VITE_` 变量，带此前缀的变量可能进入浏览器代码。

API 代理只在 `npm run dev` 时生效；构建预览和生产部署需另行配置后端访问或反向代理。

原有中文需求与开发文档仍保存在根目录 `docs/`。参考 [Vite 官方指南](https://vite.dev/guide/)。
