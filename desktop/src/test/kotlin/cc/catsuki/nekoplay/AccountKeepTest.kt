package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #38 设置页显示「未登录」、账号卡却是登录的：
 * 刷新账号时插件报错（网络、风控）就把账号和歌单整个丢掉，要等下一次刷新或重启才回来。
 */
class AccountKeepTest {
    @BeforeTest fun setUp() { TestEnv.init() }
    @AfterTest fun tearDown() { Plugins.delete("_acckeep"); PluginStore.waitBeforeRetry = ::retryDelay; runBlocking { PluginStore.refresh().join() } }

    private val ids = Arb.element("a", "b", "c")
    private val pls = Arb.list(Arb.bind(Arb.element("1", "2"), Arb.boolean()) { n, l -> Playlist(n, "p$n", 1, null, liked = l) }, 0..2)
    private val names = Arb.element("x", "y")
    private val check: Arb<AccountCheck> = Arb.choice(
        Arb.bind(names, pls.orNull(.4)) { n, p -> AccountCheck.In(n, p) as AccountCheck },
        Arb.element(AccountCheck.Out, AccountCheck.Failed, AccountCheck.Failed),
    )
    private val state = Arb.bind(Arb.map(ids, names, 0, 3), Arb.map(ids, pls, 0, 3)) { a, p ->
        AccountState(a, p.filterKeys { it in a })
    }

    @Test fun onlyAnExplicitLogOutDropsAnAccount() = runBlocking<Unit> {
        checkAll(5000, state, Arb.map(ids, check, 0, 3)) { prev, checks ->
            val r = mergeAccounts(prev, checks)
            val at = "prev=$prev checks=$checks → $r"
            for (id in listOf("a", "b", "c")) {
                when (val c = checks[id]) {
                    // 关掉、删掉的插件、明确说没登录的：去掉
                    null, AccountCheck.Out -> { assertNull(r.accounts[id], at); assertNull(r.playlists[id], at) }
                    // 没查成：原样沿用，标成「沿用的」
                    AccountCheck.Failed -> {
                        assertEquals(prev.accounts[id], r.accounts[id], at); assertEquals(prev.playlists[id], r.playlists[id], at)
                        assertEquals(id in prev.accounts, id in r.stale, at)
                    }
                    is AccountCheck.In -> {
                        assertEquals(c.name, r.accounts[id], at); assertTrue(id !in r.stale, at)
                        // 歌单没拉到：同一个账号沿用上次的，换了账号就不沿用
                        val want = c.playlists ?: prev.playlists[id]?.takeIf { prev.accounts[id] == c.name }
                        assertEquals(want, r.playlists[id], at)
                    }
                }
            }
            assertTrue(r.accounts.keys.containsAll(r.playlists.keys) && r.accounts.keys.containsAll(r.stale), at)
            assertEquals(checks.values.any { it == AccountCheck.Failed || (it is AccountCheck.In && it.playlists == null) }, needsRetry(checks), at)
        }
    }

    @Test fun retryBacksOffFromThirtySecondsToFiveMinutes() {
        val d = (0..20).map { retryDelay(it) }
        assertEquals(30_000L, d[0]); assertEquals(300_000L, d.last())
        assertTrue(d.zipWithNext().all { (a, b) -> b >= a && b <= 2 * a })
    }

    @Test fun theSavedCopyReadsBackTheSame() = runBlocking<Unit> {
        val pl = Arb.bind(Arb.string(0..6), Arb.string(0..6), Arb.int(0..999), Arb.string(0..4).orNull(), Arb.boolean(), Arb.boolean()) { i, n, c, cv, l, m ->
            Playlist(i, n, c, cv?.ifEmpty { null }, l, m)
        }
        checkAll(800, Arb.map(Arb.string(1..5), Arb.string(0..8), 0, 4), Arb.map(Arb.string(1..5), Arb.list(pl, 0..3), 0, 4)) { a, p ->
            val st = AccountState(a, p.filterKeys { it in a })
            assertEquals(st, PluginStore.decode(PluginStore.encode(st)))
        }
    }

    @Test fun aFailedCheckKeepsTheAccountThenRetriesUntilItRecovers() = runBlocking<Unit> {
        val s = Plugins.importAll("""
            // @id _acckeep
            // @name _acckeep
            // @version 1.0.0
            let mode = 'ok', plsBad = false, calls = 0;
            nk.register({
              setMode(m) { mode = m; }, setPlsBad(v) { plsBad = v; }, calls() { return calls; },
              async account() { calls++; if (mode === 'bad') throw new Error('网络错误'); return mode === 'out' ? null : { uid: '9', name: 'me' }; },
              async myPlaylists() { if (plsBad) throw new Error('风控'); return [{ id: 'L', name: '我喜欢', count: 3, liked: true }]; },
            });
        """.trimIndent())
        val id = s.id
        val saved = File(Plat.impl.filesDir, "accounts.json")
        PluginStore.refresh().join()
        assertEquals("me", PluginStore.accounts.value[id])
        assertEquals(listOf("@$id:L"), PluginStore.playlists.value[id]?.map { it.id })

        // 歌单拉不到：账号照旧、歌单沿用
        s.call("setPlsBad", true); PluginStore.refresh().join()
        assertEquals(listOf("@$id:L"), PluginStore.playlists.value[id]?.map { it.id })
        s.call("setPlsBad", false)

        // 查账号出错：仍显示登录着，标成沿用，存盘的也还在
        PluginStore.waitBeforeRetry = { 60_000L }
        s.call("setMode", "bad"); PluginStore.refresh().join()
        assertEquals("me", PluginStore.accounts.value[id]); assertTrue(id in PluginStore.stale.value)
        assertEquals(listOf("@$id:L"), PluginStore.playlists.value[id]?.map { it.id })
        assertEquals("me", PluginStore.decode(saved.readText()).accounts[id], "存盘的账号被抹掉了")

        // 自动重试：恢复后不再是沿用的
        PluginStore.waitBeforeRetry = { 30L }
        PluginStore.refresh().join()
        s.call("setMode", "ok")
        withTimeout(5000) { while (id in PluginStore.stale.value) delay(10) }
        assertEquals("me", PluginStore.accounts.value[id])

        // 一直出错：重试有上限
        s.call("setMode", "bad")
        val before = (s.call("calls") as Number).toInt()
        PluginStore.refresh().join(); delay(1500)
        assertEquals(1 + PluginStore.MAX_RETRY, (s.call("calls") as Number).toInt() - before)

        // 插件明确说没登录：去掉
        s.call("setMode", "out"); PluginStore.refresh().join()
        assertNull(PluginStore.accounts.value[id]); assertNull(PluginStore.playlists.value[id]); assertTrue(id !in PluginStore.stale.value)

        // 主动退出：不等插件回话直接去掉
        s.call("setMode", "ok"); PluginStore.refresh().join(); assertEquals("me", PluginStore.accounts.value[id])
        s.call("setMode", "bad"); PluginStore.drop(id).join()
        assertNull(PluginStore.accounts.value[id]); assertNull(PluginStore.decode(saved.readText()).accounts[id])
        PluginStore.refresh().join(); assertNull(PluginStore.accounts.value[id], "退出后出错又把账号带回来了")
    }
}
