package cc.catsuki.nekoplay

/** 插件页面、插件权限和画面插件（插件接口 v4）的词条；I18nDict 的 en / ja 会合并进来 */
internal object I18nPluginDict {
    val en: Map<String, String> = mapOf(
        "桌面歌词已锁定" to "Desktop lyrics locked", "点按这里解锁" to "Tap to unlock",
        "在 NEKOPLAY 里隐藏" to "Hide inside NEKOPLAY", "回到本应用时先收起桌面歌词，离开后再出现" to "Hide the lyrics while NEKOPLAY is open and show them again when you leave",
        "请允许 NEKOPLAY 显示在其他应用上层" to "Allow NEKOPLAY to display over other apps",
        "在其他窗口或应用上层显示歌词（支持锁定与一键回正）" to "Show lyrics on top of other windows or apps (lock and re-center supported)",
        // 权限（PluginPerms）
        "本地存储" to "Local Storage", "保存插件自己的设置和缓存（与其它插件隔离）" to "Save the plugin's own settings and cache (isolated from other plugins)",
        "界面动效" to "Interface Motion", "替换界面的动画曲线与转场" to "Replace interface animation curves and transitions",
        "重力感应" to "Tilt Sensor", "读取手机倾斜角度做视差效果" to "Read the phone's tilt for parallax effects",
        "界面调整" to "Interface Tweaks", "临时收起侧栏" to "Temporarily collapse the sidebar",
        "桌面悬浮窗" to "Desktop Overlays",
        "创建透明置顶的自定义悬浮窗（如桌面歌词、信息挂件）" to "Create transparent always-on-top overlays (such as desktop lyrics or info widgets)",
        "托盘菜单" to "Tray Menu", "在系统托盘右键菜单中添加快捷操作项" to "Add quick actions to the system tray menu",
        "布局微调" to "Layout Tweaks", "覆写播放页等界面的命名布局参数" to "Override named layout values on the player and other screens",
        "全局快捷键" to "Global Hotkeys", "注册系统级全局快捷键（窗口未聚焦时也能响应）" to "Register system-wide hotkeys (they work even when the window is not focused)",
        "联网" to "Network", "访问互联网上的服务" to "Access services on the internet",
        "读取播放状态" to "Read Playback", "知道你正在听什么、播放进度和播放队列" to "See what you're listening to, the playback position and the queue",
        "播放控制" to "Playback Control",
        "播放、暂停、切歌、跳转进度、替换播放列表（包含读取播放状态）" to "Play, pause, skip, seek and replace the queue (includes Read Playback)",
        "读取曲库" to "Read Library", "读取你的歌单、喜欢的歌和播放历史" to "Read your playlists, liked songs and play history",
        "处理歌词" to "Process Lyrics", "拿到正在显示的歌词并修改（翻译、罗马音等）" to "Get the lyrics on screen and change them (translation, romanization, etc.)",
        "本机与局域网" to "Local Network",
        "访问本机或局域网里的设备（自建服务器、本地模型、路由器等）" to "Access this device or devices on your local network (self-hosted servers, local models, routers, etc.)",
        "向局域网提供歌曲" to "Share Songs on Local Network",
        "把本地或已下载的歌临时放到局域网地址上，让音箱、电视等设备来拉取播放（投放用）" to "Temporarily share local or downloaded songs at a local network address so speakers, TVs and other devices can play them (for casting)",
        // 安装确认与来源
        "官方插件仓库" to "Official plugin repository", "订阅" to "Subscription", "网址" to "URL", "本地文件" to "Local file",
        "备份恢复" to "Restored from backup", "未记录（旧版本安装）" to "Unknown (installed by an older version)",
        "这个插件不是从订阅安装的，本体无法核对它的来源。请只安装你信任的作者的插件。" to
            "This plugin was not installed from a subscription, so NEKOPLAY can't verify where it came from. Only install plugins from authors you trust.",
        "不需要额外权限（只用本地存储等低风险能力）。" to "No extra permissions needed (only low-risk ones such as local storage).",
        "新版本新增了这些权限，可以逐项取消：" to "The new version asks for these permissions. You can turn off any of them:",
        "插件需要这些权限，可以逐项取消：" to "The plugin asks for these permissions. You can turn off any of them:",
        "高风险" to "High risk", "（任意网站）" to " (any website)", "仅" to "only",
        "这个插件既能读取你的听歌数据又能联网，可能会把数据发送到它的服务器。" to
            "This plugin can read your listening data and go online, so it could send that data to its servers.",
        "本体不认识的权限（不会生效）" to "Unknown permission (has no effect)",
        "其余权限沿用你之前的设置；装好后也可以在插件详情页随时收回。" to "Other permissions keep your earlier choices. You can revoke any of them on the plugin page later.",
        "装好后可以在插件详情页随时收回某项权限。" to "You can revoke any permission on the plugin page after installing.",
        // 插件列表与详情页
        "订阅与导入" to "Subscriptions & Import",
        "作者没有写介绍" to "No description from the author", "入口" to "Entry", "菜单" to "Menu", "常驻后台" to "Runs in background",
        "不需要额外权限" to "No extra permissions", "本体不认识的权限，不会生效" to "Unknown permission, has no effect", "自动授予" to "Granted automatically",
        "已安装版本" to "Installed version", "未安装" to "Not installed", "订阅里的最新版本" to "Latest in subscription", "需要 NEKOPLAY" to "Requires NEKOPLAY",
        "插件接口" to "Plugin API", "旧版" to "Legacy", "安装来源" to "Installed from", "来自订阅" to "From subscription", "点图片可放大" to "Tap an image to enlarge",
        "这个插件使用旧版接口（API v1），没有声明权限，建议更新到新版或卸载" to
            "This plugin uses the legacy API (v1) and declares no permissions. Update it or uninstall it.",
        "想要更多插件，可以在「订阅与导入」里添加别的订阅地址。" to "For more plugins, add other subscription URLs under \"Subscriptions & Import\".",
        "订阅是一份插件清单（index.json），里面的插件会出现在「发现」里，有新版本时自动提示。" to
            "A subscription is a plugin list (index.json). Its plugins show up in \"Discover\" and you get notified of new versions.",
        "读取中…" to "Loading…", "拉取失败" to "Couldn't fetch", "导入单个插件" to "Import a Plugin",
        "导入不在订阅里的插件脚本（.js）。请只导入可信来源的脚本。" to "Import a plugin script (.js) that isn't in a subscription. Only import scripts from sources you trust.",
        // 画面插件（插件接口 v4）
        "已注册" to "Registered", "注册失败，可能已被其他程序占用" to "Couldn't register. Another app may be using it.",
        "快捷键写法不对" to "Invalid shortcut", "和其他插件的快捷键冲突" to "Conflicts with another plugin's shortcut",
        "没有全局快捷键权限，未注册" to "Not registered: Global Hotkeys permission is off", "只在 Windows 上生效" to "Windows only",
        "NEKOPLAY 经典" to "NEKOPLAY Classic", "桌面歌词样式" to "Desktop Lyrics Style",
        "经典样式与已启用插件样式共用同一个悬浮窗；插件停用或异常时自动回落经典样式" to
            "Classic and enabled plugin styles share one floating window. If the plugin is disabled or fails, it falls back to Classic.",
        "画面已停用" to "Display stopped",
        "桌面歌词已切回经典样式；问题解决后到「设置 → 歌词 → 桌面歌词样式」重新选择" to
            "Desktop lyrics switched back to Classic. Once it's fixed, pick it again in Settings → Lyrics → Desktop Lyrics Style.",
        "浮窗暂不显示内容；关掉再打开、换歌或修改插件设置时会再试一次" to
            "The overlay shows nothing for now. It tries again when you reopen it, change tracks or change the plugin's settings.",
        "浮窗暂不显示内容；关掉再打开或修改插件设置时会再试一次" to
            "The overlay shows nothing for now. It tries again when you reopen it or change the plugin's settings.",
        // 本体弹窗与长连接（#55）
        "来自插件" to "From plugin",
        "插件请求" to "Plugin request",
        "允许插件连接这个服务器？" to "Let the plugin connect to this server?",
        "允许后插件可以和这个服务器保持长连接（比如多设备同步），连接时服务器能看到你的设备在线。" to
            "The plugin will be able to keep a live connection to this server (for example, to sync between devices). While connected, the server can see that your device is online.",
        "这个地址没有加密，传输内容可能被人看到。" to "This address is not encrypted, so others may be able to see what is sent.",
        "以后可以在插件详情页解除配对。" to "You can unpair it later on the plugin's details page.",
        "允许连接" to "Allow",
        "已配对的服务器" to "Paired servers",
        "解除" to "Unpair",
        "已解除配对" to "Unpaired",
    )

    val ja: Map<String, String> = mapOf(
        "桌面歌词已锁定" to "デスクトップ歌詞をロック中", "点按这里解锁" to "タップしてロック解除",
        "在 NEKOPLAY 里隐藏" to "NEKOPLAY の中では隠す", "回到本应用时先收起桌面歌词，离开后再出现" to "NEKOPLAY を開いている間は歌詞を隠し、離れるとまた表示します",
        "请允许 NEKOPLAY 显示在其他应用上层" to "NEKOPLAY に「他のアプリの上に重ねて表示」を許可してください",
        "在其他窗口或应用上层显示歌词（支持锁定与一键回正）" to "ほかのウィンドウやアプリの上に歌詞を表示（ロックと中央リセット対応）",
        // 权限（PluginPerms）
        "本地存储" to "ローカルストレージ", "保存插件自己的设置和缓存（与其它插件隔离）" to "プラグイン自身の設定とキャッシュを保存（他のプラグインとは分離）",
        "界面动效" to "UI モーション", "替换界面的动画曲线与转场" to "UI のアニメーションカーブと画面遷移を置き換える",
        "重力感应" to "傾きセンサー", "读取手机倾斜角度做视差效果" to "端末の傾きを読み取って視差効果に使う",
        "界面调整" to "UI の調整", "临时收起侧栏" to "サイドバーを一時的に折りたたむ",
        "桌面悬浮窗" to "デスクトップオーバーレイ",
        "创建透明置顶的自定义悬浮窗（如桌面歌词、信息挂件）" to "透明で最前面に表示されるオーバーレイを作成（デスクトップ歌詞や情報ウィジェットなど）",
        "托盘菜单" to "トレイメニュー", "在系统托盘右键菜单中添加快捷操作项" to "システムトレイのメニューにクイック操作を追加",
        "布局微调" to "レイアウト調整", "覆写播放页等界面的命名布局参数" to "再生画面などの名前付きレイアウト値を上書き",
        "全局快捷键" to "グローバルホットキー", "注册系统级全局快捷键（窗口未聚焦时也能响应）" to "システム全体のホットキーを登録（ウィンドウが非アクティブでも反応）",
        "联网" to "ネットワーク", "访问互联网上的服务" to "インターネット上のサービスにアクセス",
        "读取播放状态" to "再生状態の読み取り", "知道你正在听什么、播放进度和播放队列" to "再生中の曲、再生位置、再生キューを知る",
        "播放控制" to "再生コントロール",
        "播放、暂停、切歌、跳转进度、替换播放列表（包含读取播放状态）" to "再生、一時停止、曲送り、シーク、再生キューの置き換え（再生状態の読み取りを含む）",
        "读取曲库" to "ライブラリの読み取り", "读取你的歌单、喜欢的歌和播放历史" to "プレイリスト、お気に入り、再生履歴を読み取る",
        "处理歌词" to "歌詞の処理", "拿到正在显示的歌词并修改（翻译、罗马音等）" to "表示中の歌詞を取得して変更（翻訳、ローマ字など）",
        "本机与局域网" to "ローカルネットワーク",
        "访问本机或局域网里的设备（自建服务器、本地模型、路由器等）" to "この端末やローカルネットワーク上の機器にアクセス（自前のサーバー、ローカルモデル、ルーターなど）",
        "向局域网提供歌曲" to "ローカルネットワークに曲を公開",
        "把本地或已下载的歌临时放到局域网地址上，让音箱、电视等设备来拉取播放（投放用）" to "ローカルの曲やダウンロード済みの曲を一時的にローカルネットワーク上のアドレスで公開し、スピーカーやテレビなどで再生できるようにします（キャスト用）",
        // 安装确认与来源
        "官方插件仓库" to "公式プラグインリポジトリ", "订阅" to "購読", "网址" to "URL", "本地文件" to "ローカルファイル",
        "备份恢复" to "バックアップから復元", "未记录（旧版本安装）" to "不明（旧バージョンでインストール）",
        "这个插件不是从订阅安装的，本体无法核对它的来源。请只安装你信任的作者的插件。" to
            "このプラグインは購読からインストールされていないため、入手元を確認できません。信頼できる作者のプラグインだけをインストールしてください。",
        "不需要额外权限（只用本地存储等低风险能力）。" to "追加の権限は不要です（ローカルストレージなど低リスクの機能のみ）。",
        "新版本新增了这些权限，可以逐项取消：" to "新しいバージョンで追加された権限です。個別にオフにできます：",
        "插件需要这些权限，可以逐项取消：" to "プラグインが必要とする権限です。個別にオフにできます：",
        "高风险" to "高リスク", "（任意网站）" to "（任意のサイト）", "仅" to "限定",
        "这个插件既能读取你的听歌数据又能联网，可能会把数据发送到它的服务器。" to
            "このプラグインは再生データの読み取りとネットワーク接続の両方ができるため、データを自身のサーバーに送信する可能性があります。",
        "本体不认识的权限（不会生效）" to "不明な権限（効果なし）",
        "其余权限沿用你之前的设置；装好后也可以在插件详情页随时收回。" to "その他の権限は以前の設定を引き継ぎます。インストール後もプラグインの詳細画面でいつでも取り消せます。",
        "装好后可以在插件详情页随时收回某项权限。" to "インストール後、プラグインの詳細画面でいつでも個別の権限を取り消せます。",
        // 插件列表与详情页
        "订阅与导入" to "購読とインポート",
        "作者没有写介绍" to "作者による説明はありません", "入口" to "入口", "菜单" to "メニュー", "常驻后台" to "バックグラウンドで常駐",
        "不需要额外权限" to "追加の権限は不要", "本体不认识的权限，不会生效" to "不明な権限のため効果はありません", "自动授予" to "自動で許可",
        "已安装版本" to "インストール済みバージョン", "未安装" to "未インストール", "订阅里的最新版本" to "購読の最新バージョン", "需要 NEKOPLAY" to "必要な NEKOPLAY",
        "插件接口" to "プラグイン API", "旧版" to "旧版", "安装来源" to "インストール元", "来自订阅" to "購読から", "点图片可放大" to "画像をタップすると拡大します",
        "这个插件使用旧版接口（API v1），没有声明权限，建议更新到新版或卸载" to
            "このプラグインは旧 API（v1）を使っており、権限を宣言していません。更新するかアンインストールしてください。",
        "想要更多插件，可以在「订阅与导入」里添加别的订阅地址。" to "ほかのプラグインは「購読とインポート」で購読 URL を追加すると見つかります。",
        "订阅是一份插件清单（index.json），里面的插件会出现在「发现」里，有新版本时自动提示。" to
            "購読はプラグインの一覧（index.json）です。含まれるプラグインは「見つける」に表示され、新しいバージョンがあると通知されます。",
        "读取中…" to "読み込み中…", "拉取失败" to "取得に失敗しました", "导入单个插件" to "プラグインを個別にインポート",
        "导入不在订阅里的插件脚本（.js）。请只导入可信来源的脚本。" to "購読にないプラグインスクリプト（.js）をインポートします。信頼できる入手元のスクリプトだけをインポートしてください。",
        // 画面插件（插件接口 v4）
        "已注册" to "登録済み", "注册失败，可能已被其他程序占用" to "登録できませんでした。ほかのアプリが使用中の可能性があります",
        "快捷键写法不对" to "ショートカットの書式が正しくありません", "和其他插件的快捷键冲突" to "ほかのプラグインのショートカットと重複しています",
        "没有全局快捷键权限，未注册" to "グローバルホットキーの権限がないため未登録", "只在 Windows 上生效" to "Windows でのみ有効",
        "NEKOPLAY 经典" to "NEKOPLAY クラシック", "桌面歌词样式" to "デスクトップ歌詞のスタイル",
        "经典样式与已启用插件样式共用同一个悬浮窗；插件停用或异常时自动回落经典样式" to
            "クラシックと有効なプラグインのスタイルは同じフローティングウィンドウを使います。プラグインが無効になるかエラーが起きるとクラシックに戻ります。",
        "画面已停用" to "表示を停止しました",
        "桌面歌词已切回经典样式；问题解决后到「设置 → 歌词 → 桌面歌词样式」重新选择" to
            "デスクトップ歌詞はクラシックに戻りました。問題が解決したら「設定 → 歌詞 → デスクトップ歌詞のスタイル」で選び直してください。",
        "浮窗暂不显示内容；关掉再打开、换歌或修改插件设置时会再试一次" to
            "オーバーレイは現在何も表示していません。開き直す、曲を変える、プラグインの設定を変えると再試行します。",
        "浮窗暂不显示内容；关掉再打开或修改插件设置时会再试一次" to
            "オーバーレイは現在何も表示していません。開き直すか、プラグインの設定を変えると再試行します。",
        // 本体弹窗与长连接（#55）
        "来自插件" to "プラグインから",
        "插件请求" to "プラグインからのリクエスト",
        "允许插件连接这个服务器？" to "このサーバーへの接続をプラグインに許可しますか？",
        "允许后插件可以和这个服务器保持长连接（比如多设备同步），连接时服务器能看到你的设备在线。" to "許可すると、プラグインはこのサーバーと常時接続できます（複数デバイス間の同期など）。接続中はサーバーからこのデバイスがオンラインであることが分かります。",
        "这个地址没有加密，传输内容可能被人看到。" to "このアドレスは暗号化されていないため、送受信する内容を第三者に見られる可能性があります。",
        "以后可以在插件详情页解除配对。" to "あとでプラグインの詳細ページからペアリングを解除できます。",
        "允许连接" to "接続を許可",
        "已配对的服务器" to "ペアリング済みのサーバー",
        "解除" to "解除",
        "已解除配对" to "ペアリングを解除しました",
    )
}
