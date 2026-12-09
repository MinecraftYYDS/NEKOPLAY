package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceSessionsTest {
    private val slot = "vip"
    private val trial = "https://cdn.example.test/trial.mp3"
    private val full = "https://cdn.example.test/borrowed.flac"

    private suspend fun fixture(test: suspend (JsSource, Audio) -> Unit) {
        TestEnv.init()
        val real = Plat.impl
        val data = mutableMapOf<String, String>()
        Plat.impl = object : PlatImpl by real {
            override val sourceSessionVault = object : SourceSessionVault {
                override fun read(key: String) = data[key]
                override fun write(key: String, value: String?) { if (value == null) data.remove(key) else data[key] = value }
            }
        }
        val source = Plugins.importAll(
            """
            // @id _source_sessions_test
            // @api 4
            // @playbackSession vip
            nk.register({
              account() { return nk.store.get('account'); },
              daily() { return nk.store.get('account') || 'guest'; },
              like(id) { nk.store.set('liked', id); },
              loginCheck(key, ctx) {
                if (ctx.slot !== 'vip' || nk.store.get('account') !== null) throw Error('primary leaked');
                let pairedAvailable = false;
                try { nk.net.paired(); pairedAvailable = true; } catch (_) {}
                if (pairedAvailable) throw Error('primary pairs leaked');
                nk.store.set('account', 'borrower');
                return { state: key, credential: { token: 'test-borrowed-secret' } };
              },
              stream(id, q, ctx) {
                if (id === 'network') throw Error('offline');
                if (id === 'normal') return { url: 'https://cdn.example.test/' + ctx.purpose + '.mp3' };
                if (id === 'copyright' || id === 'purchase') return { restriction: id, error: id };
                if (id === 'trial') return { url: '$trial', trial: true };
                return { url: '$trial', trial: true, restriction: 'vip' };
              },
              resolvePlayback(id, q, primary, ctx) {
                if (ctx.slot !== 'vip' || ctx.credential.token !== 'test-borrowed-secret' ||
                    ctx.purpose !== 'playback' || nk.store.get('account') !== null || primary.restriction !== 'vip') throw Error('wrong context');
                if (id === 'expired') return { status: 'relogin' };
                if (id === 'temporary') return { status: 'temporaryError' };
                return { status: 'ok', url: '$full', badge: 'TEST VIP' };
              },
              render() { return { type: 'text' }; },
              async onAction(action) {
                if (action === 'status') return nk.auth.status('vip');
                if (action === 'remove') return nk.auth.remove('vip');
                return nk.auth.open({ slot: 'vip', mode: 'qr' });
              },
            });
            """.trimIndent(),
        )
        try {
            source.writeStoreRaw("account", null)
            test(source, real.audio)
        }
        finally {
            Plugins.get(source.id)?.let { SourceSessions.remove(it, slot) }
            Plugins.delete(source.id)
            Plat.impl = real
        }
    }

    private suspend fun login(source: JsSource) {
        val lease = assertNotNull(SourceSessions.begin(source, slot))
        val login = source.isolatedCopy()
        try {
            val result = login.call("loginCheck", "done", JSONObject().put("slot", slot))
            assertTrue(SourceSessions.completeLogin(source, slot, lease, result))
        } finally { login.close().join() }
    }

    @Test fun slotLoginLeavesPrimaryAndBackupsAlone() = runBlocking {
        fixture { source, _ ->
            assertTrue("source.sessions" in PluginBridge.features())
            assertEquals("guest", source.call("daily"))
            assertEquals("empty", Plugins.dispatchPageAction(source.id, "status")?.optString("state"))
            assertEquals("qr", Plugins.dispatchPageAction(source.id, "login")?.optJSONObject("auth")?.optString("mode"))
            assertEquals("remove", Plugins.dispatchPageAction(source.id, "remove")?.optJSONObject("auth")?.optString("op"))
            login(source)
            assertEquals(full, SourcePlayback.resolve("@${source.id}:vip", 3, MediaPurpose.PLAYBACK).stream?.url)
            assertEquals("guest", source.call("daily"))
            val state = Plugins.dispatchPageAction(source.id, "status")
            assertEquals("ready", state?.optString("state"))
            assertFalse(state.toString().contains("test-borrowed-secret"))

            source.writeStoreRaw("account", "\"primary\"")
            val lease = assertNotNull(SourceSessions.begin(source, slot))
            assertFailsWith<SourceError> { SourceSessions.completeLogin(source, slot, lease, JSONObject().put("state", "refused")) }
            assertEquals("ready", SourceSessions.snapshot(source, slot).status)
            assertEquals("primary", source.call("account"))
            assertEquals("primary", source.call("daily"))
            Plugins.like("@${source.id}:5", true)
            assertEquals("\"5\"", source.storeRaw("liked"))
            assertFalse(Backup.dump(login = true).optJSONObject("plugin_${source.id}").toString().contains("test-borrowed-secret"))
            Plugins.load()
            val reloaded = assertNotNull(Plugins.get(source.id))
            assertTrue(reloaded !== source)
            assertEquals("ready", SourceSessions.snapshot(reloaded, slot).status)
        }
    }

    @Test fun downloadPreloadAndNonVipNeverUseBorrowedAddress() = runBlocking {
        fixture { source, _ ->
            suspend fun resolve(id: String, purpose: MediaPurpose) = SourcePlayback.resolve("@${source.id}:$id", 3, purpose)
            login(source)
            val result = resolve("vip", MediaPurpose.PLAYBACK)
            assertEquals(full, result.stream?.url)
            assertEquals("TEST VIP", result.borrowed?.badge)
            assertEquals(trial, resolve("vip", MediaPurpose.PRELOAD).stream?.url)
            assertFailsWith<SourceError> { SourceApi.stream("@${source.id}:vip", 3) }
            assertEquals("https://cdn.example.test/preload.mp3", resolve("normal", MediaPurpose.PRELOAD).stream?.url)
            assertEquals("https://cdn.example.test/download.mp3", SourceApi.stream("@${source.id}:normal", 3).url)
            assertEquals("https://cdn.example.test/playback.mp3", resolve("normal", MediaPurpose.PLAYBACK).stream?.url)
            assertNull(resolve("trial", MediaPurpose.PLAYBACK).borrowed)
            assertNull(resolve("copyright", MediaPurpose.PLAYBACK).stream)
            assertNull(resolve("purchase", MediaPurpose.PLAYBACK).stream)
            assertFailsWith<SourceError> { resolve("network", MediaPurpose.PLAYBACK) }
        }
    }

    @Test fun replacementRemovalAndExpiryInvalidateResultsAlreadyReturned() = runBlocking {
        fixture { source, realAudio ->
            val id = "@${source.id}:vip"
            val track = Track(id, "Track", "", "", 0, null)
            val opened = mutableListOf<String>()
            val audio = object : Audio by realAudio {
                override fun openOnline(url: String, startMs: Long, autoplay: Boolean, meta: Track) { opened += url }
                override fun open(url: String?, cacheKey: String, startMs: Long, autoplay: Boolean, meta: Track) = error("offline cache")
                override fun queueNext(url: String?, cacheKey: String, meta: Track) = error("borrowed preload")
            }
            login(source)
            val beforeReplace = SourcePlayback.resolve(id, 3, MediaPurpose.PLAYBACK)
            EngineOnline.open(audio, null, track, beforeReplace, 0, true)
            assertNull(EngineOnline.queue(audio, null, track, SourcePlayback.resolve(id, 3, MediaPurpose.PRELOAD)))
            login(source)
            EngineOnline.open(audio, null, track, beforeReplace, 0, true)
            val beforeRemove = SourcePlayback.resolve(id, 3, MediaPurpose.PLAYBACK)
            val inFlightLogin = assertNotNull(SourceSessions.begin(source, slot))
            SourceSessions.remove(source, slot)
            assertFalse(SourceSessions.completeLogin(source, slot, inFlightLogin, JSONObject().put("state", "done").put("credential", "late")))
            EngineOnline.open(audio, null, track, beforeRemove, 0, true)
            assertEquals(listOf(full, trial, trial), opened)
            assertEquals("empty", SourceSessions.snapshot(source, slot).status)

            login(source)
            val temporary = SourcePlayback.resolve("@${source.id}:temporary", 3, MediaPurpose.PLAYBACK)
            assertTrue(temporary.stream?.trial.orEmpty().contains("暂时不可用"))
            assertEquals("ready", SourceSessions.snapshot(source, slot).status)
            val expired = SourcePlayback.resolve("@${source.id}:expired", 3, MediaPurpose.PLAYBACK)
            assertTrue(expired.stream?.trial.orEmpty().contains("重新登录"))
            assertEquals("relogin", SourceSessions.snapshot(source, slot).status)
            assertNull(SourcePlayback.resolve(id, 3, MediaPurpose.PLAYBACK).borrowed)
        }
    }

    @Test fun windowsVaultRoundTripsReplacementAndRemoval() {
        if (!com.sun.jna.Platform.isWindows()) return
        TestEnv.init()
        val dir = kotlin.io.path.createTempDirectory("nekoplay-dpapi-test").toFile()
        val key = "test:vip"
        val vault = WindowsSessionVault(dir)
        try {
            assertNull(vault.read(key))
            vault.write(key, """{"credential":"first"}""")
            assertEquals("""{"credential":"first"}""", vault.read(key))
            vault.write(key, """{"credential":"second"}""")
            assertEquals("""{"credential":"second"}""", vault.read(key))
            vault.write(key, null)
            assertNull(vault.read(key))
        } finally {
            vault.write(key, null)
            dir.delete()
        }
    }
}
