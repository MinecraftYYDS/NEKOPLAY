package cc.catsuki.nekoplay.props

import cc.catsuki.nekoplay.Audio
import cc.catsuki.nekoplay.EngineCache
import cc.catsuki.nekoplay.Fx
import cc.catsuki.nekoplay.MediaHeaders
import cc.catsuki.nekoplay.PluginNet
import cc.catsuki.nekoplay.PluginPerms
import cc.catsuki.nekoplay.Plugins
import cc.catsuki.nekoplay.SourceApi
import cc.catsuki.nekoplay.TestEnv
import cc.catsuki.nekoplay.Track
import cc.catsuki.nekoplay.importAll
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.set
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 0.7.0「清理全仓过度限制、写反门控」（41879b8）里能用属性描述的几条：
 * - 音频缓存音质档位匹配方向写反：缓存里只有更低音质时不能拿来顶替
 * - 只有 lan 权限的插件访问内网被要求 network 权限
 * - ::ffff: 开头的 IPv6 地址一律当成内网，映射的公网 IPv4 被误拦
 * - 内网 http 封面被强制改成 https 打不开
 */
class NetPolicyPropertyTest {
    private class CacheAudio(val cached: Set<String>) : Audio {
        override var listener: Audio.Listener? = null
        override fun isCached(key: String) = key in cached
        override fun open(url: String?, cacheKey: String, startMs: Long, autoplay: Boolean, meta: Track) {}
        override fun play() {}
        override fun pause() {}
        override fun seek(ms: Long) {}
        override val isPlaying = false
        override val idle = true
        override val position = 0L
        override val buffered = 0L
        override fun cacheBytes() = 0L
        override fun clearCache() {}
        override var volume = 1f
        override fun applyFx(fx: Fx) {}
    }

    @Test fun cacheNeverServesALowerQualityThanAsked() = runBlocking<Unit> {
        val levels = SourceApi.LEVELS.indices
        checkAll(2000, Arb.set(Arb.int(levels), 0..levels.last + 1), Arb.int(-1..levels.last + 1)) { cachedIdx, want ->
            val audio = CacheAudio(cachedIdx.map { EngineCache.key("t", SourceApi.LEVELS[it]) }.toSet())
            val got = EngineCache.cachedLevel("t", want, audio, null)?.first?.let { SourceApi.LEVELS.indexOf(it) }
            val target = want.coerceIn(levels)
            // 应选「不低于目标的已缓存档位里最低的一个」；没有就去联网取
            assertEquals(cachedIdx.filter { it >= target }.minOrNull(), got, "缓存 $cachedIdx，要 $want 档")
        }
    }

    private val octet = Arb.int(0..255)
    private val ipv4 = Arb.bind(octet, octet, octet, octet) { a, b, c, d -> listOf(a, b, c, d) }

    @Test fun ipv4MappedIpv6IsJudgedLikeTheIpv4ItCarries() = runBlocking<Unit> {
        checkAll(5000, ipv4, Arb.boolean()) { p, hex ->
            val v4 = p.joinToString(".")
            val mapped = if (hex) "::ffff:%x:%x".format(p[0] shl 8 or p[1], p[2] shl 8 or p[3]) else "::ffff:$v4"
            assertEquals(PluginNet.isPrivateHost(v4), PluginNet.isPrivateHost(mapped), "$mapped 和 $v4 的判断不一致")
        }
    }

    @Test fun networkGateFollowsThePermissionTable() = runBlocking<Unit> {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _prop_gate
            // @name _prop_gate
            // @type feature
            // @version 1.0.0
            // @api 3
            // @permissions network, lan
            // @hosts api.example.org
            nk.registerFeature({});
        """.trimIndent())
        try {
            val hosts = Arb.element("127.0.0.1", "192.168.1.8", "10.0.0.2", "nas.local", "localhost", "api.example.org", "cdn.api.example.org", "evil.example.com", "8.8.8.8")
            checkAll(300, Arb.boolean(), Arb.boolean(), hosts, Arb.element("http", "https", "HTTPS")) { net, lan, host, scheme ->
                PluginPerms.set(s.id, "network", net); PluginPerms.set(s.id, "lan", lan)
                val private = PluginNet.isPrivateHost(host)
                val expected = if (private) lan else net && PluginPerms.hostAllowed(host, s.hosts)
                val ok = runCatching { PluginNet.check(s, "$scheme://$host/x") }.isSuccess
                assertEquals(expected, ok, "network=$net lan=$lan 访问 $host")
            }
        } finally { Plugins.delete(s.id) }
    }

    @Test fun lanCoversKeepTheirSchemeAndPublicOnesGoHttps() = runBlocking<Unit> {
        TestEnv.init()
        val hosts = Arb.element("192.168.1.8", "10.1.2.3", "nas.local", "127.0.0.1", "img.example.com", "p1.music.126.net", "8.8.8.8")
        checkAll(300, hosts, Arb.int(1..2000)) { host, px ->
            val out = MediaHeaders.resize("http://$host/a/cover.jpg", px)
            if (PluginNet.isPrivateHost(host)) assertTrue(out.startsWith("http://$host"), "内网封面被改了协议：$out")
            else assertTrue(out.startsWith("https://"), "公网封面没有升级 https：$out")
        }
    }
}
