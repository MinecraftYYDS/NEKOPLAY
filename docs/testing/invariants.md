# 隐含不变量

代码里没写成断言、但大家默认成立的性质。每条要么用属性测试 / 模型检查证实，要么给出反例。
属性测试在 `desktop/src/test/kotlin/cc/catsuki/nekoplay/props/`（`*InvariantTest.kt`），TLA+ 模型在 `docs/tla/`。

状态说明：

- **成立**：属性测试几千组随机输入没有反例，或 TLC 在给定规模内穷举了全部状态
- **反例**：找到了违反的输入或执行顺序，附最小反例
- 「成立」是有界的：属性测试是抽样，TLC 只穷举到配置里的规模（见各模型的 `.cfg`）

## 反例（12 条都已修复）

下表记录找到时的反例；修复方式见下一节，对应的测试现在都通过。

| # | 不变量 | 反例 | 影响 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | 插件网络门控检查的主机，就是 OkHttp 实际连接的主机 | `http://127.0.0.1:端口\@api.example.org/`：门控取最后一个 `@` 之后当主机（api.example.org，放行），OkHttp 按 WHATWG 把 `\` 当路径分隔，连的是 127.0.0.1 | 只有 network 权限、只声明了 api.example.org 的插件能访问本机和局域网任意端口 | `NetInvariantTest.whatTheGateLetsThroughIsWhereOkHttpConnects`；`networkOnlyPluginsCannotReachLoopbackThroughAlternateSpellings` 用真实请求打到了本机服务 |
| 2 | JDK 会解析成本机 / 内网的字面地址，门控都当内网 | `127.1`、`2130706433`、`10.1`、`192.168.257`、`[0:0:0:0:0:0:0:1]` 都被当成公网 | 没声明 @hosts 的 network 插件不需要 lan 权限就能访问本机 | 同上两条测试；`everyLiteralTheJdkResolvesToAPrivateAddressIsTreatedAsPrivate` |
| 3 | 调试日志里看不到凭据原文 | `authorization: Basic abcdefgh` → `Basi*** abcdefgh`（只打码了第一个词）；`Cookie: MUSIC_A=…`、`qm_keyst=…` 等不在名单里的 Cookie 原样保留 | 调试面板截图或导出日志会带出账号凭据 | `credentialHeaderValuesNeverReachTheDebugLog` |
| 4 | 插件 `nk.http` 出错时给插件看得懂的错误 | `GET` / `HEAD` 带 body、form 或 json 时抛出 OkHttp 内部的 `IllegalArgumentException: method GET must not have a request body` | 插件拿到一段英文内部异常；不影响安全 | `anyMethodWithABodyEitherSendsOrFailsWithAPluginError` |
| 5 | 同一个文件的原子写入被多个线程同时调用，结果仍是某一次的完整内容 | 3 个线程同时写 34KB：最后的文件不是任何一个版本（共用 `名字.tmp`，内容交错） | `Stats`、`LocalLib`、最近播放、插件安装在不同线程写同一文件时可能写坏；`Store` 的列表文件有锁，不受影响 | `concurrentAtomicWritesToOneFileAllSucceedAndLeaveAWholeVersion` |
| 6 | 列表文件保存：所有写入结束后，磁盘上是最后一次保存的快照 | 保存 1 → 协程 1 开始执行 → 保存 2（取消协程 1）→ 协程 2 拿锁写完 → 协程 1 在锁空闲时走 `tryLock` 快速路径，不检查取消，写入旧快照 | 快速切歌时播放队列偶尔回到上一个版本，重启后才看得出来 | `docs/tla/QueueSave.tla`（反例 9 步，`QueueSave.cfg`）；「空闲锁不检查取消」已用真实 kotlinx 验证 |
| 7 | 用户最后一次操作是取消，就不会多出这首下载 | 下载 → 下载线程取出、记下 `runningId` → 取消（此时 `running` 还没赋值，`running?.cancel()` 落空）→ 开始下载 → 完成 | 取消没生效；另外 `runOne` 末尾歌词请求包在 `runCatching` 里，取消在这一步会被吞掉，同样照常完成 | `docs/tla/Downloads.tla`，`DownloadsCancel.cfg` |
| 8 | 用户最后一次操作是下载，下载线程空闲时这首应已下好 | 下载 → 开始下 → 取消 → 立刻重新下载 → 旧任务结束时 `finished(id)` 把新加的那条也从 `active` 删了 → 下载线程取到新的那条时以为已取消，跳过 | 取消后马上重下，这首永远不会开始，界面也不显示在排队 | `docs/tla/Downloads.tla`，`DownloadsLost.cfg` |
| 9 | 逐字歌词（yrc）解析结果按时间排序（歌词定位用二分查找） | 源文件里行乱序时原样输出：`[117985,…]` 在 `[34034,…]` 前面 | 当前句定位错乱；音源返回的 yrc 是否会乱序未确认 | `parsedYrcIsSortedSoBinarySearchWorks` |
| 10 | 音量总在 0..1 | `Vol.set(NaN)` 之后音量是 NaN（`coerceIn` 不处理 NaN），会存进配置 | 只有拖动计算除以 0 时才会出现，概率低 | `volumeAlwaysStaysWithinZeroAndOne` |
| 11 | 频谱图三段宽度都不为负 | 仪表宽 0.01、列宽 1.05 → 左边留白 -1 | 只在窗口缩到小于一列时出现，`drawImage` 拿到负宽度 | `spectrogramSlicesAreNeverNegative` |
| 12 | 滑块设置项写进去什么读回什么 | 插件用 `nk.storage` 写字符串 `"0.5"`，读回默认值 1 | 设置页写的是数字，不受影响；插件自己写存储时会踩到 | `sliderValuesWrittenAsStringsReadBackTheSame` |

## 修复

| # | 修复 | 验证 |
| --- | --- | --- |
| 1、2 | 新增 `NetAddr`：主机名按 OkHttp 的规则切分（`\` 也是分隔符、百分号解码、IPv6 规范化），字面地址按系统解析器口径识别（1~4 段、十进制 / 八进制 / 十六进制、展开或补零的 IPv6、映射 / 兼容 / NAT64）；认不出来但像数字地址的一律当内网；含非 ASCII 字符的主机名直接拦截 | `whatTheGateLetsThroughIsWhereOkHttpConnects` 要求门控主机和 OkHttp 主机完全一致；字面地址测试改成双向（内网放过、公网误拦都算错） |
| 3 | Authorization 头认证方式后面整段打码；Cookie / Set-Cookie 头每一项的值都打码；`x-token` 这类带连字符的键也算凭据 | `credentialHeaderValuesNeverReachTheDebugLog` |
| 4 | GET / HEAD 带 body 报插件错误；构造请求时的其它内部异常也转成插件错误 | `anyMethodWithABodyEitherSendsOrFailsWithAPluginError` |
| 5、6 | 每个文件一把锁和一个已落盘版本号：同一文件的写入排队；保存时取版本号，比已落盘版本旧的快照直接丢弃（列表文件、最近播放、统计、本地歌单）；清空统计也记为最新版本 | 原子写测试；`versionedWritesAlwaysEndOnTheNewestVersion`；`QueueSave.tla` 打开 `Versioned` 后穷举无反例（`QueueSaveFixed.cfg`） |
| 7、8 | 每次下载请求有序号：下载线程在锁里检查序号并建好不启动的任务，取消在同一把锁里；落账前确认序号仍有效，否则删掉文件；任务结束只清理自己那次请求 | `aStaleFinishNeverDropsANewerDownloadRequest`；`Downloads.tla` 打开 `Fixed` 后两条性质都穷举无反例（`DownloadsFixed.cfg`） |
| 9 | 逐字歌词先按开始时间排序再解析 | `parsedYrcIsSortedSoBinarySearchWorks` |
| 10 | `Vol.set(NaN)` 不改音量；读配置时 NaN 回到 1 | `volumeAlwaysStaysWithinZeroAndOne` |
| 11 | 左边留白不小于 0 | `spectrogramSlicesAreNeverNegative` |
| 12 | 读数字 / 开关设置时去掉 JSON 字符串的引号；非有限数回落默认值 | `sliderValuesWrittenAsStringsReadBackTheSame` |

每条修复都把代码改回去跑过对应测试，确认会失败。

另有一条只做了推断、没写测试：重定向时「同一站点保留 Authorization / Cookie」按「最后两段域名」判断站点，`a.github.io` 和 `evil.github.io` 被当成同一站点，凭据会跟着重定向过去。这条还没修：要么引入公共后缀列表，要么改成「换主机就去掉凭据」，后者可能影响需要跨子域登录的音源，留待确认。

## 成立

| 不变量 | 证据 |
| --- | --- |
| 播放器正在放的就是引擎显示的那首；排进播放器的下一首和队列、播放模式一致；切歌后进度从新歌开始 | `EnginePropertyTest`（1000 组随机操作序列） |
| 连续 3 首失败停止自动切歌 | `EnginePropertyTest.threeFailuresInARowStopAutoSkipping` |
| 出声期间音量每步变化不超过一个渐变步长 | `FadePropertyTest` |
| 逐字时钟只前进不后退、和引擎进度的偏差有上限、拖动立即跳转 | `LyricPropertyTest` |
| LRC 解析结果有序且不丢时间戳；二分定位和逐句查找一致 | `LyricPropertyTest` |
| 下载进度刷新不会吞掉新加入的下载 | `StoragePropertyTest` |
| 列表行标识唯一 | `ListKeyPropertyTest` |
| 封面飞跃只由点击或返回触发 | `SharedHeroPropertyTest` |
| 缓存不会用更低音质顶替；`::ffff:` 映射地址和对应 IPv4 判定一致 | `NetPolicyPropertyTest` |
| 画面插件：`ctx.instrumental` 和间奏倒计时一致；没有 player.read 拿不到播放数据；扫色进度在 0..1 且不倒退；滑块范围可用、对齐 step | `PluginViewPropertyTest` |
| 画面插件会话：取消不会记成失败；第一次显示的是 init；全部求值结束后显示最后一次触发上报的原因 | `docs/tla/OverlaySession.tla`（5 次触发内穷举 1628 个状态）；`OverlaySession.cfg` 无反例，`OverlaySessionPreFix.cfg` 复现了 8046b7a 修复前的降级 |

## 运行模型检查

在仓库根目录下载 TLC：

```bash
curl -sSLO https://github.com/tlaplus/tlaplus/releases/download/v1.8.0/tla2tools.jar
```

```bash
cd docs/tla && java -cp ../../tla2tools.jar tlc2.TLC -deadlock -config QueueSave.cfg QueueSave.tla
```

`-deadlock` 关掉死锁检查：模型里所有操作做完后停下是正常结束。
