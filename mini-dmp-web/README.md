# mini-dmp-web

`mini-dmp` 数据中台管理控制台前端，沿用 `mini-bi` 技术栈（Vue 3 + TypeScript + Arco Design + 现代极简 / 经典商务双主题 + 明暗模式）。

## 快速启动

请先确保 `mini-dmp` 后端单 JAR 服务已在 `8090` 端口运行，然后执行：

```bash
cd mini-dmp-web
npm install
npm run dev
```

浏览器打开 `http://localhost:5178` 即可访问（Vite 自动将 `/api` 代理至 `http://localhost:8090`）。
