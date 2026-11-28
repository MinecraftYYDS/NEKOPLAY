# NEKOPLAY 插件接口（Plugin API v3）

NEKOPLAY 本体完全中立，不内置任何在线音源与重型特色扩展。**新功能默认用插件实现**：本体只提供稳定、通用的积木（播放控制、曲库读取、界面请求、定时器、入口与菜单挂载点、页面控件），只有确实需要原生能力的功能才改本体。在线音源、功能扩展、声明式页面与特色动效引擎均以 **JS 插件** 形式运行在跨端内置的 QuickJS 环境中（Android / Windows / macOS / Linux / iOS 一致），通过宿主注入的 `nk` 对象与系统交互。

---

## 插件类型（`@type`）

| `@type` | 注册入口 | 定位与职责 |
|---|---|---|
| `source`（默认） | `nk.register({...})` | 音源插件：曲库、搜索、取流、歌词、评论、歌单、登录等 |
| `feature` | `nk.registerFeature({...})` | 功能插件：槽位扩展（如 `@feature coverflow`、`@feature scrub`）、生命周期钩子、歌词后处理、热更新 `config()` |
| `page` | `nk.registerPage({...})` | 声明式页面插件：导出 `render(ctx)` 与 `onAction(action, payload)`，由原生 Compose 五端渲染 |
| `motion` | `nk.registerMotion({...})` | 动效引擎插件：导出 `profile()` 声明解析缓动曲线、通道时长与列表瀑布入场参数（多动效插件互斥生效） |

---

## 文件头元数据

脚本开头注释声明元数据，`@id` 必填（仅允许字母、数字、`_`、`-`），同 id 再次导入覆盖旧版本：

```js
// @id demo_plugin
// @name 示例插件
// @type feature
// @feature scrub
// @version 1.0.0
// @minHost 0.6.8
// @permissions player.control, storage
// @author 你的名字
// @desc 一句话说明
// @api 3                                    // 插件接口版本，新插件写 3
// @background true                          // 可选：常驻插件，App 启动时就运行（定时任务、后台记录）
// @search track,album,artist,playlist,user,lyric   // 仅 source 插件：支持的搜索类型
```

### 权限声明与守门（`@permissions`）
- 常用权限：`network`、`lan`、`storage`、`player.read`、`player.control`、`library.read`、`sensor.tilt`、`ui.sidebar`、`motion.profile`。
- **联网（`network`）**：`@api 2` 插件（含音源插件）必须声明 `network` 才能使用 `nk.http`，未声明时请求会被宿主拦截。`@api 1` 旧脚本保持兼容：音源插件或未写 `@permissions` 的脚本默认允许联网。
- **本机 / 局域网（`lan`）**：`@api 2` 插件访问 `localhost`、`127.*`、`10.*`、`172.16–31.*`、`192.168.*`、`169.254.*`、`*.local` 等地址时需额外声明 `lan`（如连接自建音乐服务器的插件）。宿主只检查 URL 里直接写的地址，不做 DNS 解析。
- **调用与响应上限**：单次插件方法调用超时为 60 秒（`myPlaylists` / `playlist` / `cloud` 为 120 秒，`login*` 为 180 秒）；`nk.http` 文本响应上限 8MB、`binary: true` 二进制响应上限 32MB。

---

## 接口版本与兼容规则

| 规则 | 说明 |
|---|---|
| `@api` | 插件用到的接口版本。高于本体支持的版本时，本体拒绝导入并提示更新；订阅里的插件显示「需要更新 NEKOPLAY」 |
| `@minHost` | 插件要求的最低本体版本，和 `@api` 同时检查 |
| 只增不减 | 同一个大版本内，本体只会新增能力，不会删除或改变已有能力的含义；旧插件不用改 |
| 能力探测 | 插件用 `nk.host.has('名字')` 判断本体有没有某个能力，没有就降级或提示，不要靠版本号猜 |

`nk.host.has` 可查询的能力名（新能力会继续往后加）：

| 分类 | 能力名 |
|---|---|
| 播放 | `player.read`、`player.control` |
| 曲库 | `library.read` |
| 界面 | `ui.toast`、`ui.open`、`ui.openUrl`、`ui.refresh`、`page.route` |
| 挂载点 | `entries.nav`、`entries.home`、`actions.track` |
| 事件 | `events.track`、`events.play`、`events.like` |
| 页面控件 | `nodes.switch`、`nodes.slider`、`nodes.select`、`nodes.input`、`nodes.image`、`nodes.item`、`nodes.progress`、`nodes.tracks` |
| 其它 | `timer`、`lyric.transform` |

### 什么时候需要改本体
- **用插件做**：新页面、设置页、工具、统计、和第三方服务对接、歌词处理、播放列表生成、菜单里的新动作、定时任务。
- **改本体**：需要新的原生能力（新的系统接口、音频处理、新的界面挂载点或控件）。改的时候按上面的规则加一个能力名，之后同类功能就都能用插件做了。

---

## 挂载点（API v3）

在注册对象里声明，本体启动插件后会记住，插件没在运行时入口也照常显示。

```js
nk.registerFeature({
  // 入口：出现在侧栏（手机在曲库页）或主页「发现」卡片里，点了打开插件页面
  entries: [{ id: 'later', title: '稍后再听', icon: 'clock', where: ['nav'], route: 'later' }],
  // 曲目菜单动作：列表长按、播放页「更多」里多出一项，点了调 onAction(id, { track })
  actions: [{ id: 'add', title: '稍后再听' }],
  render(ctx) { /* ctx.route 是入口里的 route，默认等于入口 id */ },
  async onAction(action, payload) { /* … */ },
});
```

| 字段 | 说明 |
|---|---|
| `entries[].where` | `nav`（默认）：桌面 / 平板侧栏、手机曲库页；`home`：主页「发现」卡片 |
| `entries[].icon` | 内置图标名：`home` `library` `search` `radio` `chart` `disc` `heart` `clock` `moon` `cloud` `download` `user` `gear` `image` `comment` `queue` `play` `folder` `send` `plus`；也可以直接给一段图标路径数据（与内置图标同格式） |
| `entries[].route` | 打开页面时放进 `ctx.route`，一个插件可以有多个入口、各自对应不同页面 |
| `actions[].where` | 目前只有 `track`（默认） |

## 宿主能力（API v3）

| 接口 | 权限 | 说明 |
|---|---|---|
| `nk.player.state()` | `player.read` 或 `player.control` | `{ playing, loading, index, mode, position, queueSize, track }` |
| `nk.player.queue()` | `player.read` 或 `player.control` | 当前播放队列（最多 500 首） |
| `nk.player.play()` / `pause()` / `toggle()` / `next()` / `prev()` / `seek(ms)` | `player.control` | 播放控制 |
| `nk.player.playTracks(tracks, start?, shuffle?)` | `player.control` | 用这些歌替换播放列表并开始播放 |
| `nk.player.enqueue(track, next?)` | `player.control` | 加入队列；`next: true` 时作为下一首 |
| `nk.library.playlists()` / `likedIds()` / `recent(n?)` | `library.read` | 歌单列表、喜欢的歌的 id、最近播放 |
| `nk.ui.toast(text)` | 无 | 弹一条提示 |
| `nk.ui.refresh()` | 无 | 让自己的页面重新 `render` |
| `nk.ui.open(target)` | 无 | 打开页面；只在用户正在看这个插件页面时生效，后台插件不能把用户带走 |
| `nk.ui.openUrl(url)` | 无 | 打开外部网址，本体会先弹窗问用户 |
| `setTimeout` / `setInterval` / `clearTimeout` / `clearInterval` / `nk.sleep(ms)` | 无 | 定时器：一次性至少 50ms、重复至少 1 秒，每个插件最多 32 个；有定时器在跑时插件不会被空闲回收 |

**曲目对象**：`{ id, title, artist, album, duration, cover, source }`。`id` 是本体里的 id，交回给本体时原样用；音源插件交给 `nk.player` 的曲目可以直接用自己的原始 id，本体会自动补上来源。

**打开目标**（`open` 返回值或 `nk.ui.open`）：`plugin:<id>`、`plugin:<id>/<route>`、`plugins`（插件中心）、`settings`、`coverflow`、`player`（播放页）、`search`。

**事件**（在注册对象里导出同名函数即可）：`onTrackChange(track)`、`onPlayState({ playing, id })`、`onLikeChange({ ...track, liked })`。

---

## 音源插件（`@type source`）

插件内所有 id 均为插件原始 id，宿主自动添加 `@插件id:` 前缀并在回调时剥离。

### 数据模型
| 类型 | 字段 |
|---|---|
| Track | `id`、`title`、`artist`、`album?`、`duration`（毫秒）、`cover?`、`artists?: [{id, name}]`、`albumId?`、`vip?` |
| Playlist | `id`、`name`、`count?`、`cover?`、`liked?`、`mine?`、`desc?` |
| Album | `id`、`name`、`cover?`、`artist?`、`year?`、`count?` |

### 常用能力方法
| 方法 | 说明 |
|---|---|
| `search(q, type, page)` | 按 `@search` 声明的类型分页搜索 |
| `stream(id, quality)` | 返回 `{url, ext?, kbps?, level?, trial?, message?}` 或 `{error}` |
| `lyric(id)` | 返回 `{lrc, tr?, yrc?}` |
| `playlist(id)` / `album(id)` / `artist(id)` / `artistAlbums(id, page)` | 歌单、专辑、歌手详情 |
| `toplists()` / `newAlbums()` / `newSongs()` / `daily()` / `fm()` / `recPlaylists()` / `square(cat, page)` | 首页与发现模块 |
| `comments(id, page)` / `commentFloor(...)` / `commentLike(...)` / `commentPost(...)` | 评论与楼中楼互动 |
| `account()` / `user(uid)` / `myPlaylists()` / `like(id, on)` / `signin()` | 账号、主页、收藏与签到 |
| `loginModes()` / `loginQr(mode)` / `loginCheck(key)` / `loginWeb(opt)` / `loginWebDone(url, cookie?)` / `setCookie(raw)` / `logout()` | 扫码 / 内嵌网页（支持地址拦截 `done` 或自动捕获 `cookieUrl` + `cookieMatch` + `clearCookie`）/ Cookie 通用登录 |

---

### 媒体规则（`media`，宿主 0.6.9+）

宿主不内置任何平台的 CDN 规则。如果音源的封面、音频或视频地址需要特定请求头（否则返回 403），或者封面可以通过改地址取不同尺寸的缩略图，在注册对象里声明 `media`：

```js
nk.register({
  media: [
    { hosts: ['img.example.com', 'cdn.example.net'],
      headers: { Referer: 'https://www.example.com/', Origin: 'https://www.example.com' },
      image: { query: 'size={s}x{s}', sizes: [160, 256, 512, 768] } },
    { hosts: ['pic.example.org'], image: { from: '/480/', to: '/{s}/', sizes: [150, 240, 480] } },
  ],
  async search(q, type, page) { /* … */ },
});
```

- `hosts`：按域名后缀匹配（`example.net` 也匹配 `a.example.net`），不能是本机或局域网地址。
- `headers`：只允许 `Referer`、`Origin`、`User-Agent`，用于图片加载、音频 / 视频播放和离线下载。
- `image`：封面缩略图改写方式。`from` / `to` 为子串替换（地址里要包含 `from`）；没有 `from` 时用 `query` 替换原查询串。`{s}` 会换成 `sizes` 中不小于显示像素的最小值。可选 `contains` 进一步限定地址必须包含的子串；`keepHttp: true` 时不把 `http` 升级为 `https`。同一域名有多条 `image` 规则时按声明顺序取第一条命中的。
- 规则在插件首次启动时读取并缓存，插件未运行时封面请求也能使用；只对已启用的音源插件生效。

## 功能 / 页面 / 动效插件（API v2）

### 1. 功能槽位（`@feature <slot>`）与热更新 `config()`

| 槽位 | 说明 | `config()` 支持字段 |
|---|---|---|
| `coverflow` | 解锁 3D 封面墙入口与手机横屏自动展开 | `wingAngle`（25–80）、`maxOpenScale`（1.0–2.0）、`spinDeg`（0–45）、`spineRatio`（0.06–0.18）、`thicknessDp`（0–14）、`reflectionAlpha`（0–0.55）、`portraitExpand`（bool）、`desktopSidebarToggle`（bool） |
| `scrub` | 解锁切歌按钮长按变速快进 / 快退 | `preset`（string）、`pitchShift`（bool，是否随转速变调）、`holdMs`（长按触发延迟 ms）、`minRate` / `maxRate`（倍率区间）、`accelMs`（电机加速时长 ms） |

### 2. 生命周期与管道钩子
- `onTrackChange(track)`：切歌回调
- `onPlayState(state)`：播放状态变化回调
- `transformLyric(track, lyric)`：歌词后处理管道
- `action(track)`：自定义快捷动作，返回 `{ toast?, open? }`（`open` 见上文「打开目标」）
- `onLikeChange(track)`：喜欢 / 取消喜欢（API v3，`track.liked` 为新状态）

### 3. 声明式页面（`render(ctx)` / `onAction(action, payload)`）
- 宿主传入 `ctx`：`{ hostVersion, api, route, platform, lang, wide, landscape, playing, track?, playlistCount, recentCount }`
- 支持 10 种原生 Compose 节点（跨五端一致渲染）：
  - 容器：`column` / `row` / `flow` / `card`（支持 `pad`, `gap`, `wrap`, `action`, `payload`, `grow`, `children`；`row` 在不含 `grow` 子项时默认自动换行，避免窄屏选项被裁切，亦可通过 `wrap: false` 强制单行）
  - 展示：`tag`（`text`）、`text`（`text`, `size`, `tone: "primary"|"sub"|"bad"`, `weight`, `lines`, `mono`）、`cover`（`url`, `size`, `title`, `revealKey?`, `geomPreview?`）、`divider`、`spacer`（`size`）
  - 交互：`button`（`text`, `primary`, `action`, `payload`, `input?: { title, hint }`：先弹输入框，输入值放进 `payload.value`）
- API v3 新增控件（带值的控件把用户选的值放进 `payload.value` 再派发 `onAction`）：

| 节点 | 字段 | `payload.value` |
|---|---|---|
| `switch` | `label`, `sub?`, `value`, `action` | 新的开关状态（布尔） |
| `slider` | `label`, `sub?`, `value`, `min`, `max`, `step?`, `unit?`, `action` | 松手时的数值 |
| `select` | `label?`, `options: ['a', …] 或 [{ value, label }]`, `value`, `action` | 选中项的 `value` |
| `input` | `label?`, `value?`, `hint?`, `submit?`（按钮文字）, `action` | 输入的文本 |
| `image` | `url`, `aspect?`（宽 / 高，默认 1.6）, `alt?`, `action?` | — |
| `item` | `title`, `sub?`, `cover?` 或 `icon?`, `trailing?`, `action?` | — |
| `progress` | `label?`, `value`（0–1） | — |
| `tracks` | `tracks: [曲目]`, `action?` | 没有 `action` 时点一首直接从它开始播放整列；有 `action` 时派发，`value` 是序号。长按出曲目菜单 |

- `onAction(action, payload)` 返回 `{ toast?, open?, refresh?, reloadLyrics? }`（`refresh` 默认 `true`，触发重新渲染并刷新 `config()`/`profile()`）。

### 4. 动效引擎（`@type motion` · `profile()`）
```json
{
  "name": "示例动效",
  "presetLabel": "标准",
  "quick": { "easing": "outExpo", "ms": 140 },
  "standard": { "easing": "outQuint", "ms": 300 },
  "page": { "easing": "outQuint", "ms": 420 },
  "crossfade": { "easing": "outQuint", "ms": 460 },
  "hero": { "easing": "spring", "damping": 0.82, "stiffness": 420 },
  "effects": {
    "hoverShiftDp": 5, "hoverTint": true, "pressScale": 0.985, "pageScale": true,
    "listStaggerMs": 24, "listSlideDp": 36,
    "originExpand": true, "originRipple": true, "originInherit": true,
    "originCornerDp": 18, "selectCoverScale": 1.10, "selectFontScale": 1.06,
    "geomReveal": true, "geomLineRatio": 0.34, "geomLineDp": 2.4,
    "geomReverse": true, "geomContainer": false, "geomAccent": true
  }
}
```
支持缓动名称：`outQuad` / `outCubic` / `outQuart` / `outQuint` / `outExpo` / `outExpoTail` / `outPow10` / `outCirc` / `outBack` / `outElasticHalf` / `outElasticQuarter` / `bezier`（配 `x1,y1,x2,y2`） / `spring`（配 `damping,stiffness`）。
`effects` 可选源点空间字段：`originExpand`（源点容器展开与原路回缩）、`originRipple`（列表点击邻近物理波纹联动）、`originInherit`（多级跳转与目标页内容动量继承）、`originCornerDp`（展开圆角变形 0–36dp）、`selectCoverScale` / `selectFontScale`（选中项封面与字体微放大倍率）。
`effects` 可选点线面几何展开字段：`geomReveal`（启用封面从左上角原点先拉顶边光束线再向下扫面展开）、`geomLineRatio`（拉线阶段时长占比 `0.18–0.55`，默认 `0.34`）、`geomLineDp`（光束线宽 `1–6dp`，默认 `2.4`）、`geomReverse`（切歌与收起时是否先反向「面 → 线 → 点」缩回左上顶点）、`geomContainer`（是否同步作用于子页面与播放页容器展开/收起）、`geomAccent`（扫描光束跟随主题强调色或前景色）。

---

## 宿主 API（`nk`）

```js
const r = await nk.http({ url, method, headers, json, form, body, redirect, binary, timeout });
// r = { status, url, headers: { [lowerName]: string[] }, body | bodyBase64 }
// 便捷方法：r.header('content-type') / r.cookies() / r.json()

nk.md5(text);
nk.md5Base64(b64);
nk.aes({ data, dataBase64, key, iv, mode: 'cbc', padding: true, decrypt: false });
nk.base64.encode(s); nk.base64.decode(b64);
nk.store.get(k); nk.store.set(k, v);
nk.log(...args);
nk.host; // { version, platform, lang } — lang 为当前界面语言（zh-CN / zh-TW / en / ja）
```

---

## 许可与责任说明

- NEKOPLAY 本体遵循仓库根目录 [LICENSE](../LICENSE)（保留全部所有权）；官方插件仓库 [`acnekot/NEKOPLAY_PLUGINS`](https://github.com/acnekot/NEKOPLAY_PLUGINS) 独立采用 **MIT** 开源许可证，两者边界清晰互不影响。
- 用户导入第三方插件或订阅时，客户端将展示首次安全与责任确认提示；第三方插件的内容与合规责任由其作者及使用者自行承担。

---

## 插件订阅（`index.json`）

官方插件仓库独立托管于 [`acnekot/NEKOPLAY_PLUGINS`](https://github.com/acnekot/NEKOPLAY_PLUGINS)（MIT 协议），默认订阅地址指向其 `index.json`（并自动以 jsDelivr 作为镜像兜底）：

```json
{
  "name": "订阅名",
  "plugins": [
    { "id": "demo", "name": "示例插件", "type": "feature", "version": "1.0.0", "api": 3, "author": "…", "desc": "…", "url": "demo.js" }
  ]
}
```
