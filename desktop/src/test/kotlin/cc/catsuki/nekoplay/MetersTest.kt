package cc.catsuki.nekoplay

import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 音频仪表：响度算法精度（EBU Tech 3341）、频谱、插件声明解析、桌面原生 tap */
class MetersTest {
    private fun sine(sr: Int, hz: Double, dbfs: Double, seconds: Double, l: Loudness) {
        val a = 10.0.pow(dbfs / 20)
        for (i in 0 until (sr * seconds).toInt()) { val v = (a * sin(2 * PI * hz * i / sr)).toFloat(); l.push(v, v) }
    }

    /** EBU Tech 3341 测试 1：立体声 1kHz 正弦 -23 dBFS → M / S / I 都是 -23.0 ±0.1 LUFS */
    @Test fun loudnessMatchesEbu3341() {
        for (sr in listOf(44100, 48000, 96000)) {
            val l = Loudness(sr)
            sine(sr, 1000.0, -23.0, 20.0, l)
            assertEquals(-23f, l.momentary(), 0.1f, "M @$sr")
            assertEquals(-23f, l.shortTerm(), 0.1f, "S @$sr")
            assertEquals(-23f, l.integrated(), 0.1f, "I @$sr")
        }
    }

    /** EBU Tech 3341 测试 3：-36 / -23 / -36 dBFS 各 10s → I = -23.0（相对门限把安静段去掉） */
    @Test fun integratedLoudnessUsesRelativeGate() {
        val l = Loudness(48000)
        sine(48000, 1000.0, -36.0, 10.0, l); sine(48000, 1000.0, -23.0, 60.0, l); sine(48000, 1000.0, -36.0, 10.0, l)
        assertEquals(-23f, l.integrated(), 0.1f)
        l.reset()
        assertTrue(l.integrated() < -100f)
    }

    @Test fun spectrumPeaksAtTheSineFrequency() = runBlocking {
        TestEnv.init()
        var n = 0L
        MeterEngine.testSource = { buf, frames, sr -> for (i in 0 until frames) { val v = (0.5 * sin(2 * PI * 1000.0 * (n + i) / sr)).toFloat(); buf[i * 2] = v; buf[i * 2 + 1] = v }; n += frames }
        try {
            MeterEngine.acquire()
            Thread.sleep(700)
            val f = assertNotNull(MeterEngine.frame)
            val peak = f.spectrum.indices.maxBy { f.spectrum[it] }
            val hz = peak.toFloat() * f.sampleRate / (f.spectrum.size * 2)
            assertEquals(1000f, hz, 15f)
            assertEquals(-6f, f.spectrum[peak], 1.5f) // 振幅 0.5 = -6 dBFS
            assertEquals(1f, f.correlation, 0.01f)    // 左右完全一样
        } finally { MeterEngine.release(); MeterEngine.testSource = null }
    }

    @Test fun meterPluginDeclarationsAreParsed() = runBlocking {
        TestEnv.init()
        val s = Plugins.importAll("""
            // @id _test_meters
            // @name Test Meters
            // @type meter
            // @version 1.0.0
            // @api 3
            nk.registerMeters({
              meters: [
                { id: 'sp', type: 'spectrum', options: { slope: 3 }, colors: { line: '#FF0000' } },
                { id: 'lu', type: 'loudness' },
                { id: 'bad', type: 'not-a-meter' },
              ],
              presets: [
                { id: 'a', title: 'A', bar: [ { meter: 'sp', w: 2 }, { stack: [ { meter: 'lu' }, { meter: 'sp' } ] } ], mobile: { strip: ['sp'] } },
                { id: 'empty', bar: [] },
              ],
            });
        """.trimIndent())
        try {
            s.start()
            assertTrue(s.isMeter)
            val specs = Meters.specs()
            assertEquals(setOf("sp", "lu"), specs.keys) // 未知类型丢掉
            assertEquals(3.0, specs.getValue("sp").options.getDouble("slope"))
            val ps = Meters.presets()
            assertEquals(listOf("_test_meters/a"), ps.map { it.key }) // 空布局丢掉
            val p = ps[0]
            assertEquals(2f, p.items[0].weight)
            assertTrue(p.items[1] is BarItem.Stack)
            assertEquals(listOf("sp"), p.stripMeters(specs))
            assertEquals("lu", p.loudnessMeter(specs)?.id)
        } finally { Plugins.delete(s.id) }
    }

    /** 桌面原生 tap：往引擎的 PCM 管道写静音，tap 能读到同样多的帧（没有原生库 / 声卡时跳过） */
    @Test fun desktopNativeTapReadsWhatTheEngineOutputs() {
        TestEnv.init()
        var pipe: String? = null
        val host = DesktopVstHost { pipe = it }
        val tap = host.tap
        if (tap.acquire() != null) return
        try {
            val p = pipe ?: return
            val w = Thread { runCatching { java.io.FileOutputStream(p).use { it.write(ByteArray(48000 * 2 * 4 / 4)) } } }.apply { isDaemon = true; start() }
            w.join(3000)
            val out = FloatArray(16384 * 2); val cursor = longArrayOf(0)
            var got = 0
            val until = System.currentTimeMillis() + 2000
            while (got == 0 && System.currentTimeMillis() < until) { got = tap.read(out, 16384, cursor); Thread.sleep(50) }
            println("native tap: $got frames")
            assertTrue(got > 0, "tap 没读到帧")
            assertTrue((0 until got * 2).all { abs(out[it]) < 1e-6f })
            assertEquals(48000, tap.sampleRate)
        } finally { tap.release() }
    }
}
