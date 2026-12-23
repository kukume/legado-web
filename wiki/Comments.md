# 段评和章末评论

段评使用书源的 `ruleReview`（纯 JS 书源用 `getReviewSummary` 等函数），字段与 App 相同。本项目增加了两个显示位置。

## 评论显示在哪里

由段落序号决定，也就是 `summaryParagraphIndexRule` 的结果，或纯 JS 书源返回的 `paraIndex`：

| 段落序号 | 显示位置 | App |
| --- | --- | --- |
| `1`、`2`、`3`… | 对应段落的末尾（正文的非空行，从 1 开始数） | 相同 |
| `-1` | 章节标题旁边 | 相同 |
| `-2` | 章节末尾的“本章说”按钮 | 不显示 |
| `-3` | [作家说](Author-Notes)卡片里 | 不显示 |

评论数为 0 时不显示入口。`0` 和小于 `-3` 的序号无效。

## 工作过程

1. 打开章节时请求 `reviewSummaryUrl`，得到每个位置的评论数。
2. 点击入口时请求 `reviewDetailUrl`，得到评论列表。
3. 滚动到底部时，按 `reviewDetailNextPageUrl` 的结果加载下一页。
4. 点“查看更多回复”时请求 `reviewQuoteUrl`。

四个位置共用同一套规则，用 `paraIndex` 区分。

## 网址里可以用的变量

| 变量 | 含义 | 可用位置 |
| --- | --- | --- |
| `baseUrl` | 章节地址 | 全部 |
| `paraIndex` | 段落序号 | 评论列表、回复 |
| `paraData` | `summaryParagraphDataRule` 的结果，没有写时为段落序号 | 评论列表、回复 |
| `page` | 页码，从 1 开始 | 评论列表、回复 |
| `reviewId` | `detailIdRule` 的结果 | 回复 |

> 网址里**没有 `chapter`**，写 `{{chapter.url}}` 会报错，请用 `{{baseUrl}}`。`baseUrl` 是目录规则 `chapterUrl` 取到的原样内容，目录里是相对地址时它也是相对地址。

```json
"reviewSummaryUrl": "https://api.example.com/count?chapter={{encodeURIComponent(baseUrl)}}",
"reviewDetailUrl": "https://api.example.com/list?chapter={{encodeURIComponent(baseUrl)}}&para={{paraIndex}}&page={{page}}",
"reviewQuoteUrl": "https://api.example.com/reply?id={{reviewId}}&page={{page}}"
```

## 接口不返回 -2 时

网站通常有单独的章末评论接口，用脚本把它的数量加进统计结果：

```
"summaryListRule": "@js:\nvar r = JSON.parse(result);\nvar list = r.paragraphs;\nlist.push({ index: -2, count: r.chapterCommentCount });\nlist"
```

章末评论的列表接口不同时，在网址里按 `paraIndex` 选择：

```
"reviewDetailUrl": "@js:\nif (paraIndex == '-2') 'https://api.example.com/chapter-comments?page=' + page;\nelse 'https://api.example.com/list?para=' + paraIndex + '&page=' + page"
```

## 更多回复

两种方式，由 `reviewQuoteUrl` 决定：

- **没有写 `reviewQuoteUrl`**：回复包含在评论里，`replyListRule` 等规则对每条评论执行。
- **写了 `reviewQuoteUrl`**：回复由这个网址单独获取，`replyListRule` 等规则对它的返回内容执行。评论里的 `replyCount` 大于已显示的回复数时，会出现“查看更多回复”。

`replyCount` 写在评论内容的 JSON 里，见[评论内容和图片](Comment-Content)。
