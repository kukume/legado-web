# 评论内容和图片

## 内容的格式

`detailContentRule`、`replyContentRule` 可以返回普通文字，也可以返回 JSON（与 App 相同）：

```json
{ "text": "评论文字", "img": "配图地址", "audio": "语音地址", "audioDuration": 12, "time": "3小时前", "likeCount": 12, "replyCount": 5, "replyToName": "被回复的人", "replyToId": "被回复的评论 id" }
```

所有字段都可以省略。`replyToName` 和 `replyToId` 用于回复；有 `replyToId` 时，回复会排在它回复的那条后面，没有 `replyToName` 时自动补上对方的昵称。没有返回 `likeCount` 时不显示点赞图标；点赞数只用于显示，不能点击。

## 语音

- `audio`：语音地址，可以是相对地址，也可以带 `,{"headers":{…}}` 参数。由服务器带上书源的请求头和 Cookie 获取。评论和回复都可以有语音。
- `audioDuration`：语音秒数，可选。返回后，播放前就会显示时长；没有返回时，播放后才显示。接口返回毫秒时要除以 1000。这是本程序增加的字段，App 没有。

只有语音时可以省略 `text`。浏览器不支持的格式（如 amr、silk）无法播放。

## 图片和表情

评论、回复和作家说的文字里可以夹带 `<img>`：

```html
太好看了<img src="https://example.com/smile.png" alt="[微笑]">
```

| 图片原始大小 | 显示方式 |
| --- | --- |
| 宽和高都不超过 160 像素 | 当作表情，和文字一样高 |
| 宽或高超过 160 像素 | 单独占一行，点击可以放大 |

表情素材本身较大时，加上 `class="emoji"` 固定按表情显示：

```html
<img class="emoji" src="https://example.com/big.png" alt="[大哭]">
```

- 加载失败时显示 `alt` 的文字。
- 地址可以是 http(s)、相对地址或 base64 图片。带 `,{...}` 参数、`{{ }}` 或 `@js:` 的地址不加载，只显示 `alt`。
- 只识别 `<img>`，评论里的其他标签会当作普通文字显示。

## 把表情代码换成图片

网站返回 `[微笑]` 这样的代码时，在书源里替换：

```
"detailContentRule": "@js:\nvar map = { '[微笑]': 'smile.png', '[大哭]': 'cry.png' };\nString(result.content).replace(/\\[[^\\[\\]]+\\]/g, function (s) {\n  return map[s] ? '<img src=\"https://example.com/' + map[s] + '\" alt=\"' + s + '\">' : s;\n})"
```

也可以直接换成 Emoji 字符，这样在 App 里也能正常显示（App 不支持评论里的 `<img>`）。

> `$.content` 后面接 `@js:` 或 `##` 的写法只在本项目有效，在 App 里取不到内容。两边通用的写法是 `@js:String(result.content)…`。
