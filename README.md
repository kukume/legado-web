# 阅读 Web（legado-web）

把 [阅读（LegadoTeam/legado）](https://github.com/LegadoTeam/legado) 的书源引擎搬到服务端，用网页阅读：

- **后端**：Kotlin + Ktor 3 + Exposed 1.x，数据库支持 **SQLite / PostgreSQL**
- **前端**：Vue 3 + Vite + TypeScript + Pinia + Naive UI
- **书源引擎**：移植自 LegadoTeam/legado（引擎同步到`330e606c`），兼容阅读 3.0 书源 JSON 与纯 JS 书源
- **本地书籍**：上传 EPUB、TXT、MOBI、AZW3、AZW、UMD、PDF
- **规则**：替换规则、字典规则、TXT 目录规则
- **AI 章节梗概、前情提要**：可选，接入 OpenAI 兼容接口
- **备份与恢复**：与阅读 App 的备份 zip 互通（书架、进度、书签、书源、各类规则、订阅），支持 WebDAV

> 本项目不内置任何书源，只提供通用的规则解析工具。请遵守所在地法律，仅用于合法获取的内容。

## 插件

配合自己部署的服务使用，在编辑器或浏览器里阅读书架上的书，进度自动同步（只支持文字书）。安装后在插件设置里填写服务器地址和 API Key（在网页“我的 → API Key”中创建）：

- **IntelliJ IDEA 等 JetBrains IDE**：[JetBrains Marketplace](https://plugins.jetbrains.com/plugin/35535-legado)
- **VS Code**：[Visual Studio Marketplace](https://marketplace.visualstudio.com/items?itemName=kukume.legado)
- **Chrome**：[Chrome 应用商店](https://chromewebstore.google.com/detail/legado/njappejehnajddonoeobmipfighpfhnd)

## 快速开始

### Docker

```bash
docker compose up -d

# 更新到最新版本
docker compose pull && docker compose up -d
```

打开 `http://服务器IP:8955`（端口在 `docker-compose.yml` 中修改），第一个注册的账号就是管理员。

镜像在 Docker Hub（`kukume/legado-web`）和 GitHub（`ghcr.io/kukume/legado-web`）上同步发布，使用后者时换成 `docker-compose.ghcr.yml`。

用本地代码构建镜像：

```bash
docker compose -f docker-compose.build.yml up -d --build
```

不用 Compose 时：

```bash
docker run -d --name legado-web -p 8955:8080 -v ./data:/data -e TZ=Asia/Shanghai -e PUID=1000 -e PGID=1000 kukume/legado-web:latest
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

### 浏览器（可选）

书源用到 `webView`、资源嗅探或远程浏览器登录时才需要。取消 `docker-compose.yml` 中 `browser` 服务的注释并启动，然后在“系统设置 → 浏览器调试地址”中填写 `http://browser:9222`。

## 许可证

书源引擎代码移植自 [LegadoTeam/legado](https://github.com/LegadoTeam/legado)（GPL-3.0），本项目同样以 **GPL-3.0** 发布。
