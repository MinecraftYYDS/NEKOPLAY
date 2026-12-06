package cc.catsuki.nekoplay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 音乐百科：音源插件 songWiki(id) 给的曲风、语种、BPM、获奖、简介等，按项列出 */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun SongWikiPage(t: Track) {
    val nav = LocalNav.current
    val p = c
    var err by remember(t.id) { mutableStateOf<String?>(null) }
    val wiki by produceState<SongWiki?>(null, t.id) {
        try { value = SourceApi.songWiki(t.id) ?: SongWiki(emptyList(), null) } catch (e: Exception) { err = e.message ?: "未知错误" }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 28.dp)) {
        item {
            Column {
                Tag("MUSIC WIKI")
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(t.cover, 72.dp, t.title)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        T(t.title, 20, w = 800, lines = 2, lh = 1.25f)
                        T(t.artist, 13, p.s, lines = 1)
                        T(trKnown(Plugins.sourceName(t.id) ?: ""), 11, p.s, mono = true, ls = .06f)
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
        val w = wiki
        when {
            err != null -> item { T(tr("加载失败：") + err, 13, p.bad, lines = 4, modifier = Modifier.padding(vertical = 28.dp)) }
            w == null -> item { T("LOADING", 13, p.s, mono = true, ls = .08f, modifier = Modifier.padding(vertical = 28.dp)) }
            w.entries.isEmpty() -> item { T(tr("这首歌还没有百科信息"), 13, p.s, modifier = Modifier.padding(vertical = 28.dp)) }
            // key 带序号：插件给了同名的两项（比如两个「标签」）也不会让列表崩掉
            else -> itemsIndexed(w.entries, key = { i, e -> rowKey(i, e.title) }) { _, e ->
                Column(Modifier.fillMaxWidth().cascadeEnter().bottomLine().padding(vertical = 12.dp)) {
                    T(e.title, 12, p.s, 700, mono = true, ls = .06f)
                    if (e.values.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            e.values.forEach { v -> Box(Modifier.nbf(1.dp, p.l2).padding(horizontal = 10.dp, vertical = 5.dp)) { T(v, 14) } }
                        }
                    }
                    if (e.text.isNotEmpty()) T(e.text, 14, p.k, lh = 1.6f, lines = 60, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        w?.url?.let { u ->
            item {
                val uri = androidx.compose.ui.platform.LocalUriHandler.current
                Box(Modifier.padding(top = 18.dp)) {
                    OutlineBtn(tr("在网页中查看完整百科"), pad = 14.dp) { runCatching { uri.openUri(u) }.onFailure { nav.toast = "打不开浏览器" } }
                }
            }
        }
    }
}
