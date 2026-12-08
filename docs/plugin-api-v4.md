# NEKOPLAY Plugin API v4 规范与旧版升级/清理指南

## 1. 设计原则：后续任何插件都不需要改动软件本体

Plugin API v4 在 v3（QuickJS 沙箱 + 细粒度权限 + 能力探测）基础上，补齐了**正交的通用扩展原语**，彻底消除「为了新样式、新浮窗、新设置项或新托盘项而修改软件本体」的需求：

1. **原生高频数据绑定（`lyric.binding`）**：插件只声明数据路径与条件表达式，60fps 歌词与卡拉 OK 进度由本体原生渲染直驱，JS 零帧循环。
2. **通用声明式浮窗引擎（`overlay.window`）**：内置透明置顶、点击穿透、拖拽、八向缩放、多屏边界记忆、一键回正、播放自动唤出、鼠标移开全透明隐去工具栏与底板。
3. **声明式设置分区挂载（`settings.section`）**：插件可直接将 `switch / slider / select / action` 挂载到本体任意设置分区（`look / layout / lyric / desklyric / play / storage / desktop / data / adv`），直连插件隔离存储 `nk.store`。
4. **声明式托盘菜单（`tray.menu`）**：插件可注册托盘项，并可直接复用内置命令（`player.*` / `overlay.*` / `lyric.offset:<ms>`）。
   > `commands`（命令与默认快捷键）已经接上：获授 `hotkeys` 权限的插件，`commands[].defaultHotkey` 会注册成系统全局快捷键（目前只在 Windows 生效，见第 3 节「命令与全局快捷键」）。`slots`（界面插槽）仍然只解析声明，`nk.host.has('ui.slots')` 返回 false。
5. **命名布局参数覆写（`layout.tokens`）**：允许授权插件覆写播放页等界面的命名布局参数（如 `player.lyrics.topMinDp`），不再为个人排版偏好硬编码魔数。

---

## 2. 新增权限（v4）

| 权限 | 风险 | 能力说明 |
|---|---|---|
| `overlay` | 低 | 声明并控制桌面透明置顶悬浮窗（`overlays`、`nk.overlay`） |
| `tray` | 低 | 在系统托盘右键菜单挂载快捷操作项（`tray`） |
| `layout` | 低 | 覆写界面命名布局参数（`layoutTokens`） |
| `hotkeys` | 中 | 注册系统全局快捷键（`commands[].defaultHotkey`），窗口没有焦点时也能响应；安装时要用户确认 |

---

## 3. 新增声明式贡献点（`nk.registerFeature({...})`）

```js
// @id qq_desktop_lyric
// @name 类 QQ 桌面歌词
// @type feature
// @api 4
// @version 1.0.0
// @permissions storage, overlay, tray, layout, player.read, player.control

nk.registerFeature({
  overlays: [{
    id: 'qq',
    title: '类 QQ 桌面歌词',
    defaultSize: [860, 170],
    minSize: [460, 132],
    resizable: true,
    clickThroughWhenLocked: true,
    autoShowOnPlay: false,
    layout: {
      type: 'column',
      padding: 8,
      bgWhen: { cond: '$window.hovered && !$window.locked', color: '#14181FAA' },
      children: [
        {
          type: 'toolbar',
          visibleWhen: '$window.hovered && !$window.locked',
          items: [
            { label: '◀', action: 'player.prev' },
            { label: '▶/Ⅱ', action: 'player.toggle' },
            { label: '▶|', action: 'player.next' },
            { label: '−.5', action: 'lyric.offset:-500' },
            { label: '+.5', action: 'lyric.offset:500' },
            { label: '锁', action: 'overlay.lock:qq' },
            { label: '×', action: 'overlay.hide:qq' },
          ]
        },
        { type: 'lyricLine', bind: '$lyric.slot(even)', align: 'start', size: 30, karaoke: true },
        { type: 'lyricLine', bind: '$lyric.slot(odd)',  align: 'end',   size: 30, karaoke: true },
        { type: 'lyricLine', bind: '$lyric.translation', align: 'center', size: 22, visibleWhen: '$store.showTr && $lyric.hasTranslation' },
      ]
    }
  }],
  settings: [
    { section: 'lyric', key: 'showTr', type: 'switch', title: '显示双语译文', desc: '有译文时在下方显示', default: true },
    { section: 'lyric', key: 'openOverlay', type: 'action', title: '开关类 QQ 桌面歌词', action: 'overlay.toggle:qq' },
  ],
  tray: [
    { id: 'toggle_qq', title: '开关类 QQ 桌面歌词', action: 'overlay.toggle:qq' },
    { id: 'unlock_qq', title: '解锁类 QQ 桌面歌词', action: 'overlay.unlock:qq' },
    { id: 'reset_qq',  title: '回正类 QQ 桌面歌词', action: 'overlay.reset:qq' },
  ],
  layoutTokens: {
    'player.lyrics.topMinDp': 90,
  },
});
```

### 命令与全局快捷键

```js
// @permissions hotkeys
nk.registerFeature({
  commands: [
    { id: 'toggle', title: '播放 / 暂停', defaultHotkey: 'Ctrl+Alt+P', action: 'player.toggle' },
    { id: 'myCmd', title: '自定义动作', defaultHotkey: 'Ctrl+Alt+F9', action: 'myCmd' },  // 不是内置命令时回调插件 onAction('myCmd')
  ],
});
```

- 写法：至少一个修饰键（`Ctrl` / `Alt` / `Shift` / `Win`）加一个键（`A`–`Z`、`0`–`9`、`F1`–`F12`、`Space`、`Up` / `Down` / `Left` / `Right`），用 `+` 连接，大小写不限。
- 只有获授 `hotkeys` 权限的插件会注册；目前只在 Windows 生效。两个插件写了同一组合键时先注册的生效，后一个不注册。
- 注册结果（已注册、被别的程序占用、写法不对、和其他插件冲突、没有权限、平台不支持）显示在插件详情页。

### 原生绑定路径一览
- **曲目**：`$track.title`、`$track.artist`、`$track.album`
- **播放**：`$player.playing`
- **歌词**：`$lyric.current`、`$lyric.next`、`$lyric.translation`、`$lyric.hasTranslation`、`$lyric.slot(even)`、`$lyric.slot(odd)`
- **浮窗**：`$window.hovered`、`$window.locked`
- **存储**：`$store.<key>`（直连插件自身 `nk.store`）

---

## 4. 旧插件升级与残留剔除策略

### 4.1 兼容性与安全收紧
- **API v3 插件**：完全兼容，无需修改即可在 v4 宿主运行，可通过 `nk.host.has('overlay.window')` 渐进增强。
- **API v2 插件**：继续兼容，建议在头注释升级 `// @api 4` 并用声明式 `settings` / `overlays` 替代手工页面拼接。
- **API v1 遗留插件**：**不再隐式授予高风险 `lan` 权限**（只保留最小兼容的 `network` 声明），通过 `PluginExtV4.legacyPlugins()` 标记为旧版，插件详情页会提示升级或卸载。只标记 v1：v2 起已经要求显式声明权限，与 v3/v4 的安全基线一致。

### 4.2 本体硬编码残留清理清单
1. **已在本版本清理**：
   - `PluginDetailScreen.kt` 移除硬编码 `if (op == "coverflow")` 跳转分支，统一走 `openPluginTarget(nav, op)`。
   - `PluginHostUi.kt` 新增 `settings:<section>` 目标路由，消除插件跳转设置子页的硬编码需求。
   - `PlayerOverlay.kt` 的 `90.dp` 改为读取 `layoutTokens["player.lyrics.topMinDp"]`。
   - 新增 `PluginExtV4.purgeOrphanPrefs()`，一键清理已卸载插件残留的 `caps_*`、`media_*`、`contrib_*` 与浮窗位置偏好键。
2. **下一阶段可逐步迁出本体的内置模块**：
   - `DeskLyric`（经典桌面歌词）→ 远期可选。本体经典样式长期保留，作为离线可用的默认样式和插件出错时的回落（见 5.1）
   - `DiscordRpc` → 补齐受控桌面 IPC 桥后迁为官方插件
   - `EngineScrub` / `CoverFlow` 的硬编码槽位判断（`hasScrubPlugin`、`hasFeature("coverflow")`）→ 收口为通用 `commands` 与 `entries` 挂载点

---

## 5. 画面插件扩展（定稿）

> 状态：已实现。`overlay.surface`、`overlay.layoutFn`、`view.*`、`settings.*` 都可以用 `nk.host.has()` 探测（见 5.9）。
> 来源：PR #15 的画面接口设计稿与 v4 合并后的结果。讨论结论：**低频的结构计算交给 JS，逐帧的渲染、扫色、显隐交给本体。**
> 目标：新的桌面歌词样式、布局、配色、设置项只写插件，不改本体。

### 5.1 `surface`：把浮窗声明成桌面歌词样式

`overlays[]` 里的浮窗可以带 `surface: 'desklyric'`：

```js
overlays: [{ id: 'qq', surface: 'desklyric', title: '类 QQ 音乐样式', defaultSize: [860, 170], minSize: [460, 132], layout(ctx) { /* 5.2 */ } }]
```

| | 带 `surface: 'desklyric'` | 不带 `surface` |
|---|---|---|
| 窗口 | 不单独开窗，和本体经典样式共用同一个桌面歌词窗口 | 独立浮窗，可以多开（挂件、时钟、信息条） |
| 怎么选用 | 设置 → 歌词 → 桌面歌词设置 →「桌面歌词样式」单选：NEKOPLAY 经典 + 所有已启用插件的 `desklyric` 样式 | 插件自己用 `nk.overlay` / 设置项 / 托盘打开 |
| 拖动、八向缩放、跨屏位置、锁定穿透、托盘项、全局快捷键 | 本体统一托管，所有样式共用一份位置和尺寸；切到 `minSize` 更大的样式时窗口自动放大到 `minSize`。启用「悬停 3 秒显示解锁按钮」时，锁定后由本体在窗口顶部显示解锁按钮，插件不用自己画 | 本体按浮窗各自托管 |
| `autoShowOnPlay`（开始播放时自动打开） | 不生效：桌面歌词开不开由用户决定 | 生效 |
| `resizable` / `clickThroughWhenLocked` | `resizable: false` 时不显示缩放把手；锁定一律点击穿透 | 都生效 |

**互斥**：同一时间只显示一种桌面歌词样式。选中插件样式后，经典样式让位。

**回落**：选中的插件被停用、卸载、收回 `overlay` 权限、新版本不再提供这个样式，或 `layout` 进入降级（5.2 护栏 2）时，本体切回经典样式，窗口位置和尺寸不变。插件恢复后不自动切回，用户在设置里重新选。

本体经典样式长期保留，作为离线可用的默认样式和回落目标。

### 5.2 `layout` 可以是函数

`layout` 有两种写法，宿主都支持：

- **静态节点树**（第 3 节的写法）：适合简单挂件，不调用 JS。
- **函数** `layout(ctx) => node`：同步返回一棵节点树（5.3），不能写成 `async` 函数（返回 Promise 按脚本异常处理）。本体在下面这些时机调用一次，逐帧变化的部分写成绑定（5.6），不回调 JS。

触发重算的时机：

| 时机 | 说明 |
|---|---|
| `init` | 浮窗首次显示 |
| `line` | 当前句变化（`ctx.index` 变了） |
| `track` | 换歌、歌词加载完成 |
| `settings` | 插件自己的设置项的值变化（包括脚本用 `nk.store.set` 改了设置项对应的键）；和设置项无关的 `nk.store` 键变化不触发，layout 里写存储不会自激 |
| `size` | 窗口尺寸变化：32–50ms 内合并，且宽或高变化 ≥ 4dp 才触发 |
| `play` | 播放 / 暂停切换 |
| `theme` | 皮肤或深浅色变化 |

鼠标悬停、锁定**不触发**重算，工具栏和底板的显隐继续用节点上的 `visibleWhen: '$window.hovered && !$window.locked'` 和 `bgWhen`，由本体直接响应。

**`ctx`**：

```js
{
  reason,                      // 本次重算的原因：'init' | 'line' | 'track' | 'settings' | 'size' | 'play' | 'theme'
  w, h,                        // 可用区域，dp
  platform, lang,
  theme: { dark, accent },     // accent 为 '#RRGGBB'；节点颜色也可以直接写 '$accent' 等主题变量（5.4）
  playing,
  track,                       // { id, title, artist, album }，没有在播时为 null
  index, total,                // 当前句 0 起的序号、总句数；第一句开始之前 index = -1（line 为 null），没有歌词时 index = -1, total = 0
  line, prev, next,            // 当前句 / 上一句 / 下一句：{ text, tr, roma, t, endT, hasWords }，没有时为 null
                               //   缺项：tr / roma 为 ''，hasWords 为 false；t / endT 单位 ms
  hasTranslation,              // 整首歌是否有译文（个别行缺译时也为 true，用来保持双语布局高度不跳）
  instrumental,                // 是否没有在唱：没有歌词、第一句之前、空行、逐字已唱完，
                               //   或无逐字时到下一句 ≥ 8 秒且当前句已过 4 秒；与 live: 'interlude' 同一判定
  settings: { ... },           // 5.7 里声明的设置项的当前值（已校验）
  fallback,                    // 没有歌词时本体建议显示的文字，如「歌名 - 歌手」
}
```

**权限**：`playing`、`track`、`index` / `total`、`line` / `prev` / `next`、`hasTranslation`、`instrumental` 和 `fallback` 里的歌名要有 `player.read`（或 `player.control`）权限才交给脚本，和事件、歌词管道同一规则。没有权限时按「没有在播」填写（`track` 为 `null`，`index` 为 -1，`playing` 为 `false`），`line` / `track` / `play` 时机也不触发重算。节点里的绑定（`{{$track.title}}`、`lyricLine`、`live`、`sweep`）由本体直接绘制，脚本拿不到绘制结果，所以不需要这个权限。

**护栏**（宿主实现，插件不用管）：

1. 调用在后台协程执行，不阻塞界面线程。
2. 单次调用超过 50ms 或返回值不合法：保留上一棵有效节点树，本次作废。**连续 3 次**超时 / 不合法，或脚本抛异常：进入降级，按 5.1 回落到经典样式（独立浮窗则不显示内容），在插件详情页显示错误。降级后换歌或改设置时重试一次。
3. 节点树上限：节点数 ≤ 200，嵌套深度 ≤ 8，单个 `text` ≤ 500 字。超限视为不合法。
4. 字宽测量在本体做（`fit`、省略号），JS 不需要也拿不到字体测量接口。

### 5.3 节点

容器：

| 节点 | 字段 |
|---|---|
| `column` / `row` | `children`、`gap`、`padding`、`align`（`'start'` / `'center'` / `'end'`，交叉轴）、`justify`（主轴，同上加 `'between'`）、`w` / `h`（dp，可选）、`weight`（在父容器里按比例分剩余空间）、`bg`、`bgWhen`、`visibleWhen` |
| `box` | 子节点叠放：`children`、`align`（`'topStart'` … `'center'` … `'bottomEnd'`；`'start'` / `'end'` 等同 `'centerStart'` / `'centerEnd'`）、`padding`、`w` / `h`、`weight`、`bg`、`bgWhen`、`visibleWhen` |

叶子：

| 节点 | 字段 |
|---|---|
| `text` | `text`（字符串，或 5.6 的实时值）、`font`、`align`（`'start'` / `'center'` / `'end'`）、`fill`、`stroke`、`shadow`、`alpha`、`maxLines`（默认 1）、`overflow: 'ellipsis'`、`fit`（5.5）、`sweep`（5.6）、`key` / `transition`（5.6）、`visibleWhen` |
| `rect` | `fill`、`radius`、`alpha`、`w` / `h`、`weight`、`visibleWhen` |
| `spacer` | `w` / `h`（兼容旧字段 `width` / `height`） |
| `toolbar` | `color`、`items: [{ label, action, color, visibleWhen, activeWhen, enabledWhen }]`。`enabledWhen` 为 false 时按钮置灰、不可点、仍占位，避免工具栏跳动。按钮文字默认白色；`color`（颜色或主题变量，写在 `toolbar` 上管全部按钮，写在单个按钮上只管它自己）用 `nk.host.has('view.toolbarColor')` 探测，没有这个能力的本体上文字固定白色，放在浅色底上时请在下面垫一层深色（`bg` 或叠放一个 `rect`）。按钮放不下时多出的会被挤掉，给工具栏留够宽度 |

**兼容旧写法**：第 3 节的 `text` 简写字段继续有效：`size` → `font.size`、`weight` → `font.weight`、`color` → `fill`。`lyricLine` 作为 `text` 的别名保留，宿主按下表展开，新插件请直接写 `text`：

| `lyricLine` 字段 | 展开为 |
|---|---|
| `bind: '$lyric.current'` / `'$lyric.next'` / `'$lyric.slot(even)'` / `'$lyric.slot(odd)'` | `text` = 对应句的文字，`sweep.line` = 该句序号 |
| `bind: '$lyric.translation'` | `text` = 当前句译文，无 `sweep` |
| `size` / `bold` / `color` | `font.size` / `font.weight`（800 或 500）/ `fill` |
| `stroke` + `strokeColor` | `stroke: { color, width: size × 0.24 }` |
| `karaoke` + `activeColor` + `karaokeWordsOnly` | `sweep: { fill: activeColor, mode: karaokeWordsOnly ? 'words' : 'auto' }` |

### 5.4 样式值

- **颜色**：`'#RRGGBB'`、带透明度的 `'#RRGGBBAA'`（与仪表插件、CSS 一致）、主题变量 `$accent` `$k` `$s` `$l1` `$l2` `$l3` `$bg` `$sheet` `$bad`（与仪表插件相同，跟随皮肤和深浅色）。
  > 注意：v4 首版的浮窗实现按 `#AARRGGBB` 解析 8 位颜色，从 `view.style` 起改为 `#RRGGBBAA`。`lyricLine` 节点里的旧写法颜色由本体自动转换；其他节点如果用了旧写法，请改成 `#RRGGBBAA`。
- **`fill`**：颜色，或渐变 `{ gradient: 'vertical' | 'horizontal', colors: [c1, c2, ...] }`（2–5 个颜色，均匀分布）。
- **`stroke`**：`{ color, width }`，width 单位 dp。
- **`shadow`**：`{ color, dx, dy, blur }`，单位 dp。
- **`font`**：`{ family, size, weight }`。`family` 取 `'app'`（跟随应用，默认）、`'sans'`、`'serif'`、`'mono'`，或系统字体名（找不到时回落 `'app'`）；`size` 单位 sp，范围 10–72；`weight` 100–900。
- 字形外伸和描边需要的绘制余量由本体统一留出，插件不用加内边距防裁切。

### 5.5 `fit`：同组自适应字号

```js
{ type: 'text', text: ctx.line.text, font: { size: 30 }, fit: { group: 'main', min: 0.8 }, overflow: 'ellipsis' }
```

同一 `group` 的所有 `text` 一起缩放：本体测量每个节点在自己宽度里放下全文需要的比例，取组内最小值，统一缩到这个比例，但不小于 `min`（默认 0.8）。缩到 `min` 还放不下的节点按 `overflow` 省略。

### 5.6 逐帧绑定：`sweep`、实时值、换句动画

**`sweep`（扫色）**：

```js
sweep: { line: 12, fill: { gradient: 'vertical', colors: ['#7CFFB2', '#2BD47D'] }, mode: 'auto' }
```

- `line`：歌词句序号，或 `'current'`（跟随当前句）。本体每帧算这一句的进度：序号小于当前句为 1（已唱完），大于当前句为 0（未唱），等于当前句按时间轴计算。
- `fill`：已唱部分的填充，未唱部分用节点自己的 `fill`。
- `mode`：`'auto'`（默认，有逐字时间按逐字扫，没有就按整句时长匀速扫）、`'words'`（只按逐字扫，没有逐字时间时整句直接点亮）、`'line'`（整句匀速扫）。

**实时值**：写在 `text` 字段里，本体每帧更新文字，不回调 JS：

| 写法 | 含义 |
|---|---|
| `{ live: 'interlude', format: 'dots', max: 3 }` | 间奏倒计时：下一句开始前 `max` 秒内显示对应个数的 ●；不在间奏时节点隐藏 |
| `{ live: 'position', format: 'mm:ss' }` | 当前播放进度 |

**换句动画**：节点带 `key`，`key` 变化时播放 `transition`：`'fade'`、`'slideUp'`、`'none'`（默认），可写成 `{ type: 'fade', ms: 220 }`，`ms` 范围 0–600。只提供这几种预设。

### 5.7 设置项扩展

在第 3 节 `switch` / `slider` / `select` / `action` 的基础上：

| 改动 | 说明 |
|---|---|
| `select` 的 `options` | 仍可写字符串数组；也可写 `[{ value, label }]`，存的是 `value`（字符串或数字），切换语言不影响已存的值 |
| 新类型 `color` | 存 `#RRGGBBAA` 颜色字符串，本体校验，插件读到的永远是合法值 |
| 新类型 `colors` | `count: 2–6`，存颜色字符串数组 |
| 新类型 `text` | `maxLength` 默认 200，上限 200 |
| `action` 的按钮 | 设置页把 `action` 显示成标题加一个行内按钮（以前是带箭头的整行，看起来像会进下一级）。`button` 写按钮文字（最多 12 个字）；不写时 `overlay.toggle:<id>` 按浮窗真实状态显示「显示 / 隐藏」，浮窗打开时按钮实心，用户关窗或从托盘、快捷键打开后都会同步；`overlay.show` / `overlay.hide` 显示「显示」/「隐藏」，其它动作显示「执行」。用 `settings.button` 探测 |
| `when` | `{ key: value, ... }`，所有键都等于给定值时才显示，用于「选了自定义配色才显示颜色设置」这类条件；与现有 `visibleWhen` 表达式可以同时写，两者都满足才显示 |

| 分区 `desklyric` | 设置 → 歌词 → 桌面歌词设置子页（打开桌面歌词后才有入口）。提供了 `desklyric` 样式的插件，设置项只在选中它的样式时显示；写在 `lyric` 的设置也归到这一页（这个分区出现前的写法，新旧本体都能用）。没有提供样式的插件写在 `desklyric` 的设置照常显示。用 `settings.desklyric` 探测 |

设置项的值进 `ctx.settings`（`action` 没有值，不出现；滑块值是数字，和设置里显示的一致），改动后按 5.2 的 `settings` 时机重算 `layout`。

### 5.8 宿主内部接口（给实现者）

JS 运行时和渲染器之间只通过一个状态流交接，渲染器不关心节点树来自静态 JSON 还是 `layout(ctx)`：

```kotlin
// shared/src/cc/catsuki/nekoplay/PluginOverlayRuntime.kt
data class OverlayTreeState(
    val tree: JSONObject? = null,   // 当前有效节点树：静态 JSON，或 layout(ctx) 最近一次成功的结果
    val fallback: Boolean = false,  // true = 已降级，窗口宿主切回经典样式
    val rev: Long = 0L,             // 每次产出新树递增
)
// 每个浮窗一个 StateFlow<OverlayTreeState>
```

渲染器约定：`tree == null && !fallback` 时画空（首次计算中）；`fallback == true` 时不画插件内容。

| 部分 | 文件 | 负责 |
|---|---|---|
| 节点渲染（5.3–5.6）、`lyricLine` 别名 | `ui/screens/PluginExtUi.kt`，文本节点放不下时拆 `PluginTextNode.kt` | Claude |
| 设置项（5.7）及其解析 | `ui/screens/PluginSettingsUi.kt`、`PluginExtV4.settingsOf` / `SettingSpec` | Claude |
| `layout(ctx)` 调用、`ctx` 组装、重算时机、护栏、`OverlayTreeState` | `PluginOverlayRuntime.kt`、`PluginBridge.kt`、`PluginExtV4.kt` 其余部分 | Gemini |
| `surface` 互斥与回落、共用窗口宿主、样式单选、Windows 鼠标命中层、跨屏 DPI 保护 | `PluginOverlayHost.kt`、`DeskLyric`、设置页 | Gemini |
| 全局快捷键，与 `commands`、`hotkeys` 权限一起上线（已上线，见第 3 节「命令与全局快捷键」） | `PluginHotkeys.kt`、桌面端 `WinGlobalHotkeys.kt`，泛化自 PR #12 | Gemini |

### 5.9 能力名

实现合入后加入 `PluginBridge.FEATURES`，插件用 `nk.host.has()` 探测，没有时退回第 3 节的静态写法：

| 能力名 | 内容 |
|---|---|
| `overlay.surface` | 5.1 |
| `overlay.layoutFn` | 5.2 |
| `view.box` | 5.3 的 `box`、`rect`、`weight`、`justify` |
| `view.style` | 5.4 的渐变、阴影、`font` |
| `view.fit` | 5.5 |
| `view.sweep` | 5.6 的 `sweep` |
| `view.live` | 5.6 的实时值 |
| `view.transition` | 5.6 的换句动画 |
| `view.toolbarColor` | 5.3 `toolbar` 和按钮的 `color` |
| `settings.when` | 5.7 的 `when` 和 `select` 的 `{ value, label }` |
| `settings.color` | 5.7 的 `color`、`colors` |
| `settings.text` | 5.7 的 `text` |
| `settings.button` | 5.7 的 `action` 行内按钮和 `button` |
| `settings.desklyric` | 5.7 的 `desklyric` 分区 |

### 5.10 示例：类 QQ 双行交错歌词

下面是骨架，便于看清各部分怎么配合。完整实现见官方插件仓库的 `qq_desktop_lyric.js`（工具栏和间奏圆点共用顶部一条、字号按本体范围夹好、四套配色加自定义渐变、只有 v4 首版的本体上退回静态节点树）；不涉及歌词的独立浮窗示例见同仓库的 `now_playing_card.js`：歌名、歌手、进度都写成绑定，不需要 `player.read`。

```js
// @id qq_desktop_lyric
// @name 类 QQ 桌面歌词
// @type feature
// @api 4
// @version 2.0.0
// @permissions storage, overlay, player.read, player.control

const PALETTES = [
  { idle: ['#FFFFFF', '#D6E4FF'], sung: ['#7CFFB2', '#2BD47D'], stroke: '#0B2A1A' },
  { idle: ['#FFFFFF', '#DFF3FF'], sung: ['#8FD8FF', '#3A9BFF'], stroke: '#0A1B33' },
];

nk.registerFeature({
  overlays: [{
    id: 'qq', surface: 'desklyric', title: '类 QQ 音乐样式',
    defaultSize: [860, 170], minSize: [460, 132], resizable: true,
    layout(ctx) {
      const s = ctx.settings;
      const pal = PALETTES[s.palette] || PALETTES[0];
      const size = Math.round(Math.min(ctx.h * 0.24, ctx.w / 18) * s.scale);
      const lyricText = (i, align) => {
        const ln = i === ctx.index ? ctx.line : i === ctx.index + 1 ? ctx.next : null;
        return {
          type: 'text', key: String(i), transition: 'fade', align,
          text: ln ? ln.text : '',
          font: { family: s.font, size, weight: 800 },
          fill: { gradient: 'vertical', colors: pal.idle },
          stroke: { color: pal.stroke, width: size * 0.12 },
          sweep: { line: i, fill: { gradient: 'vertical', colors: pal.sung } },
          fit: { group: 'main', min: 0.8 }, overflow: 'ellipsis',
        };
      };
      const toolbar = {
        type: 'toolbar', visibleWhen: '$window.hovered && !$window.locked',
        items: [
          { label: '◀', action: 'player.prev' }, { label: '▶/Ⅱ', action: 'player.toggle' }, { label: '▶|', action: 'player.next' },
          { label: '−.5', action: 'lyric.offset:-500' }, { label: '+.5', action: 'lyric.offset:500' },
          { label: '锁', action: 'overlay.lock:qq' }, { label: '×', action: 'overlay.hide:qq' },
        ],
      };
      if (ctx.index < 0) {
        return { type: 'column', justify: 'center', children: [toolbar, { type: 'text', align: 'center', text: ctx.fallback, font: { size } }] };
      }
      // 偶数句固定在上槽，奇数句固定在下槽；当前句和下一句交替占位
      const even = ctx.index % 2 === 0 ? ctx.index : ctx.index + 1;
      const odd = ctx.index % 2 === 1 ? ctx.index : ctx.index + 1;
      return {
        type: 'column', padding: 8, gap: 4, bgWhen: { cond: '$window.hovered && !$window.locked', color: '#14181FAA' },
        children: [
          toolbar,
          { type: 'text', align: 'center', text: { live: 'interlude', format: 'dots', max: 3 }, font: { size: 14 }, fill: '$accent' },
          s.single
            ? lyricText(ctx.index, 'center')
            : { type: 'column', children: [lyricText(even, 'start'), lyricText(odd, 'end')] },
          s.translate && ctx.hasTranslation
            ? { type: 'text', align: 'center', text: ctx.line ? ctx.line.tr : '', font: { size: Math.round(size * 0.6) }, fill: '#FFFFFF', alpha: 0.9 }
            : null,
        ].filter(Boolean),
      };
    },
  }],
  settings: [
    { section: 'lyric', key: 'single', type: 'switch', title: '单行居中', default: false },
    { section: 'lyric', key: 'translate', type: 'switch', title: '显示译文', default: true },
    { section: 'lyric', key: 'palette', type: 'select', title: '歌词配色', options: [{ value: 0, label: '经典绿' }, { value: 1, label: '冰蓝' }], default: 0 },
    { section: 'lyric', key: 'font', type: 'select', title: '字体', options: [{ value: 'app', label: '跟随应用' }, { value: 'sans', label: '无衬线' }, { value: 'serif', label: '衬线' }], default: 'app' },
    { section: 'lyric', key: 'scale', type: 'slider', title: '字号', min: 0.8, max: 1.2, step: 0.05, default: 1 },
  ],
});
```
