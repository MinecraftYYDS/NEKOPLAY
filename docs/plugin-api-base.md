# 插件底座接口

给多设备接力、同步服务器这类插件用的宿主能力（#55）。和 [插件接口](plugin-api.md) 一样只增不减，`@api 4` 不变；每个能力都用 `nk.host.has('能力名')` 探测，没有就降级。

本体只管「本机能确认的事」：读一致的播放状态、把引用解析成本机曲目、确认引擎准备好了。设备之间谁先谁后、什么时候切换，由插件和它的服务器协调。

| 能力名 | 接口 | 权限 |
|---|---|---|
| `player.snapshot` | `nk.player.snapshot({ queue? })` | `player.read` |
| `events.player` | `onPlayerChange` 事件 | `player.read` |
| `player.mode` | `nk.player.setMode(mode)` | `player.control` |
| `player.resolveTrack` | `nk.player.refOf(track)`、`await nk.player.resolveTrack(ref)` | `player.read` |
| `player.handoff` | `await nk.player.handoff.prepare / release / start` | `player.control` |
| `events.on` | `nk.on(事件, 函数)`、`nk.off(事件, 函数)` | 和事件本身相同 |
| `ui.confirm`、`ui.prompt`、`ui.choose` | `await nk.ui.confirm / prompt / choose` | 不需要 |
| `net.pair` | `await nk.net.pair(url)`、`nk.net.paired()`、`nk.net.unpair(url?)` | `network`（局域网地址要 `lan`） |
| `net.session` | `nk.net.session(url, options)` | 同上，且服务器已配对 |

`player.control` 包含 `player.read`。

---

## 播放快照：`player.snapshot`

```js
const s = nk.player.snapshot();          // 带整条队列
const lite = nk.player.snapshot({ queue: false });
```

一次读出来的字段互相一致（同一时刻的队列、索引和进度）：

| 字段 | 说明 |
|---|---|
| `rev` | 修订号。播放状态每发生一次有意义的变化加一；进度自然走动不加 |
| `queueRev` | 队列修订号。队列内容（增删、换列表、私人 FM 开关）变了才加一 |
| `at` | 读这份快照时本机的时间（毫秒）。播放中的远端位置可以按 `position + (现在 - at)` 估算 |
| `playing` / `loading` | 正在出声 / 正在缓冲 |
| `ready` | 当前这首已经打开、不在缓冲（接力时用来确认「准备好了」） |
| `index` / `track` | 当前索引和曲目（曲目对象见插件接口文档） |
| `mode` | `loop_all` / `loop_one` / `shuffle` |
| `fm` | 是否私人 FM |
| `position` / `duration` | 进度、时长（毫秒） |
| `queueSize` / `queue` | 队列长度；`queue: false` 时不带 `queue` |

### 变更事件：`onPlayerChange`

只在有意义的变化时通知，不逐帧推送；120 毫秒内的连续变化合并成一次。

```js
nk.on('onPlayerChange', ({ rev, changes, snapshot }) => {
  // changes 是这次合并的变化：track、index、play、loading、seek、queue、mode
  // snapshot 不带整条队列；changes 里有 queue 时再调 nk.player.snapshot() 取
});
```

事件可能比快照晚到：拿 `rev` 比一下，比手上的小就丢掉。

### 播放模式：`player.mode`

`nk.player.setMode('loop_all' | 'loop_one' | 'shuffle')`，需要 `player.control`。

---

## 跨设备曲目引用：`player.resolveTrack`

本机的曲目 id 只有本机认识。要交给另一台设备，先转成引用：

```js
const ref = nk.player.refOf(track);      // 不支持的曲目返回 null
// 另一台设备上
const r = await nk.player.resolveTrack(ref);
if (r.ok) nk.player.playTracks([r.track]);
else nk.ui.toast(r.message);             // r.reason 见下表
```

引用只有两种，都不带本地绝对路径、播放地址和账号密码：

```js
{ kind: 'plugin', plugin: 'qqmusic', id: '原始曲目 id', title, artist, album, duration, cover? }
{ kind: 'webdav', library: '曲库标识', path: '相对起始路径的路径', title, artist, album, duration }
```

- `plugin`：音源插件 id 加插件自己的原始曲目 id。
- `webdav`：`library` 是「服务器主机名 + 起始路径」的摘要，两台设备连同一个 WebDAV 地址时相同；`path` 不能以 `/` 开头，不能有 `..`。
- 本地文件这一版不支持（`refOf` 返回 `null`）。

`resolveTrack` 的结果：

| 结果 | 说明 |
|---|---|
| `{ ok: true, track, verified }` | `verified: true` 表示音源插件或 WebDAV 服务器确认过这首歌存在 |
| `reason: 'plugin_missing'` | 没装这个音源插件 |
| `reason: 'plugin_off'` | 装了但关着 |
| `reason: 'not_source'` | 不是音源插件 |
| `reason: 'login_required'` | 音源插件说要先登录 |
| `reason: 'not_found'` | 音源插件或 WebDAV 服务器说没有这首 |
| `reason: 'library_missing'` | 这台设备没连同一个 WebDAV 曲库 |
| `reason: 'unsupported'` | 本地文件 |
| `reason: 'invalid_ref'` | 引用格式不对 |
| `reason: 'error'` | 其他错误（网络、插件出错），看 `message` |

### 音源插件：`track(id)`（可选）

音源插件实现了 `track(id)` 时，本体用它确认歌曲存在并取最新信息：

| 返回 | 含义 |
|---|---|
| 曲目对象 | 找到了 |
| `null` 或 `{ error: 'notFound' }` | 没有这首 |
| `{ error: 'login' }` | 要先登录 |
| `{ error: '其他', message }` | 其他错误 |

没实现 `track` 时，本体用引用里的歌名等信息直接拼出曲目，`verified` 为 `false`。

---

## 播放接力：`player.handoff`

三步，每一步都等引擎真的到位才返回：

```js
// 目标设备：准备队列和进度，但不出声
const p = await nk.player.handoff.prepare({ tracks, index: 3, position: 61000, mode: 'loop_all' });
if (!p.ok) return report(p.reason);       // 告诉原设备：准备失败，继续放

// 原设备：确认暂停，拿到最终进度
const { position } = await nk.player.handoff.release();

// 目标设备：从最终进度开始
await nk.player.handoff.start({ position });
```

| 接口 | 说明 | 结果 |
|---|---|---|
| `prepare({ tracks, index?, position?, mode?, timeout? })` | 换成这组歌、停在 `index` 的 `position`，不出声；等到当前这首打开再返回。`tracks` 里可以是曲目对象，也可以是引用（有 `kind` 字段的会先 `resolveTrack`）；解析不出来的歌跳过，要放的那首解析不出来就失败。`timeout` 1–30 秒，默认 15 秒 | `{ ok, skipped, snapshot }` 或 `{ ok:false, reason, message }`；`reason` 可能是 `invalid`、`load_failed`、`timeout`、`superseded`（准备期间被换掉了），以及 `resolveTrack` 的原因 |
| `release()` | 暂停（缓冲中的就取消自动播放），等引擎确实停下再读进度 | `{ ok, position, snapshot }` |
| `start({ position? })` | 跳到 `position`（不给就从当前进度），开始放，等到出声再返回 | `{ ok, snapshot }` 或 `{ ok:false, reason:'empty' / 'load_failed' }` |

目标设备准备失败、或者等不到它的回应时，原设备调 `nk.player.play()` 接着放。

---

## 事件订阅：`events.on`

```js
const off = nk.on('onPlayerChange', (e) => { … });
off();                                   // 或 nk.off('onPlayerChange', fn)
```

和在注册对象里导出同名函数等价（两种写法可以同时用，导出的函数先跑），一个事件可以挂多个函数。权限和导出函数一样：`onTrackChange`、`onPlayState`、`onPlayerChange` 要 `player.read`，`onLikeChange` 要 `library.read`。

---

## 本体弹窗：`ui.confirm` / `ui.prompt` / `ui.choose`

弹窗由本体画，标题上方固定写「来自插件 · 插件名」，插件改不掉。同一个插件同时只能有一个弹窗在等回答（再弹会报错）；5 分钟没人理、插件被关掉时当作取消。

```js
const ok = await nk.ui.confirm('清空同步记录？', '清空后其他设备也会看不到', { ok: '清空', danger: true });   // true / false
const name = await nk.ui.prompt('给这台设备起个名字', { value: '客厅电脑', hint: '名字', password: false }); // 字符串，取消为 null
const id = await nk.ui.choose('同步到哪台设备', [{ id: 'pc', label: '书房电脑', sub: '在线' }, 'phone'], { selected: ['pc'] });
const ids = await nk.ui.choose('同步哪些内容', ['喜欢', '歌单', '播放进度'], { multi: true });                  // 数组，取消为 null
```

选项可以是字符串（id 和文字相同）或 `{ id, label, sub? }`，最多 50 个。标题最长 80 字，正文最长 1000 字，按钮文字最长 12 字。

---

## 长连接：`net.pair` / `net.session`

本体管理的 WebSocket。插件只能连**用户配对过**的服务器，每次连接（包括重连）都重新检查 `network` / `lan` 权限和 `@hosts`。

```js
if (!(await nk.net.pair('wss://sync.example.com'))) return;   // 第一次弹本体确认框，之后直接返回 true

const ws = nk.net.session('wss://sync.example.com/v1/ws', { protocols: ['nk-sync.1'], headers: { Authorization: 'Bearer …' } });
ws.onOpen = () => ws.send({ hello: nk.player.snapshot({ queue: false }) });   // 对象会转成 JSON
ws.onMessage = (data, binary) => { … };                                       // binary 为 true 时 data 是 Base64
ws.onClose = ({ code, reason, willRetry }) => { … };
ws.onState = (state) => { … };   // connecting / open / reconnecting / suspended / closed
ws.close();                       // 插件主动关闭后不再重连
```

**配对**：按「协议 + 主机 + 端口」记，`https://` 和 `wss://` 算同一个（`ws://` 和 `http://` 同理）。确认框里写着服务器地址；地址没加密（`ws://` 且不在局域网）时额外提醒。配对记录在插件详情页「已配对的服务器」里，用户可以逐个解除；插件也可以调 `nk.net.unpair(url)`（不给地址就全部解除）。解除后这个服务器上的连接立刻断开。删除插件时配对记录一起删掉。

**重连**：断线后按 1、2、4……最长 60 秒（带一点随机）退避重连，连上后计数清零。服务器用 **4000–4999** 关闭表示「别再连」（比如令牌失效）；`reconnect: false` 时也不重连。插件收到 `onClose` 时看 `willRetry` 就知道会不会再连。

**前后台**：App 在前台、或正在放歌时保持连接；手机切到后台且没在放歌，30 秒后本体主动以 1001 断开（服务器上显示离线），状态变成 `suspended`，回到前台或开始放歌时自动重连。桌面端一直算前台。

**断开时机**：插件被停用、删除、因空闲被回收（有长连接的插件不做空闲回收）、收回 `network` 或 `lan` 权限、解除配对。

**限制**：每个插件最多 4 个连接；单条消息最大 1 MB（超出的收到时丢掉，发送时报错）；30 秒一次 ping；不跟随重定向。`send` 在没连上时返回 `false`，不排队。

