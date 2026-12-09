package cc.catsuki.nekoplay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

private val askScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** 插件请求的本体弹窗（HostAsk）；一次显示队列里最早的一个 */
@Composable fun HostAskDialog() {
    val p = c
    val cur = HostAsk.queue.firstOrNull()
    var last by remember { mutableStateOf<HostAsk.Req?>(null) }
    cur?.let { last = it }
    AnimatedVisibility(cur != null, enter = fadeIn(Motion.standard()), exit = fadeOut(Motion.quick())) {
        Box(Modifier.fillMaxSize().background(Color(0x80000000)).pointerInput(Unit) { detectTapGestures { } })
    }
    AnimatedVisibility(cur != null, Modifier.fillMaxSize(), enter = fadeIn(Motion.standard()), exit = fadeOut(Motion.quick())) {
        val r = last ?: return@AnimatedVisibility
        val texts = remember(r) {
            mutableStateMapOf<String, String>().apply { r.fields.filter { it.kind != "check" }.forEach { put(it.key, it.value) } }
        }
        val checks = remember(r) { mutableStateMapOf<String, Boolean>().apply { r.fields.filter { it.kind == "check" }.forEach { put(it.key, it.on) } } }
        fun submit() {
            if (r.busy) return
            val o = JSONObject(); texts.forEach { (k, v) -> o.put(k, v) }; checks.forEach { (k, v) -> o.put(k, v) }
            askScope.launch { HostAsk.submit(r, o) }
        }
        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(horizontal = 24.dp).widthIn(max = 440.dp).fillMaxWidth().heightIn(max = 620.dp).background(p.sheet).nb(1.dp, p.k).topLine()
                .pointerInput(Unit) { detectTapGestures { } }.padding(18.dp)) {
                T("${tr("来自插件")} · ${r.from}", 12, p.s, mono = true, lines = 1)
                T(r.title.ifEmpty { tr("插件请求") }, 18, w = 800, lines = 3, modifier = Modifier.padding(top = 6.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 10.dp)) {
                    if (r.text.isNotEmpty()) T(r.text, 13, p.s, lines = 20, lh = 1.45f)
                    r.fields.forEach { f -> AskField(f, texts, checks, ::submit) }
                    r.error?.let { T(it, 12, p.bad, lines = 3, modifier = Modifier.padding(top = 10.dp)) }
                }
                Spacer(Modifier.height(16.dp))
                Row {
                    Box(Modifier.weight(1f)) { OutlineBtn(r.cancel, 44.dp) { HostAsk.cancel(r) } }
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f).press(.96f) { submit() }.height(44.dp).background(if (r.danger) p.bad else p.p), contentAlignment = Alignment.Center) {
                        T(if (r.busy) "…" else trKnown(r.ok), 15, Color.White, 700)
                    }
                }
            }
        }
    }
}

@Composable private fun AskField(f: HostAsk.Field, texts: MutableMap<String, String>, checks: MutableMap<String, Boolean>, submit: () -> Unit) {
    val p = c
    when (f.kind) {
        "check" -> Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(f.label, 14, w = 700, lines = 2)
                if (f.sub.isNotEmpty()) T(f.sub, 12, p.s, lines = 2)
            }
            NSwitch(checks[f.key] == true) { checks[f.key] = it }
        }
        "choice" -> Column(Modifier.padding(top = 6.dp)) {
            f.options.forEach { (id, label) ->
                val on = texts[f.key] == id
                Row(Modifier.fillMaxWidth().press(.98f) { texts[f.key] = id }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).nb(1.dp, p.k).background(if (on) p.p else Color.Transparent))
                    Spacer(Modifier.width(10.dp))
                    T(label, 14, if (on) p.k else p.s, if (on) 700 else 400, lines = 2)
                }
            }
        }
        else -> Column(Modifier.padding(top = 10.dp)) {
            if (f.label.isNotEmpty()) T(f.label, 13, w = 700, modifier = Modifier.padding(bottom = 6.dp))
            val v = texts[f.key] ?: ""
            Box(Modifier.fillMaxWidth().nbf(1.dp, p.k).padding(12.dp)) {
                if (v.isEmpty() && f.hint.isNotEmpty()) T(f.hint, 15, p.s)
                BasicTextField(v, { texts[f.key] = it.take(HostAsk.MAX_TEXT) }, Modifier.fillMaxWidth(), singleLine = true,
                    textStyle = TextStyle(color = p.k, fontSize = TextUnit(15f, TextUnitType.Sp), fontFamily = Typo.family), cursorBrush = SolidColor(p.p),
                    visualTransformation = if (f.kind == "password") PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }))
            }
            if (f.sub.isNotEmpty()) T(f.sub, 12, p.s, lines = 3, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
