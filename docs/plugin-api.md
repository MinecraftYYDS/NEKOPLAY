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
// @hosts api.example.com, cdn.example.com   // 可选：只访问这些域名（及子域名），安装确认框会显示
// @search track,album,artist,playlist,user,lyric   // 仅 source 插件：支持的搜索类型
```

### 安全模型（v3 冻结）

插件是别人写的代码，本体的原则是：**能力给得足，但每一项都要用户知情、可以收回**。

**1. 权限 = 声明 ∩ 授予。** 插件在 `@permissions` 里声明要什么，用户授予了什么另外记在本机，两者都有才生效。用户可以在插件详情页逐项收回或重新授予，立即生效；被收回的能力调用时报错（`没有 xxx 权限`），插件可以用 `nk.perms.has('xxx')` 先判断再降级。

| 权限 | 风险 | 给什么 |
|---|---|---|
| `storage` | 低 | `nk.store`：插件自己的设置和缓存，与其它插件隔离 |
| `motion.profile` / `sensor.tilt` / `ui.sidebar` | 低 | 动效、重力感应、临时收起侧栏 |
| `network` | 中 | `nk.http` 访问公网；可用 `@hosts` 限定域名 |
| `player.read` | 中 | 播放状态、队列，以及 `onTrackChange` / `onPlayState` 事件 |
| `player.control` | 中 | 播放控制（包含 `player.read`） |
| `library.read` | 中 | 歌单、喜欢、最近播放，以及 `onLikeChange` 事件 |
| `lyric` | 中 | `transformLyric`：拿到歌词并修改 |
| `lan` | 高 | 访问本机 / 局域网地址（只要 `lan`、不要 `network` 也可以，适合只连自建服务器的插件）（`localhost`、`127.*`、`10.*`、`172.16–31.*`、`192.168.*`、`169.254.*`、`100.64–127.*`、`*.local`、`*.lan` 等）；也管 `nk.lan.discover` 搜索局域网设备 |
| `lan.serve` | 高 | `nk.lan.serve`：把本地或已下载的歌临时放到局域网地址上，让音箱、电视来拉取（投放用，桌面端 0.7.1+） |

**2. 安装和更新时确认。** 低风险权限装上就给；中 / 高风险权限在安装前弹窗列出，用户可以逐项取消。更新时只对**新增**的中高风险权限再问一次，用户收回过的权限更新后不会自己回来；「全部更新」只自动更新不需要新权限的插件。插件既能读听歌数据又能联网时，确认框会单独提醒。不是从订阅安装的插件（网址、文件）额外提示来源无法核对。

**3. 网络守门（每一跳都查）。** 只允许 `http` / `https`；访问公网需要 `network`，本机 / 局域网地址需要 `lan`（两者各管各的）；声明了 `@hosts a.com, b.org` 时只能访问这些域名及其子域名（本机 / 局域网地址仍由 `lan` 决定）。重定向由本体逐跳跟随（最多 8 次），每个新地址都重新检查，重定向到另一个站点（注册域名不同）时不带 `Authorization` / `Cookie`，同一站点的子域名之间保留。本体只看地址字面，不做 DNS 解析。

**4. 事件也要权限。** 没有对应权限的插件收不到 `onTrackChange` / `onPlayState`（`player.read`）、`onLikeChange`（`library.read`），也不会进入歌词处理管道（`lyric`）。

**5. 界面不能被后台插件劫持。** `nk.ui.open` 和 `nk.ui.copy` 只在用户正在看这个插件的页面时生效；`nk.ui.openUrl` 一定先弹窗问用户。插件的页面只能用本体提供的原生控件，不能执行网页代码。

**6. 沙箱与资源上限。**

| 项目 | 上限 |
|---|---|
| 单次方法调用 | 60 秒（`myPlaylists` / `playlist` / `cloud` / `transformLyric` 120 秒，`login*` 180 秒） |
| 同步代码连续运行 | 8 秒，超过视为死循环，打断并停止插件 |
| JS 内存 | 每个插件 256MB |
| 同时进行的网络请求 | 每个插件 8 个，多的排队 |
| `nk.http` 响应 | 文本 8MB，`binary: true` 32MB |
| `nk.store` | 键 ≤ 200 字符，单个值 ≤ 1MB |
| 定时器 | 每个插件 32 个；间隔 ≥ 50ms |

插件之间互相隔离：各自独立的 JS 环境、独立的存储，没有插件间调用。插件不能读写文件、不能读剪贴板、不能执行原生代码。

**7. 订阅校验。** 订阅清单里的 `sha256` 是脚本的 SHA-256；本体下载后核对，对不上拒绝安装（防止镜像被篡改或未同步）。官方订阅由 `gen-index.py` 自动生成。

**旧版兼容**：`@api 1` 脚本中，音源插件或没写 `@permissions` 的脚本视为声明了 `network` 和 `lan`；`@api 2` 起必须显式声明。老版本装的插件第一次运行时按「声明的都已授予」迁移。

## 接口版本与兼容规则（v3 冻结）

**Plugin API v3 已冻结**：下面列出的元数据、注册对象字段、`nk.*` 接口、页面控件、权限名和返回值格式，含义不再改变、不会删除。之后只会**新增**能力（在 `nk.host.features` 里多一个名字），旧插件不用改。真有不兼容的改动时会出 `@api 4`，`@api 3` 插件继续按本文档运行。


| 规则 | 说明 |
|---|---|
| `@api` | 插件用到的接口版本。高于本体支持的版本时，本体拒绝导入并提示更新；订阅里的插件显示「需要更新 NEKOPLAY」 |
| `@minHost` | 插件要求的最低本体版本，和 `@api` 同时检查 |
| 只增不减 | 同一个大版本内，本体只会新增能力，不会删除或改变已有能力的含义；旧插件不用改 |
| 能力探测 | 插件用 `nk.host.has('名字')` 判断本体有没有某个能力，没有就降级或提示，不要靠版本号猜 |

`nk.host.has` 可查询的能力名（新能力会继续往后加）：

音源的独立登录槽与仅在线取流见 [独立播放会话](plugin-source-sessions.md)。

| 分类 | 能力名 |
|---|---|
| 播放 | `player.read`、`player.control` |
| 曲库 | `library.read` |
| 界面 | `ui.toast`、`ui.open`、`ui.openUrl`、`ui.refresh`、`page.route` |
| 挂载点 | `entries.nav`、`entries.home`、`actions.track`、`menu.track`（菜单项定位 / 按来源显示 / 隐藏内置项） |
| 局域网 | `lan.serve`、`lan.discover`（只有桌面端有，见「局域网投放」） |
| 底座（多设备） | `player.snapshot`、`events.player`、`player.mode`、`player.resolveTrack`、`player.handoff`、`events.on`、`ui.confirm`、`ui.prompt`、`ui.choose`、`net.pair`、`net.session`，见 [插件底座接口](plugin-api-base.md) |
| 事件 | `events.track`、`events.play`、`events.like` |
| 页面控件 | `nodes.switch`、`nodes.slider`、`nodes.select`、`nodes.input`、`nodes.image`、`nodes.item`、`nodes.progress`、`nodes.tracks` |
| 其它 | `timer`、`lyric.transform`、`crypto.sha`、`crypto.hmac`、`ui.copy`、`net.hosts`、`perms.query` |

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
  actions: [
    { id: 'add', title: '稍后再听', after: 'queue' },              // 插到「加入播放队列」后面
    { id: 'tag', title: '查看本地标签', sources: ['local'] },       // 只对本地歌显示
  ],
  // 隐藏曲目菜单的内置项（宿主 0.7.1+，用 nk.host.has('menu.track') 判断）
  menu: { hide: ['vst'] },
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
| `actions[].after` / `before` | 插到某个内置项后面 / 前面（id 见下表）；锚点不存在（被隐藏了、这首歌没有这一项）或不写时放到菜单最后。多个插件动作挂同一个锚点时按声明顺序排 |
| `actions[].sources` | 只对这些来源的歌显示：音源插件 id（如 `netease`），本地 / WebDAV 的歌是 `local`；不写都显示 |
| `actions[].danger` | `true` 时红字显示（删除类操作） |
| `menu.hide` | 要隐藏的内置项 id 列表；插件详情页会列出来，关掉插件就恢复 |

音源插件和功能插件都可以声明 `actions` / `menu`，点了都调插件自己的 `onAction(id, { track })`。

曲目菜单内置项 id（只增不减；有些项只在条件满足时出现）：

| id | 项 | id | 项 |
|---|---|---|---|
| `next` | 下一首播放 | `comments` | 查看评论 |
| `queue` | 加入播放队列 | `wiki` | 音乐百科（音源实现了 `songWiki`） |
| `like` | 喜欢 / 取消喜欢 | `card` | 歌词卡片 |
| `artist` | 歌手（每位歌手一项） | `offset` | 歌词偏移（正在播放的歌） |
| `album` | 专辑 | `effects` | 效果器 / 均衡器 |
| `addToPlaylist` | 添加到歌单 | `vst` | VST 插件 / 可视化仪 |
| `removeFromPlaylist` | 从这个歌单删除 | `similar` | 相似歌曲 |
| `download` / `deleteDownload` | 下载 / 删除下载 | `playlists` | 包含这首歌的歌单 |

## 宿主能力（API v3）

| 接口 | 权限 | 说明 |
|---|---|---|
| `nk.player.state()` | `player.read` 或 `player.control` | `{ playing, loading, index, mode, position, queueSize, track }` |
| `nk.player.queue()` | `player.read` 或 `player.control` | 当前播放队列 |
| `nk.player.play()` / `pause()` / `toggle()` / `next()` / `prev()` / `seek(ms)` | `player.control` | 播放控制 |
| `nk.player.playTracks(tracks, start?, shuffle?)` | `player.control` | 用这些歌替换播放列表并开始播放 |
| `nk.player.enqueue(track, next?)` | `player.control` | 加入队列；`next: true` 时作为下一首 |
| `nk.library.playlists()` / `likedIds()` / `recent(n?)` | `library.read` | 歌单列表、喜欢的歌的 id、最近播放 |
| `nk.ui.toast(text)` | 无 | 弹一条提示 |
| `nk.ui.refresh()` | 无 | 让自己的页面重新 `render` |
| `nk.ui.open(target)` | 无 | 打开页面；只在用户正在看这个插件页面时生效，后台插件不能把用户带走 |
| `nk.ui.openUrl(url)` | 无 | 打开外部网址，本体会先弹窗问用户 |
| `nk.ui.copy(text)` | 无 | 复制到剪贴板；只在用户正在看这个插件页面时生效 |
| `nk.crypto.sha1(data, enc?)` / `sha256(data, enc?)` / `hmac(alg, key, data, enc?)` | 无 | 摘要 / 签名，输出小写十六进制；`enc: 'base64'` 表示输入是 base64；`alg` 为 `sha1` / `sha256` |
| `nk.perms.has(name)` | 无 | 自己的某项权限是否生效（用户可能收回了） |
| `setTimeout` / `setInterval` / `clearTimeout` / `clearInterval` / `nk.sleep(ms)` | 无 | 定时器：间隔至少 50ms，每个插件最多 32 个；有定时器在跑时插件不会被空闲回收 |

| `nk.lan.serve(track, { peer? })` | `lan.serve` | 给一首本地或已下载的歌开一个局域网地址，返回曲目对象加 `{ url, mime, size, ext }`（见下面「局域网投放」） |
| `nk.lan.stop(url?)` | `lan.serve` | 收回一个地址；不给 `url` 收回自己开过的全部。返回收回了几个 |
| `await nk.lan.discover({ st?, timeout? })` | `lan` | SSDP 搜索局域网设备，返回 `[{ location, st, usn, server }]` |

**曲目对象**：`{ id, title, artist, album, duration, cover, source }`。`id` 是本体里的 id，交回给本体时原样用；音源插件交给 `nk.player` 的曲目可以直接用自己的原始 id，本体会自动补上来源。

**打开目标**（`open` 返回值或 `nk.ui.open`）：`plugin:<id>`、`plugin:<id>/<route>`、`plugins`（插件中心）、`settings`、`coverflow`、`player`（播放页）、`search`。

**局域网投放**（宿主 0.7.1+，只有桌面端，用 `nk.host.has('lan.serve')` 判断）：给 DLNA / UPnP 投放这类插件用，本体只管开地址和搜设备，让设备播放（AVTransport 之类）由插件自己用 `nk.http` 发（需要 `lan`）。
- `serve` 只认本地歌（扫描到的本地音乐）和已下载的歌，WebDAV 和没下载的在线歌会报错；格式按扩展名认：mp3、flac、m4a / mp4、aac、ogg / opus、wav、wma、ape。
- `peer` 写接收端的局域网地址（如 `192.168.1.8`），本体用对着它的那块网卡的地址拼 `url`；不写时挑一块像局域网的网卡。
- 地址带随机令牌，只回应本机和局域网来的连接，只认 `GET` / `HEAD`，支持单段 `Range`，带 `contentFeatures.dlna.org` 头。
- 收回后立刻 404，正在传的连接也断开；每个插件同时最多 8 个地址，多的挤掉最早的；3 小时没人来拉自动收回；插件被关掉、删除或收回 `lan.serve` 时全部收回。
- 第一次开地址时本体才开端口（Windows 可能弹防火墙询问，要允许「专用网络」），全部收回后关掉。
- `discover` 每块局域网网卡各发一次 `M-SEARCH`，`st` 默认 `ssdp:all`，`timeout` 300–6000 毫秒（默认 2500）；只返回 `location` 是局域网地址的设备。

**事件**（在注册对象里导出同名函数即可，也可以用 `nk.on(事件, 函数)` 订阅）：`onTrackChange(track)`、`onPlayState({ playing, id })`、`onPlayerChange({ rev, changes, snapshot })`（需要 `player.read`）、`onLikeChange({ ...track, liked })`（需要 `library.read`）。播放快照、跨设备曲目引用和播放接力见 [插件底座接口](plugin-api-base.md)。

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
| `track(id)` | 单曲信息（可选）：返回曲目对象；没有这首返回 `null`，要登录返回 `{ error: 'login' }`。跨设备接力时本体用它确认歌曲存在，见 [插件底座接口](plugin-api-base.md) |
| `songWiki(id)` | 歌曲百科（可选）：返回 `{items: [{title, values?: [string], text?}], url?}`。`values` 是短值（曲风、语种、BPM…），`text` 是长文字（简介）；`url` 是完整百科网页。实现了就会在歌曲菜单里出现「音乐百科」 |
| `account()` / `user(uid)` / `myPlaylists()` / `like(id, on)` / `signin()` | 账号、主页、收藏与签到。`account()` 返回 `{uid, name, avatar}` 表示登录着，返回 `null` 表示**没登录**；**抛错**表示这次没查成（网络、风控），宿主会继续显示上次的账号和歌单并自动重试，所以登录失效要返回 `null`，不要抛错 |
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
`effects` 可选列表入场字段：`listKeepRatio`（`0–1`，屏幕上方这一比例高度内的条目直接显示、不播瀑布动画；`1` 等于关闭入场动画）、`listMinAlpha`（`0–1`，入场动画起始透明度，避免整片空白）、`listScrollInstant`（`true` 时滚动中新进入的条目直接显示）。
`effects` 可选源点空间字段：`originExpand`（源点容器展开与原路回缩）、`originRipple`（列表点击邻近物理波纹联动）、`originInherit`（多级跳转与目标页内容动量继承）、`originCornerDp`（展开圆角变形 0–36dp）、`selectCoverScale` / `selectFontScale`（选中项封面与字体微放大倍率）。
`effects` 可选点线面几何展开字段：`geomReveal`（启用封面从左上角原点先拉顶边光束线再向下扫面展开）、`geomLineRatio`（拉线阶段时长占比 `0.18–0.55`，默认 `0.34`）、`geomLineDp`（光束线宽 `1–6dp`，默认 `2.4`）、`geomReverse`（切歌与收起时是否先反向「面 → 线 → 点」缩回左上顶点）、`geomContainer`（是否同步作用于子页面与播放页容器展开/收起）、`geomAccent`（扫描光束跟随主题强调色或前景色）。

---

### 5. 音频仪表（`@type meter` · `nk.registerMeters`，宿主 0.7.1+）

MiniMeters 式实时仪表。插件**只做声明**（有哪些仪表、参数、颜色、怎么排），采样、分析（FFT、BS.1770 响度、相关性）和绘制都在本体原生一侧完成：插件拿不到原始音频，也不需要额外权限。宿主能力名 `meters.bar`。

```js
// @type meter
nk.registerMeters({
  meters: [
    { id: 'spec', type: 'spectrum', title: 'Spectrum', options: { range: [-84, -6], slope: 4.5, style: 'fill' }, colors: { line: '$accent' } },
    { id: 'lufs', type: 'loudness', options: { target: -14, big: 'S' } },
  ],
  presets: [
    { id: 'mix', title: '混音监听', bar: [ { meter: 'spec', w: 4 }, { stack: [ { meter: 'lufs' } ], w: 1.5 } ],
      mobile: { strip: ['spec'] } },
  ],
});
```

| 积木 `type` | `options` | `colors` |
|---|---|---|
| `spectrum` | `range` [低, 高] dB、`slope` dB/oct（默认 4.5）、`release` dB/s、`hold`、`style` `fill` / `line` | `line` `fill` `hold` `grid` |
| `spectrogram` | `range`、`colWidth` 每列像素 | `map`：色带，2 个以上颜色 |
| `waveform` | `seconds`、`color` `bands`（低 / 中 / 高三段混色）/ `mono` | `low` `mid` `high` / `line` |
| `oscilloscope` | `window` 毫秒（过零点触发） | `line` `grid` |
| `stereometer` | — | `dot` `grid` `good` `bad`（相关性条） |
| `loudness` | `target` 目标 LUFS、`big` 大号数字 `M` / `S` / `I` | `bar` `over` `track` |

- 所有仪表：`options.label: false` 隐藏左上角标题。颜色写 `#RRGGBB` / `#RRGGBBAA`，或主题变量 `$accent` `$k` `$s` `$l1` `$l2` `$l3` `$bg` `$sheet` `$bad`（跟随皮肤和深浅色）。
- `presets[].bar`：一排格子，`w` 是宽度权重；`{ stack: [...] }` 在一格里竖着叠几个仪表。未知类型的仪表、空布局会被忽略。
- `presets[].mobile.strip`：手机播放页仪表带里左右滑的仪表；不写就取布局里除响度以外的前 4 个。响度表固定显示在仪表带右边。
- 显示位置由本体决定：桌面是吸附屏幕上 / 下边缘的置顶仪表条；手机是播放页仪表带、全屏仪表页（横屏铺成一排）和可选的迷你播放条波形。用户拖动改的宽度单独保存，插件更新不会覆盖。
- 响度：K 计权 → 100ms 小块 → M（400ms）/ S（3s）/ I（-70 LUFS 绝对门限 + -10 LU 相对门限），换歌或用户点响度表时重新积分；通过 EBU Tech 3341 测试 1、3。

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
    { "id": "demo", "name": "示例插件", "type": "feature", "version": "1.0.0", "api": 3, "sha256": "…", "author": "…", "desc": "…", "url": "demo.js" }
  ]
}
```
