# 阅读 Web（legado-web）

把 [阅读（LegadoTeam/legado）](https://github.com/LegadoTeam/legado) 的书源引擎搬到服务端，用网页阅读：

- **后端**：Kotlin + Ktor 3 + Exposed 1.x，数据库支持 **SQLite / PostgreSQL**
- **前端**：Vue 3 + Vite + TypeScript + Pinia + Naive UI
- **书源引擎**：移植自 LegadoTeam/legado（引擎修复同步到`330e606c`），兼容阅读 3.0 书源 JSON 与纯 JS 书源
- **本地书籍**：上传 EPUB、TXT、MOBI、AZW3、AZW、UMD、PDF
- **规则**：替换规则、字典规则、TXT 目录规则
- **AI 章节梗概、前情提要**：可选，接入 OpenAI 兼容接口，详见下文
- **备份与恢复**：支持与阅读 App 的备份 zip 互通，可恢复 App 备份中的书架（含进度、分组、书签）、书源、替换规则、字典规则、TXT 目录规则、书源订阅，导出的 zip 也能在 App 中恢复；支持 WebDAV。

> 本项目不内置任何书源，只提供通用的规则解析工具。请遵守所在地法律，仅用于合法获取的内容。

## 插件

配合自己部署的服务使用，在编辑器或浏览器里阅读书架上的书，进度自动同步（只支持文字书）。安装后在插件设置里填写服务器地址和 API Key（在网页“我的 → API Key”中创建）：

- **IntelliJ IDEA 等 JetBrains IDE**：[JetBrains Marketplace](https://plugins.jetbrains.com/plugin/35535-legado)
- **VS Code**：[Visual Studio Marketplace](https://marketplace.visualstudio.com/items?itemName=kukume.legado)
- **Chrome**：[Chrome 应用商店](https://chromewebstore.google.com/detail/legado/njappejehnajddonoeobmipfighpfhnd)

## 快速开始

### Docker

```bash
docker compose up -d --build
```

打开 `http://服务器IP:8955`（端口在 `docker-compose.yml` 中修改），第一个注册的账号就是管理员。

也可以直接使用 GitHub Actions 构建好的镜像：

```bash
# 使用构建好的镜像，不在本机构建（端口、数据目录与 docker-compose.yml 相同）
docker compose -f docker-compose.ghcr.yml up -d

# 更新到最新版本
docker compose -f docker-compose.ghcr.yml pull && docker compose -f docker-compose.ghcr.yml up -d
```

不用 Compose 时：

```bash
docker run -d --name legado-web -p 8955:8080 -v ./data:/data -e TZ=Asia/Shanghai -e PUID=1000 -e PGID=1000 ghcr.io/kukume/legado-web:latest
```

### 本地开发

需要 JDK 25、Node 22.12+。

```bash
# 后端（开发时用 18080 端口，与前端代理一致；数据在 ./data）
PORT=18080 ./gradlew :server:run

# 前端（5173 端口，/api 自动代理到 18080，可用 LEGADO_API 修改）
cd web && npm install && npm run dev
```

```bash
# 检查缺少的翻译；加 -- --write 自动补上繁体、把缺少英文的条目写到 scripts/i18n-todo.json
cd web && npm run i18n
```

打包成单个 jar（包含前端）：

```bash
./gradlew :server:buildFatJar -PwithWeb
java -jar server/build/libs/legado-web.jar
```

## AI 章节梗概、前情提要

管理员在“管理 → 系统设置”中开启，填写 OpenAI 兼容接口的地址、API Key、模型（可以用 DeepSeek、通义千问、Ollama 等），并设置普通用户每天的次数（管理员不限）：

- **章节梗概**：阅读菜单中“梗概 → 章节梗概”，概括当前章节
- **前情提要**：隔了 3 天以上回来读时在页面顶部提示，也可以从菜单中打开，根据前 5 章写出前情
- 生成结果按章节内容保存，再次打开不再请求接口；不会把书名发给 AI，避免它凭记忆写出后面的情节

## 配置

`server/src/main/resources/application.yaml`，均可用环境变量覆盖：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PORT` | 8080 | 端口 |
| `LEGADO_DATA_DIR` | ./data | 数据目录（SQLite 数据库、缓存、自动生成的 JWT 密钥） |
| `LEGADO_DB_TYPE` | sqlite | `sqlite` 或 `postgres` |
| `LEGADO_DB_URL` | - | JDBC 地址，如 `jdbc:postgresql://localhost:5432/legado` |
| `LEGADO_DB_USER` / `LEGADO_DB_PASSWORD` | - | PostgreSQL 账号 |
| `LEGADO_JWT_SECRET` | 自动生成 | JWT 密钥（更换后所有用户需重新登录） |
| `LEGADO_ENGINE_SECRET` | 自动生成 | 书源登录信息的加密密钥，保存在 `dataDir/.engine-secret`，迁移数据时请一并保留 |
| `LEGADO_CORS` | - | 允许跨域的前端地址（前后端分开部署时使用） |
| `LEGADO_CAPTCHA_DISABLED` | false | 设为 `true` 时忽略“系统设置”里的人机验证（Cap 服务不可用、管理员登录不了时临时使用） |

## 书源兼容性

网页版的限制：

- `webView:true`、`java.webView()`、资源嗅探需要浏览器：服务本身不启动浏览器，在后台“系统设置”的“浏览器调试地址”中填写一个浏览器的调试地址（Chrome DevTools Protocol）。Docker 下取消 `docker-compose.yml` 中 `browser` 服务的注释另外启动（默认用免费的 Chromium 无界面浏览器 `chromedp/headless-shell`；遇到 Cloudflare 等人机验证过不去时可换成注释里的 CloakBrowser，需要申请免费 key），填 `http://browser:9222`；本地开发可用 `chrome --remote-debugging-port=9222 --user-data-dir=<临时目录>` 启动后填 `http://127.0.0.1:9222`
- `startBrowser` / `startBrowserAwait` 等打开的网页：默认下载网页在弹窗中显示；系统设置中开启“使用远程浏览器”后，在服务器的浏览器里打开并把画面实时传到弹窗中操作（同一时间只打开一个）
- rar / 7z 解压不支持（zip 支持）；RSS 源暂未实现；在线朗读引擎的登录界面（loginUi）暂不支持；PDF 只显示页面图像，不能选中文字、朗读
- 书源的 JS 由 Rhino 执行，支持大部分 ES6+ 语法；`for (const x of …)` 暂不支持，需写成 `for (let x of …)`
- 书源直接调用 Android 类（`Packages.android.*`）的写法无法运行（常用的 `android.util.Base64` 已提供兼容实现）


## 许可证

书源引擎代码移植自 [LegadoTeam/legado](https://github.com/LegadoTeam/legado)（GPL-3.0），本项目同样以 **GPL-3.0** 发布。