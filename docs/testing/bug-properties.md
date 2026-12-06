# 修过的 bug → 属性测试

每条修过的 bug 都尽量写成一条「任意输入下都成立」的性质，由 [kotest-property](https://kotest.io/docs/proptest/property-based-testing.html) 随机生成输入去找反例。
测试在 `desktop/src/test/kotlin/cc/catsuki/nekoplay/props/`，和其它测试一起由 `./gradlew test` 运行。

## 怎么确认测试真的能抓到 bug

每条测试写好后，都把对应的代码改回修复前的写法（有 git 历史的用历史版本，更早的按 CHANGELOG 描述还原），跑一遍测试，确认它失败，再改回来。
下表「变异」一列记录这一步的结果：

- **抓到**：还原成修复前的写法后测试失败，失败信息里有缩到最小的反例
- **抓不到**：还原后测试照样通过，这条测试只能当作不变量保留，不能证明当年的 bug 不会回来

## 已覆盖

| 版本 / 提交 | bug | 测试 | 变异 |
| --- | --- | --- | --- |
| 0.7.0（05f1889） | 无缝播放：取下一首地址途中改了队列 / 模式，回来后排进过期的那首 | `EnginePropertyTest.playerAlwaysPlaysWhatTheEngineShowsAndQueuesTheRightNextTrack` | 抓到 |
| 0.7.0（05f1889） | 放最后一首时往队尾加歌，下一首绕回开头 | 同上 | 抓到 |
| 0.6.7 #1 | 切歌时读到上一首残留进度，新歌从旧进度开始 | 同上（`Poll` 操作） | 抓到 |
| 0.6.2 | 未播放时拖进度后再播放从头开始 | 同上（`Seek` 操作） | 抓到 |
| 0.6.8 | 连续失败无法暂停，一直自动跳歌 | `EnginePropertyTest.threeFailuresInARowStopAutoSkipping` | 抓到 |
| 0.7.0（05f1889） | 淡入途中暂停，音量先跳回满再降 | `FadePropertyTest.audibleVolumeOnlyMovesInRampSteps` | 抓到 |
| 0.7.1 #5（4db984b） | 逐字歌词高亮往回跳 | `LyricPropertyTest.clockNeverGoesBackwardsWhileThePlaybackOnlyMovesForward` 等 3 条 | 抓到 |
| — | 歌词二分定位和逐句查找不一致 | `LyricPropertyTest.indexAtMatchesALinearScan` | 抓到（人为差一） |
| 0.7.0（05f1889） | 快速切歌并发保存队列，写出半截 JSON | `StoragePropertyTest.rapidQueueSavesLeaveTheLastSnapshotAndNeverAHalfFile` | 抓到 |
| 0.6.2 | 配置文件非原子写入，强杀时损坏 | `StoragePropertyTest.atomicWritesAreSeenWholeOrNotAtAll` | 抓到 |
| 0.7.0（05f1889） | 下载进度刷新覆盖新加入的下载任务 | `StoragePropertyTest.progressUpdatesNeverSwallowNewlyQueuedDownloads` | 抓到（3 处还原各自都抓到） |
| 0.7.0（05f1889） | 列表行标识「序号 + ID」直接拼接撞车 | `ListKeyPropertyTest.rowKeysAreUniqueEvenWithDuplicateOrNumericIds`、`noListKeyGluesTheIndexToAnotherValue`（源码扫描） | 抓到 |
| 0.7.1 | 瀑布频谱图列宽是小数时右边留缝 | `RenderMathPropertyTest.spectrogramSlicesFillTheMeterForFractionalColumnWidths` | 抓到 |
| 0.6.7 #2 | 自定义曲线动效末帧顿挫 | `RenderMathPropertyTest.bezierEasingMatchesAPreciseSolveEverywhere`、`bezierEasingLandsExactlyOnTheEnds` | **抓不到**：修复前的代码不在 git 历史里；按描述还原的两种写法（只用牛顿迭代、Compose 自带的 `CubicBezierEasing`）都满足这两条性质，当年的顿挫主要来自逐帧落盘和试播轨道，不在缓动函数本身 |
| 0.6.8（8d71fd9） | 插件无 body 的 POST 报错 | `PluginNetPropertyTest.anyMethodWithOrWithoutABodyIsSentAsWritten`（48 种组合穷举） | 抓到 |
| 0.6.8（8d71fd9） | 插件响应体没有上限 | `PluginNetPropertyTest.responsesAreReadWholeUpToTheCapAndRefusedBeyondIt` | 抓到（含边界差一） |
| 0.6.8（8d71fd9） | 调试日志里出现 token / Cookie 原文 | `PluginNetPropertyTest.knownCredentialFieldsNeverReachTheDebugLogVerbatim` | 抓到 |
| 0.6.8 | 播放页内切歌时左上角闪出封面重影 | `SharedHeroPropertyTest.flightsStartOnlyFromAnExplicitTapOrClose` | 抓到（3 种还原） |
| 0.7.0（41879b8） | 音频缓存音质档位匹配方向写反 | `NetPolicyPropertyTest.cacheNeverServesALowerQualityThanAsked` | 抓到 |
| 0.7.0（41879b8） | `::ffff:` 开头的地址一律当内网 | `NetPolicyPropertyTest.ipv4MappedIpv6IsJudgedLikeTheIpv4ItCarries` | 抓到 |
| 0.7.0（41879b8） | 只有 lan 权限的插件访问内网被要求 network 权限 | `NetPolicyPropertyTest.networkGateFollowsThePermissionTable` | 抓到（含大写协议） |
| 0.7.0（41879b8） | 内网 http 封面被强制改 https | `NetPolicyPropertyTest.lanCoversKeepTheirSchemeAndPublicOnesGoHttps` | 抓到 |
| 61fde5a | `ctx.instrumental` 和间奏倒计时判定不一致；第一句前 `ctx.index` 不是 -1 | `PluginViewPropertyTest.overlayCtxAgreesWithTheInterludeCountdown` | 抓到 |
| ce51079 | 没有 player.read 权限也能从 `layout(ctx)` 拿到播放数据 | `PluginViewPropertyTest.ctxCarriesNoPlaybackDataWithoutPlayerRead` | 抓到 |
| 64f8bd6 | 滑块值带单精度尾数（0.92 → 0.9200000166893005） | `PluginViewPropertyTest.sliderSettingsReachThePluginExactlyAsWritten` | 抓到 |
| 14cc228 | 滑块上下限写反 / 相等，拖动值没对齐 step | `PluginViewPropertyTest.sliderRangeIsAlwaysUsable`、`snappedSliderValuesStayInRangeAndOnTheGrid` | 抓到（4 种还原） |
| — | 扫色进度越界或倒退 | `PluginViewPropertyTest.sweepProgressStaysInRangeAndNeverRewinds` | 不变量，无对应历史 bug |
| 8046b7a | 连续触发时被取消的求值记成脚本异常，三次后降级 | `OverlaySessionPropertyTest.anyTriggerRhythmSettlesOnTheLastReasonWithoutFallingBack` | 抓到；最小反例是 `init` 后 1ms 触发 `line` |
| 14cc228 | 首次显示时插件拿到的 `ctx.reason` 是 theme | 同上 | 抓到 |

## 没有写成属性测试的

这些 bug 的根因不在能单独跑的纯逻辑或状态机里，属性测试帮不上；需要真机、原生库或截图对比。

| 版本 / 提交 | bug | 原因 |
| --- | --- | --- |
| 0.7.0（05f1889） | 桌面版排队下一首的请求头覆盖当前歌曲 | 在桌面 mpv 封装里，要真的 libmpv 才能观察 |
| 0.6.8 | 已起播仍误弹「无法播放」（取消被当成错误） | 走真实加载协程和平台播放器；引擎测试里的 FakeAudio 不经过这条路径 |
| 0.6.8 | 长按快进 / 快退闪退、倍速卡死 | 安卓跨线程访问播放器、libmpv 加锁，平台相关 |
| 0.7.1（4471240） | 电脑版底栏长按快进自己停下 | 布局挤动按钮导致指针滑出，属于界面排版 |
| 0.7.1（45af491） | 输出设备停止拉流时卡死 | 原生音频输出线程 |
| 0.7.1（c387f00） | 桌面歌词字形出血被裁 #10 | 字体绘制，需截图对比 |
| 0.7.0（0a5af99） | 歌词滚动、桌面歌词换句、侧栏高亮等界面细节 | 动画和排版 |
| 0.7.0（41879b8） | VST3 参数位标志、块大小、mpv 缓冲门控等 | 原生插件宿主和平台配置 |
| 0.6.9（56805ec） | Windows 媒体键 | Windows 全局热键 |
| 0.6.8（efddaf7） | 安卓网页登录 Cookie 合并 | Android WebView |
| 0.6.8 | macOS 点 Dock 图标不能恢复窗口 | macOS 应用事件 |
| 0.6.8 | 开启 / 导入音源插件后不生效 | 全局刷新顺序（`Plugins.rev` → `Store.refreshAll`），依赖 Compose 状态和音源插件加载 |
| 0.6.8 | 部分音源进入用户主页报错 | 按音源能力显隐按钮，界面逻辑 |
| 0.6.8 | 透明 CD 壳重影、手机端排版 | 绘制 |
| 0.6.7 #3 / #4 | 逐字浮光动效、通知栏进入播放页 | 动画 / Android PendingIntent |
| 0.6.6 | 浅色主题硬编码色值 | 主题令牌，需截图对比 |
| 0.6.5 | 启动时立即播放误报「未启用插件」、插件浮窗跨线程挂载闪退 | 启动时序和桌面窗口线程 |
| 0.6.4 | 均衡器用了精简 FFmpeg 不含的滤镜 | 依赖原生 FFmpeg 构建 |
| 0.6.2 | Windows 中文路径 GBK、静音无声、深色模式开关闭包过期 | 平台编码、mpv 状态、Compose 闭包 |
| 0.6.1 | 歌词页滚轮、「关于」版本号写死 | 界面 |
| 0.6.0 | macOS 网页登录卡死、iOS CarPlay、5 处边界崩溃 | 平台；边界崩溃没有留下可还原的细节 |
| 0.5.0 | 扫码登录校验值丢精度 | 扫码协议由音源插件实现，不在本仓 |

## 跑这些测试

```bash
cd desktop && ./gradlew test --tests 'cc.catsuki.nekoplay.props.*'
```

失败时 kotest 会打印缩小后的反例和随机种子；把种子填回 `checkAll` 可以稳定复现。
