# 与 App 的差异

书源在服务器上执行，页面在浏览器里显示，因此有些行为和 App 不同。

## 需要浏览器的功能

`webView:true`、`java.webView()`、资源嗅探需要一个真正的浏览器。服务本身不带浏览器，请管理员在“系统设置 → 浏览器调试地址”里填写一个浏览器的调试地址（Chrome DevTools Protocol），没有配置时这些功能会报错。

- **Docker**：取消 `docker-compose.yml` 中 `browser` 服务的注释并启动，填 `http://browser:9222`。默认使用免费的 `chromedp/headless-shell`；遇到 Cloudflare 等人机验证过不去时，可以换成注释里的 CloakBrowser（需要申请免费 key）。
- **本地开发**：用 `chrome --remote-debugging-port=9222 --user-data-dir=<临时目录>` 启动浏览器，填 `http://127.0.0.1:9222`。

## 打开网页和验证码

| 方法 | 网页版的表现 |
| --- | --- |
| `java.startBrowserAwait` | 网页显示在弹窗里，用户点“完成”后脚本继续执行。系统设置里可以改为使用远程浏览器：在服务器的浏览器里打开，画面实时传到弹窗中操作，同一时间只能打开一个 |
| `java.getVerificationCode` | 弹窗显示验证码，等待输入。没有打开的页面时报错 |
| `java.showBrowser` | 在底部弹窗显示网页，不等待 |
| `java.openUrl` | http(s) 链接在新标签页打开 |
| `java.toast` / `longToast` | 在页面上提示 |

## Cookie

网页版读不到你自己浏览器里的 Cookie。需要在网页中登录的书源，可以手动粘贴 Cookie，或者使用远程浏览器登录。

## 并发率

`concurrentRate` 的两种写法都支持：

- `1000`：一次只发一个请求，上一个请求**结束** 1000 毫秒后才发下一个。
- `5/1000`：每 1000 毫秒最多 5 个请求。

同一个书源的所有用户共用这个限制。预加载和离线下载会让正在阅读的请求（正文、段评等）先走。封面、评论头像以及评论文字里夹带的图片不计入并发率。

## 内网地址

默认不允许书源访问本机和内网地址（如 `192.168.x.x`）。书源服务部署在内网时，请管理员在“系统设置 → 允许访问的内网地址”里添加，可以填主机名、IP 或网段。

## 公共书源

管理员可以把书源设为公共。其他用户可以使用，但不能查看、编辑、调试或导出它的内容。

## 脚本

- JS 由 Rhino 1.9.3 执行，支持大部分 ES6+ 语法。`for (const x of list)` 不支持，请写成 `for (let x of list)`。
- 不能调用 Android 类（`Packages.android.*`），常用的 `android.util.Base64` 可以使用。
- 不能读取服务器的文件、环境变量和系统属性。
- 解压只支持 zip，不支持 rar 和 7z。
- `java.getReadBookConfig()` 返回固定的默认值，因为排版设置保存在浏览器里。

## 暂不支持

- RSS 源
- 在线朗读引擎的登录界面（`loginUi`）
- PDF 只显示页面图像，不能选中文字和朗读
