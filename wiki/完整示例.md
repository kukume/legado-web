# 完整示例

两个示例使用同一个假设的接口，把 `https://api.example.com` 和字段名换成自己的即可。

## 接口返回的内容

正文 `/content?id=1`：

```json
{
  "content": "第一段\n第二段",
  "authorSay": { "text": "今天加更", "name": "作者名", "avatar": "/avatar.jpg", "time": "3小时前" }
}
```

评论数 `/count?chapter=…`（`-2` 是章末评论，`-3` 是作家说的评论）：

```json
{ "list": [
  { "index": 1, "count": 34 },
  { "index": -1, "count": 12 },
  { "index": -2, "count": 128 },
  { "index": -3, "count": 56 }
] }
```

评论列表 `/list?…`，回复 `/reply?…` 的格式相同：

```json
{
  "list": [
    { "id": "1", "name": "读者", "avatar": "/a.jpg", "badge": "书友", "content": "好看<img src=\"/smile.png\" alt=\"[微笑]\">", "time": "1小时前", "likes": 3, "replies": 5 }
  ],
  "next": "/list?page=2"
}
```

没有下一页时 `next` 为空。

## 规则书源

```json
{
  "bookSourceUrl": "https://api.example.com",
  "bookSourceName": "示例（规则）",
  "bookSourceType": 0,
  "enabled": true,
  "searchUrl": "/search?key={{key}}&page={{page}}",
  "ruleSearch": { "bookList": "$.books[*]", "name": "$.name", "author": "$.author", "bookUrl": "$.url" },
  "ruleBookInfo": { "name": "$.name", "author": "$.author", "tocUrl": "$.toc" },
  "ruleToc": { "chapterList": "$.chapters[*]", "chapterName": "$.title", "chapterUrl": "$.url" },
  "ruleContent": { "content": "$.content", "authorSay": "$.authorSay" },
  "ruleReview": {
    "enabled": true,
    "reviewSummaryUrl": "https://api.example.com/count?chapter={{encodeURIComponent(baseUrl)}}",
    "summaryListRule": "$.list[*]",
    "summaryParagraphIndexRule": "$.index",
    "summaryCountRule": "$.count",
    "reviewDetailUrl": "https://api.example.com/list?chapter={{encodeURIComponent(baseUrl)}}&para={{paraIndex}}&page={{page}}",
    "reviewDetailNextPageUrl": "$.next",
    "detailListRule": "$.list[*]",
    "detailIdRule": "$.id",
    "detailAvatarRule": "$.avatar",
    "detailNameRule": "$.name",
    "detailBadgeRule": "$.badge",
    "detailContentRule": "@js:JSON.stringify({ text: String(result.content), time: result.time, likeCount: result.likes, replyCount: result.replies })",
    "reviewQuoteUrl": "https://api.example.com/reply?id={{reviewId}}&page={{page}}",
    "replyListRule": "$.list[*]",
    "replyIdRule": "$.id",
    "replyAvatarRule": "$.avatar",
    "replyNameRule": "$.name",
    "replyContentRule": "@js:JSON.stringify({ text: String(result.content), time: result.time })"
  }
}
```

## 纯 JS 书源

```js
var config = {
  bookSourceUrl: 'https://api.example.com',
  bookSourceName: '示例（JS）',
  bookSourceType: 0,
};
var api = 'https://api.example.com';

function get(path) {
  return JSON.parse(java.ajax(path.indexOf('http') === 0 ? path : api + path));
}

function search(key, page) {
  return get('/search?key=' + encodeURIComponent(key) + '&page=' + page).books.map(function (b) {
    return { name: b.name, author: b.author, bookUrl: api + b.url };
  });
}

function getChapters(book) {
  return get(get(book.bookUrl).toc).chapters.map(function (c) {
    return { title: c.title, url: api + c.url };
  });
}

function getContent(chapter, book) {
  return get(chapter.url).content;
}

// 作家说，没有时返回 null
function getAuthorSay(chapter, book) {
  return get(chapter.url).authorSay;
}

// 各个位置的评论数：-1 标题，-2 章末，-3 作家说
function getReviewSummary(chapter, book) {
  return get('/count?chapter=' + encodeURIComponent(chapter.url)).list.map(function (x) {
    return { paraIndex: x.index, count: x.count };
  });
}

function toItem(x) {
  return {
    id: x.id, name: x.name, avatar: x.avatar, badge: x.badge,
    content: { text: x.content, time: x.time, likeCount: x.likes, replyCount: x.replies },
  };
}

function getReviewDetail(chapter, book, paraIndex, paraData, page) {
  var r = get('/list?chapter=' + encodeURIComponent(chapter.url) + '&para=' + paraIndex + '&page=' + page);
  // nextPageUrl 不为空表示还有下一页，下一页仍然调用这个函数，page 加 1
  return { items: r.list.map(toItem), nextPageUrl: r.next };
}

// 可选：查看更多回复
function getReviewReplies(chapter, book, paraIndex, paraData, reviewId, page) {
  return { items: get('/reply?id=' + reviewId + '&page=' + page).list.map(toItem) };
}
```

> 纯 JS 书源的函数参数里有 `chapter`，可以直接用 `chapter.url`；规则书源的段评网址里没有。
