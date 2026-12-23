# 书源特性

阅读 Web 兼容阅读 3.0 的书源 JSON 和纯 JS 书源。这里只写**本项目特有**的内容：App 里没有的扩展，以及同样的写法在网页版里的不同表现。通用的规则语法请看阅读 App 的书源教程。

## 扩展功能

| 功能 | 规则书源 | 纯 JS 书源 |
| --- | --- | --- |
| [章末评论](Comments) | 段评统计返回序号 `-2` | `getReviewSummary` 返回 `paraIndex: -2` |
| [作家说](Author-Notes) | `ruleContent.authorSay` | `getAuthorSay(chapter, book)` |
| [作家说的评论](Author-Notes#作家说的评论) | 段评统计返回序号 `-3` | `getReviewSummary` 返回 `paraIndex: -3` |
| [评论里的图片和表情](Comment-Content) | 评论文字里夹带 `<img>` | 相同 |
| [错误提示](Error-Messages) | 规则里 `throw new Error('原因')` | 函数里 `throw new Error('原因')` |

App 会忽略这些扩展，同一个书源可以两边通用。但在 App 里编辑保存后再导出，`authorSay` 可能丢失。

## 其他页面

- [完整示例](Examples)：可以直接套用的规则书源和纯 JS 书源
- [与 App 的差异](Differences)：浏览器、登录、并发率、内网地址、脚本限制
- [常见问题](FAQ)：改了规则没有效果、头像不显示等
