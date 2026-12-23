# 错误提示

获取正文或目录失败时，阅读页会显示具体原因。书源不写任何东西也能得到大部分提示，需要更准确时可以自己给出。

## 自动显示的原因

| 情况 | 显示 |
| --- | --- |
| 返回 4xx、5xx，且没有取到内容 | `书源返回错误（HTTP 401）：需要登录` |
| 返回 200，没有取到内容，但 JSON 里有错误提示 | `书源返回：今日次数已用完` |
| 网站返回空白 | `内容为空：网站没有返回任何内容` |
| 规则没有匹配到 | `内容为空：规则没有取到内容` |
| 脚本写错了 | `书源脚本出错：ReferenceError: …` |

错误提示从返回的 JSON 对象里取，依次查找 `message`、`msg`、`errmsg`、`errMsg`、`error_msg`、`errorMessage`、`error`、`detail`，`error` 也可以是 `{"message": "…"}`。`success`、`ok`、`成功` 等不算错误。

只要取到了正文，就不会显示这些提示。

## 在书源里给出提示

在脚本里 `throw`，内容会原样显示：

```
"content": "@js:\nvar r = JSON.parse(result);\nif (r.needBuy) throw new Error('本章需要购买，请先在网站上订阅');\nr.content"
```

纯 JS 书源相同，`getContent` 和 `getChapters` 里都可以用：

```js
function getContent(chapter, book) {
  var r = JSON.parse(java.ajax(chapter.url));
  if (r.code !== 0) throw new Error(r.msg);
  return r.content;
}
```

> 不要把错误提示当作正文返回：它会被当成正文缓存，之后要刷新本章才会重新获取。

脚本出错的位置和源码只在书源调试里显示，不会出现在阅读页。
