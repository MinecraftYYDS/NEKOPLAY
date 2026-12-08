package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #35 曲库页的「我喜欢」有时消失，重启才出现：
 * 歌单刷新拿到残缺的结果（空列表、少了「我喜欢」）时直接覆盖了内存和缓存。
 */
class LikedPlaylistKeepTest {
    @BeforeTest fun setUp() { TestEnv.init() }
    @AfterTest fun tearDown() { Plugins.delete("_likedkeep"); Store.playlists.value = emptyList() }

    private val pl = Arb.bind(Arb.element("a", "b"), Arb.element("1", "2", "3", "4"), Arb.boolean()) { pid, n, liked ->
        Playlist("@$pid:$n", "p$n", 1, null, liked = liked)
    }

    @Test fun anIncompleteRefreshNeverDropsTheLikedPlaylist() = runBlocking<Unit> {
        checkAll(4000, Arb.list(pl, 0..5), Arb.list(pl, 0..5), Arb.element("a", "b", null)) { old, fresh, main ->
            val r = mergeRefreshedPlaylists(old, fresh, main)
            val at = "old=$old fresh=$fresh main=$main → $r"
            val oldLiked = old.firstOrNull { it.liked }
            val keep = oldLiked != null && main != null && Plugins.pidOf(oldLiked.id) == main
            when {
                // 完整的结果、或者原来的「我喜欢」不是当前主音源的：原样用新结果
                fresh.any { it.liked } || !keep -> assertSame(fresh, r, at)
                // 空列表：整份保留
                fresh.isEmpty() -> assertSame(old, r, at)
                else -> {
                    assertEquals(oldLiked, r.first(), at)
                    assertEquals(fresh.filter { it.id != oldLiked!!.id }, r.drop(1), at)
                }
            }
            if (keep) assertTrue(r.any { it.liked }, "「我喜欢」丢了：$at")
        }
    }

    @Test fun aMissingPluginIsAnErrorNotAnEmptyList() = runBlocking<Unit> {
        assertFailsWith<SourceError> { Plugins.myPlaylists("_not_installed") }
    }

    @Test fun refreshKeepsLikedAndTheCacheWhenThePluginReturnsNothing() = runBlocking<Unit> {
        val s = Plugins.importAll("""
            // @id _likedkeep
            // @name _likedkeep
            // @version 1.0.0
            let empty = false;
            nk.register({
              setEmpty(v) { empty = v; },
              async account() { return { uid: '9', name: 'me' }; },
              async myPlaylists() { return empty ? [] : [{ id: 'L', name: '我喜欢', count: 3, liked: true }, { id: 'P', name: 'p', count: 1, mine: true }]; },
            });
        """.trimIndent())
        Store.init(); Plugins.preferredHomeId = { s.id }
        try {
            Store.playlists.value = emptyList()
            Store.refreshPlaylists().join()
            assertEquals(listOf("@_likedkeep:L", "@_likedkeep:P"), Store.playlists.value.map { it.id })
            val cache = File(Store.tracksFile("playlists").path)
            val before = cache.readText()
            // 之后插件返回空列表（读不到 cookie、接口没返回歌单字段）
            s.call("setEmpty", true)
            Store.refreshPlaylists().join()
            assertTrue(Store.playlists.value.any { it.liked }, "「我喜欢」消失了")
            assertEquals(before, cache.readText(), "缓存被残缺结果覆盖，重启前一直是空的")
        } finally { Plugins.preferredHomeId = { "" } }
    }
}
