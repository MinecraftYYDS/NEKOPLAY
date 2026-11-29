package cc.catsuki.nekoplay

import cc.catsuki.nekoplay.Plat
import java.io.File

/** 测试环境：桌面平台实现 + 临时用户目录（build.gradle.kts 里把 user.home 指到 build/test-home） */
object TestEnv {
    /** 仓库根目录 */
    val repo: File by lazy { File(System.getProperty("nekoplay.repo") ?: "..").absoluteFile }

    private var ready = false
    @Synchronized fun init() {
        if (ready) return
        Plat.impl = DesktopPlat()
        ready = true
    }
}

/** 测试用：导入并授予脚本声明的全部权限（相当于用户在确认框里全部同意） */
suspend fun Plugins.importAll(text: String): JsSource = import(text, PluginPerms.inspect(text).declared, "file")
