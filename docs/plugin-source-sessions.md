# 音源插件：独立播放会话

音源可以声明 `// @playbackSession vip` 来提供一个独立的播放会话槽。槽名由插件选择，限 1–48 个 ASCII 字母、数字、`_` 或 `-`。宿主按插件 ID 和槽名保存凭证；同一音源原有账号及 `nk.store` 都保持原样。

使用 `nk.host.has('source.sessions')` 探测安全存储，`nk.host.has('auth.slot')` 探测按槽登录，`nk.host.has('auth.slot.web')` 探测隔离的内嵌网页登录，`nk.host.has('source.resolvePlayback')` 探测播放解析。所有能力都是可选的。Windows 使用 DPAPI、macOS 和 iOS 使用系统钥匙串、Android 使用 Android Keystore。Linux 需要 `secret-tool` 和可用的 Secret Service。桌面目前使用扫码；Android 网页登录需要支持多配置文件的 WebView，iOS 使用非持久化的独立 WebView。

## 登录与管理

插件可用设置页的 `type: 'action'` 按钮或声明式页面把操作派发到 `onAction`，由回调返回给宿主：

```js
async onAction(action) {
  if (action === 'signIn' || action === 'signInAgain') {
    return nk.auth.open({ slot: 'vip', mode: 'qr' });
  }
  if (action === 'remove') return nk.auth.remove('vip');
}
```

`mode` 可省略，也可指定 `qr`、`web` 或 `loginModes()` 中某个模式的 ID。`await nk.auth.status('vip')` 返回 `{ state, web }`：`state` 为 `empty`（未登录）、`ready`（本机已有凭证）、`relogin`（已知失效）或 `unsupported`（未声明该槽）。`ready` 不代表服务端尚未撤销。移除需用户确认。

槽登录复用已有界面与回调，并在参数末尾附加 `ctx = { slot }`：

| 回调 | 独立槽参数及返回值 |
| --- | --- |
| `loginModes(ctx)` | 如原接口：可选的扫码和网页模式；独立槽不提供 Cookie 粘贴。 |
| `loginQr(mode, ctx)` / `loginCheck(key, ctx)` | 如原接口。确认成功时返回 `{ state: 'done', credential }`。 |
| `loginWeb(options, ctx)` | 如原接口；`options.mode` 是所选网页模式。Cookie 来自本次登录的独立浏览器容器。 |
| `loginWebDone(url, cookieOrNull, ctx)` | 验证成功后返回 `{ state: 'done', credential }`；匹配完成跳转时 `cookieOrNull` 为 `null`，捕获 Cookie 时为字符串。独立槽不接收外部 App 的通用深链接回调。 |

`credential` 是音源自己的非空字符串或 JSON 对象，序列化后最多 32 KiB。登录和借用取流在独立脚本环境运行：`nk.store` 在该次登录或解析结束后销毁，无法访问主账号的 `nk.store`。凭证只在登录成功时写入本机安全存储，失败或取消保留旧会话；不会刷新借用账号资料或歌单。凭证不参与本体的 WebDAV 备份、文件导出或播放接力。

## 播放解析

1. `stream(id, quality, { purpose })` 仍使用主账号或游客。`purpose` 为 `playback`、`preload` 或 `download`。旧插件继续以两个参数调用。沿用原有地址对象，在**音源明确表示会员限制**时加 `restriction: 'vip'`：可不返回 `url`，也可返回试听 `url` 并设 `trial: true`。网络错误、版权地区限制和单曲另付费用不使用 `vip`。
2. 只有在在线播放、主路径报告上述限制且本机有独立会话时，宿主才调用 `resolvePlayback(id, quality, primary, ctx)`。`primary` 是 `stream` 的原始返回值；`ctx` 包含 `{ purpose: 'playback', slot, credential }`。此回调仅向同一音源取流，优先使用音源提供的设备授权或仅播放授权。
3. 成功返回 `{ status: 'ok', url, ext?, kbps?, level?, badge? }`。`url` 为可在线播放的 HTTP(S) 地址，`badge` 显示在实际使用该地址时。明确失效返回 `{ status: 'relogin' }`，宿主清除凭证并提示重新登录；临时故障返回 `{ status: 'temporaryError' }`，保留会话。返回 `null` 可放弃借用。可用的主账号试听会保留。

借用地址按需解析，不进入地址缓存、下一首预加载、离线音频缓存、下载或跨设备曲目引用。移除、更换或失效后，旧会话的迟到结果不会交给播放器。曲目 ID、原音源、队列，以及收藏、推荐、FM 和歌单的账号选择都照常。
