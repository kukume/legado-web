# 作家说

作者写在一章末尾的话，每章最多一条，以卡片显示在正文后面，不属于正文。

## 规则书源

在 `ruleContent` 里增加 `authorSay`，对正文页面执行。书源编辑页的“正文”分类里也有“作家说”一栏。

```json
"ruleContent": {
  "content": "$.content",
  "authorSay": "$.authorSay"
}
```

> `authorSay` 填的是**规则**，不是内容本身。

规则可以返回三种结果：

| 返回 | 效果 |
| --- | --- |
| 空、`null`，或只有空格 | 没有作家说，不显示卡片 |
| 文字 | 直接作为内容，名字用书籍作者，没有头像 |
| 对象或 JSON | 按下面的字段显示 |

| 字段 | 含义 | 为空时 |
| --- | --- | --- |
| `text` | 内容，可以夹带[图片和表情](Comment-Content) | 和 `img` 都为空时不显示卡片 |
| `img` | 配图地址 | 不显示配图 |
| `name` | 名字 | 显示书籍的作者 |
| `avatar` | 头像地址 | 不显示头像 |
| `time` | 时间，原样显示 | 不显示 |

图片地址可以是相对地址。

接口的字段名不同时，用脚本拼一个：

```
"authorSay": "@js:\nvar a = JSON.parse(result).author;\na ? JSON.stringify({ text: a.say, name: a.nick, avatar: a.head }) : ''"
```

正文有多页时，先对第一页执行，没有结果再对最后一页执行。

## 纯 JS 书源

增加可选函数 `getAuthorSay(chapter, book)`，在 `getContent` 之后调用，返回值与上面相同：

```js
function getAuthorSay(chapter, book) {
  var a = JSON.parse(java.ajax(chapter.url)).authorSay;
  return a ? { text: a.text, name: a.name, avatar: a.avatar } : null;
}
```

## 作家说的评论

段评统计返回序号 `-3`，卡片右下角就会显示“N 条评论”，点击后按 `paraIndex = -3` 请求评论列表。这一章没有作家说时，`-3` 的评论不显示。

## 需要知道的

- 作家说出错不影响正文，错误写在书源调试日志里（“获取作家说”）。
- 和正文一起缓存，离线时也能看。**修改规则后，已经缓存的章节要点“刷新本章”才会更新。**
- 不参与替换规则、朗读和搜索。
