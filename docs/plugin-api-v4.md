# NEKOPLAY Plugin API v4 规范与旧版升级/清理指南

## 1. 设计原则：后续任何插件都不需要改动软件本体

Plugin API v4 在 v3（QuickJS 沙箱 + 细粒度权限 + 能力探测）基础上，补齐了**正交的通用扩展原语**，彻底消除「为了新样式、新浮窗、新设置项或新托盘项而修改软件本体」的需求：

1. **原生高频数据绑定（`lyric.binding`）**：插件只声明数据路径与条件表达式，60fps 歌词与卡拉 OK 进度由本体原生渲染直驱，JS 零帧循环。
2. **通用声明式浮窗引擎（`overlay.window`）**：内置透明置顶、点击穿透、拖拽、八向缩放、多屏边界记忆、一键回正、播放自动唤出、鼠标移开全透明隐去工具栏与底板。
3. **声明式设置分区挂载（`settings.section`）**：插件可直接将 `switch / slider / select / action` 挂载到本体任意设置分区（`look / layout / lyric / play / storage / desktop / data / adv`），直连插件隔离存储 `nk.store`。
4. **声明式托盘菜单（`tray.menu`）**：插件可注册托盘项，并可直接复用内置命令（`player.*` / `overlay.*` / `lyric.offset:<ms>`）。
   > `commands`（命令与默认快捷键）和 `slots`（界面插槽）目前只解析声明，宿主还没有接上，所以 `nk.host.has('commands')`、`nk.host.has('ui.slots')` 返回 false。全局快捷键注册器接入后，`commands` 与 `hotkeys` 权限一起上线。
5. **命名布局参数覆写（`layout.tokens`）**：允许授权插件覆写播放页等界面的命名布局参数（如 `player.lyrics.topMinDp`），不再为个人排版偏好硬编码魔数。

---

## 2. 新增权限（v4）

| 权限 | 风险 | 能力说明 |
|---|---|---|
| `overlay` | 低 | 声明并控制桌面透明置顶悬浮窗（`overlays`、`nk.overlay`） |
| `tray` | 低 | 在系统托盘右键菜单挂载快捷操作项（`tray`） |
| `layout` | 低 | 覆写界面命名布局参数（`layoutTokens`） |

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
      bgWhen: { cond: '$window.hovered && !$window.locked', color: '#AA14181F' },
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
   - `DeskLyric`（经典桌面歌词）→ 迁为官方默认 `overlay` 插件
   - `DiscordRpc` → 补齐受控桌面 IPC 桥后迁为官方插件
   - `EngineScrub` / `CoverFlow` 的硬编码槽位判断（`hasScrubPlugin`、`hasFeature("coverflow")`）→ 收口为通用 `commands` 与 `entries` 挂载点
