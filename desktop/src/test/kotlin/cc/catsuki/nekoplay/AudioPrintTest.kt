package cc.catsuki.nekoplay

import io.kotest.property.Arb
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #34 听歌识曲的声纹，按 docs/audio-match.md 检查。
 * 和网易云服务端的端到端核对（真实歌曲片段：重采样到 16k / 48k、音量 ×0.05、加噪都能命中，纯噪声和静音不命中）在开发时手动跑过，CI 不连外网。
 */
class AudioPrintTest {
    private fun Random.gauss(): Double = (0 until 12).sumOf { nextDouble() } - 6.0
    private fun inflate(b: ByteArray): ByteArray {
        val inf = Inflater(); inf.setInput(b)
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && !inf.finished() && (inf.needsInput() || inf.needsDictionary())) error("zlib 流不完整"); out.write(buf, 0, n) }
        inf.end(); return out.toByteArray()
    }

    @Test fun storedZlibInflatesBackToTheSameBytes() = runBlocking<Unit> {
        checkAll(60, Arb.int(0..200_000)) { n ->
            val data = Random(n).nextBytes(n)
            assertContentEquals(data, inflate(AudioPrint.zlibStored(data)), "长度 $n")
        }
        for (n in listOf(0, 1, 65534, 65535, 65536, 131070, 131071)) assertContentEquals(ByteArray(n) { it.toByte() }, inflate(AudioPrint.zlibStored(ByteArray(n) { it.toByte() })), "长度 $n")
    }

    @Test fun durationIsAlwaysOneTheServerAcceptsAndWithinOneSecond() = runBlocking<Unit> {
        checkAll(5000, Arb.double(0.0..120.0)) { sec ->
            val r = AudioPrint.fit(sec)
            if (!(sec >= 1.1)) { assertNull(r, "$sec 秒太短"); return@checkAll }
            val (used, d) = r!!
            assertTrue(d in AudioPrint.DURATIONS, "$sec → $d")
            assertTrue(used <= sec + 1e-9, "不能补零：$sec → $used")
            assertTrue(abs(used - d) < 1.0, "$sec → 实际 $used、报 $d")
            // 能不截就不截
            if (AudioPrint.DURATIONS.any { abs(sec - it) < 0.9 }) assertEquals(sec, used, "$sec 不用截")
        }
    }

    private fun tone(hz: Double, sec: Double, rate: Int, amp: Double = 0.5) = FloatArray((sec * rate).toInt()) { (amp * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test fun aPureToneShowsUpAtItsFrequencyBin() {
        for (hz in listOf(440.0, 1000.0, 2500.0)) {
            // 底噪让对数谱的平均值有意义
            val r = Random(1)
            val x = tone(hz, 3.0, 8000).map { it + (r.nextFloat() - .5f) * 1e-3f }.toFloatArray()
            val p = AudioPrint.peaks(x)
            val bin = Math.round(hz / (8000.0 / 2048)).toInt()
            // 底噪也会有峰值；最强的那些要在这个频点上
            val top = p.sortedByDescending { it.value }.take(5)
            assertEquals(5, top.size, "$hz Hz 峰值太少")
            assertTrue(top.all { abs(it.bin - bin) <= 1 }, "$hz Hz 最强的峰应该在第 $bin 个频点：${top.map { it.bin }}")
        }
    }

    @Test fun peaksAreSortedInBandAndSilenceHasNone() {
        val r = Random(3)
        val t = tone(700.0, 4.0, 8000)
        val x = FloatArray(t.size) { (r.gauss() * 0.2).toFloat() + t[it] }
        val p = AudioPrint.peaks(x)
        assertTrue(p.isNotEmpty())
        assertEquals(p.sortedWith(compareBy<AudioPrint.Peak> { it.frame }.thenBy { it.bin }), p)
        assertTrue(p.all { it.bin in 25..1023 && it.frame in 0..(1 + (x.size - 2048) / 160) && it.value > 0f })
        assertTrue(AudioPrint.peaks(FloatArray(8000 * 3)).isEmpty())
        assertTrue(AudioPrint.peaks(FloatArray(2047)).isEmpty(), "不够一帧")
    }

    @Test fun loudnessDoesNotChangeThePeaks() {
        val r = Random(5)
        val a = tone(523.0, 3.0, 8000, 0.3); val b = tone(1760.0, 3.0, 8000, 0.1)
        val x = FloatArray(a.size) { (r.gauss() * 0.1).toFloat() + a[it] + b[it] }
        val base = AudioPrint.peaks(x)
        for (k in listOf(0.05f, 0.5f, 4f)) {
            val p = AudioPrint.peaks(FloatArray(x.size) { x[it] * k })
            assertEquals(base.map { it.bin to it.frame }, p.map { it.bin to it.frame }, "音量 ×$k 峰值位置变了")
            assertTrue(base.zip(p).all { (a, b) -> abs(a.value - b.value) < 1e-3f })
        }
    }

    /**
     * 回归锁：固定信号（扫频 + 噪声）的峰值。这组数值出自和网易云服务端核对过能命中的实现，
     * 改了任何一步（窗、频段、对数、三步找峰的半径和阈值、跳帧、排序）都会变；确实要改算法时先重新做端到端核对再更新。
     */
    @Test fun peaksOfAFixedSignalDoNotDrift() {
        val r = Random(2026)
        val x = FloatArray(8000 * 6) { i -> r.gauss().toFloat() * 0.05f + (0.3 * sin(2 * PI * (300 + i / 80.0) * i / 8000)).toFloat() }
        val p = AudioPrint.peaks(x)
        assertEquals(207, p.size)
        assertEquals(6465444563357510437L, p.fold(17L) { h, q -> h * 31 + q.bin * 7919L + q.frame })
        assertEquals(294.4546, p.sumOf { it.value.toDouble() }, 1e-3)
    }

    @Test fun resampleKeepsTheSignalAndLength() {
        val x = tone(300.0, 1.0, 44100)
        val y = AudioPrint.resample(x, 44100, 8000)
        assertEquals(8000, y.size)
        val ref = tone(300.0, 1.0, 8000)
        assertTrue((0 until 8000).all { abs(y[it] - ref[it]) < 0.01f }, "插值误差太大")
        assertContentEquals(ref, AudioPrint.resample(ref, 8000, 8000), "同采样率原样")
        assertEquals(0f, AudioPrint.resample(ref, 8000, 9000).last(), "不够的补 0")
    }

    /** 解出 rawdata：Base64 → AES-128-ECB → zlib → 文档里的二进制格式 */
    @Test fun rawdataFollowsTheDocumentedFormat() {
        val r = Random(9)
        val t = tone(440.0, 6.0, 44100)
        val pcm = FloatArray(t.size) { (r.gauss() * 0.1).toFloat() + t[it] }
        val p = AudioPrint.of(pcm, 44100)!!
        assertEquals(6, p.duration); assertEquals(6.0, p.seconds, 1e-9)
        val c = Cipher.getInstance("AES/ECB/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec("4B97221F27F02907".toByteArray(), "AES"))
        val plain = inflate(c.doFinal(Base64.getDecoder().decode(p.rawdata)))
        val b = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        fun str(n: Int) = String(ByteArray(n).also { b.get(it) }, Charsets.US_ASCII)
        val ver = "hyai_1.2.0_client_1.0.0"
        assertEquals(23, b.int); assertEquals(ver, str(23)); assertEquals(0, b.int); assertEquals(0f, b.float); assertEquals(6f, b.float)
        assertEquals("FPVER", str(5)); assertEquals(23, b.int); assertEquals(ver, str(23)); assertEquals("Peak", str(4))
        val n = b.int
        assertEquals(p.peaks, n); assertEquals(b.remaining(), n * 12)
        val peaks = AudioPrint.peaks(AudioPrint.resample(pcm, 44100, 48000))
        repeat(n) { assertEquals(peaks[it], AudioPrint.Peak(b.int, b.int, b.float)) }
        assertNull(AudioPrint.of(FloatArray(44100), 44100), "1 秒太短")
    }

    @Test fun matchResponseIsParsedInBothSongShapes() {
        val hits = AudioMatch.parse("""{"code":200,"data":{"result":[
            {"song":{"id":3444452494,"name":"ハテ","ar":[{"id":1,"name":"rN"},{"id":2,"name":"Frums"}],"al":{"id":9,"name":"Album","picUrl":"http://p1.music.126.net/x.jpg"},"dt":173000},"startTime":55020},
            {"song":{"id":"3460954064","name":"ハテ","artists":[{"id":3,"name":"Frums"}],"album":{"id":0,"name":"B"},"duration":172000},"startTime":55000,"score":0.8},
            {"song":{"id":3444452494,"name":"重复"}},
            {"song":{"id":"@x:1","name":"不是网易云的 id"}},
            {"startTime":1}
        ]}}""")
        assertEquals(listOf("3444452494", "3460954064"), hits.map { it.track.id })
        val a = hits[0].track
        assertEquals("rN / Frums", a.artist); assertEquals("Album", a.album); assertEquals(173000, a.durationMs)
        assertEquals("https://p1.music.126.net/x.jpg", a.cover); assertEquals(listOf("1" to "rN", "2" to "Frums"), a.artists); assertEquals("9", a.albumId)
        assertEquals(55020, hits[0].startMs); assertNull(hits[0].score)
        val b = hits[1].track
        assertEquals("Frums", b.artist); assertEquals(172000, b.durationMs); assertEquals("", b.albumId); assertNull(b.cover); assertEquals(0.8, hits[1].score)
        assertEquals("netease", Plugins.pidOf(a.id), "要能交给网易云插件播放")
        assertTrue(AudioMatch.parse("""{"code":200,"data":{"result":[]}}""").isEmpty())
        assertTrue(AudioMatch.parse("""{"code":200}""").isEmpty())
        assertTrue("风控" in assertFailsWith<SourceError> { AudioMatch.parse("""{"code":-460,"message":"风控"}""") }.message!!)
        assertFailsWith<SourceError> { AudioMatch.parse("<html>") }
    }

    @Test fun sessionIdsAreRandomUuids() {
        val ids = (0 until 200).map { AudioMatch.newSession() }
        assertTrue(ids.all { Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(it) }, ids.first())
        assertEquals(ids.size, ids.toSet().size)
    }
}
