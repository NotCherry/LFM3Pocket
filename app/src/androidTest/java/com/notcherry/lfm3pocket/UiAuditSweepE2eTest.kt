package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun statusLabel(ok: Boolean): String = if (ok) "PASS" else "FAIL"

private fun viewIdName(activity: Activity, v: View): String =
    if (v.id == View.NO_ID) {
        ""
    } else {
        runCatching { activity.resources.getResourceEntryName(v.id) }.getOrDefault("id_${v.id}")
    }

private fun isTextClipped(v: TextView, idName: String): String? {
    val layout = v.layout
    if (layout == null || v.text.isEmpty() || idName == "chat_status") return null
    val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
    val ellip = layout.getEllipsisCount(lastLine) > 0
    val availH = v.height - v.compoundPaddingTop - v.compoundPaddingBottom
    return if (ellip || layout.height > availH + 2) {
        "CLIPPED:$idName('${v.text.toString().take(24)}') ellip=$ellip h=${v.height} lh=${layout.height}"
    } else {
        null
    }
}

private fun isTouchTargetSmall(v: View, idName: String, minTouchPx: Int): String? {
    val activeButtonOrCheck = (v is Button || v is CheckBox) && v.isEnabled && v.isClickable
    val small = v.height < minTouchPx - 2 || v.width < minTouchPx - 2
    return if (activeButtonOrCheck && small) {
        "TOUCH_FLOOR:$idName(${v.width}x${v.height}px < ${minTouchPx}px)"
    } else {
        null
    }
}

private fun isOffscreenX(v: View, idName: String, screenW: Int): String? {
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    val right = loc[0] + v.width
    val offscreen = loc[0] < -4 || right > screenW + 4
    return if (v.isClickable && v.isEnabled && offscreen) {
        "OFFSCREEN_X:$idName(${loc[0]}..$right vs 0..$screenW)"
    } else {
        null
    }
}

private fun collectViewFindings(
    activity: Activity,
    v: View,
    minTouchPx: Int,
    screenW: Int,
    out: MutableList<String>,
) {
    if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return
    val idName = viewIdName(activity, v)
    if (idName == "chat_transcript") return
    if (v is TextView) isTextClipped(v, idName)?.let(out::add)
    isTouchTargetSmall(v, idName, minTouchPx)?.let(out::add)
    isOffscreenX(v, idName, screenW)?.let(out::add)
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            collectViewFindings(activity, v.getChildAt(i), minTouchPx, screenW, out)
        }
    }
}

private fun checkDoubleInsets(
    activity: Activity,
    content: View?,
    density: Float,
    out: MutableList<String>,
) {
    val decor = activity.window?.decorView
    val rootInsets = decor?.let(ViewCompat::getRootWindowInsets)
    val child = (content as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0)
    if (rootInsets == null || child == null) return
    val sysBars = rootInsets.getInsets(WindowInsetsCompat.Type.systemBars())
    val ime = rootInsets.getInsets(WindowInsetsCompat.Type.ime())
    val slop = Math.round(32f * density)
    if (sysBars.top > 0 && child.paddingTop > sysBars.top * 2 + slop) {
        out.add("DOUBLE_TOP_INSET:padTop=${child.paddingTop} sysTop=${sysBars.top}")
    }
    val expectedBottom = maxOf(sysBars.bottom, ime.bottom)
    if (sysBars.bottom > 0 && child.paddingBottom > expectedBottom + sysBars.bottom + slop) {
        out.add("DOUBLE_BOTTOM_INSET:padBottom=${child.paddingBottom} expected=$expectedBottom")
    }
}

private fun checkA11yNodeBounds(
    node: AccessibilityNodeInfo,
    resId: String,
    minTouchPx: Int,
    screenW: Int,
    out: MutableList<String>,
) {
    val rect = Rect()
    node.getBoundsInScreen(rect)
    val hasSize = rect.width() > 0 && rect.height() > 0
    val tooSmall = rect.width() < minTouchPx - 2 || rect.height() < minTouchPx - 2
    if (hasSize && tooSmall) {
        out.add("COMPOSE_TOUCH_FLOOR:$resId(${rect.width()}x${rect.height()}px < ${minTouchPx}px)")
    }
    if (rect.left < -4 || rect.right > screenW + 4) {
        out.add("COMPOSE_OFFSCREEN_X:$resId(${rect.left}..${rect.right} vs 0..$screenW)")
    }
}

private fun walkA11yNode(
    node: AccessibilityNodeInfo?,
    minTouchPx: Int,
    screenW: Int,
    out: MutableList<String>,
) {
    if (node == null || !node.isVisibleToUser) return
    val resId = node.viewIdResourceName.orEmpty().substringAfter(":id/")
    if (node.isClickable && node.isEnabled && resId.isNotEmpty()) {
        checkA11yNodeBounds(node, resId, minTouchPx, screenW, out)
    }
    for (i in 0 until node.childCount) {
        walkA11yNode(node.getChild(i), minTouchPx, screenW, out)
    }
}

private fun collectHierarchyFindings(activity: Activity): List<String> {
    val findings = ArrayList<String>()
    val dm = activity.resources.displayMetrics
    val minTouchPx = Math.round(48f * dm.density)
    activity.runOnUiThread {
        val content = activity.findViewById<View>(android.R.id.content)
        if (content != null) collectViewFindings(activity, content, minTouchPx, dm.widthPixels, findings)
        checkDoubleInsets(activity, content, dm.density, findings)
    }
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
    walkA11yNode(root, minTouchPx, dm.widthPixels, findings)
    return findings.distinct()
}

private fun settleFrames(activity: Activity, device: UiDevice, frames: Int = 3) {
    val latch = CountDownLatch(1)
    activity.runOnUiThread {
        var remaining = frames
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (--remaining <= 0) {
                    latch.countDown()
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
        Choreographer.getInstance().postFrameCallback(cb)
    }
    latch.await(2, TimeUnit.SECONDS)
    device.waitForIdle(250)
}

/**
 * Runtime UI audit sweep capturing screenshots, UI hierarchy XML dumps, layout assertions
 * (Android Views + Compose accessibility/semantics nodes), and `click_ledger.jsonl`.
 * UT-01..UT-08 tags match `docs/UI_ACCEPTANCE_MATRIX.md` verbatim.
 * Matrix selector: `-e uiAuditMatrix ci|baseline|full` (default: `ci`).
 */
@Suppress("LargeClass") // Multi-screen E2E audit sweep across full config matrix.
@RunWith(AndroidJUnit4::class)
class UiAuditSweepE2eTest {
    private lateinit var context: Context
    private lateinit var app: TestLfm3PocketApplication
    private lateinit var device: UiDevice
    private lateinit var pkg: String
    private lateinit var auditRoot: File
    private lateinit var ledgerFile: File
    private var matrixMode: String = "ci"
    private var originalFontScale: String = "1.0"
    private var originalConfig: Configuration? = null
    private val ledgerRows = ArrayList<JSONObject>()
    private val apiPrefix get() = "api${Build.VERSION.SDK_INT}"

    @Before
    fun setUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        context = inst.targetContext
        app = context.applicationContext as TestLfm3PocketApplication
        device = UiDevice.getInstance(inst)
        pkg = context.packageName
        matrixMode = (InstrumentationRegistry.getArguments().getString("uiAuditMatrix") ?: "ci")
            .trim().lowercase(Locale.ROOT)
        originalConfig = Configuration(context.resources.configuration)
        originalFontScale = shellOrEmpty("settings get system font_scale").ifEmpty { "1.0" }
        val baseDir = if (Build.VERSION.SDK_INT <= 30) {
            context.filesDir
        } else {
            context.getExternalFilesDir(null) ?: context.filesDir
        }
        auditRoot = File(baseDir, "ui_audit").apply { mkdirs() }
        ledgerFile = File(auditRoot, "click_ledger.jsonl")
        ledgerRows.clear()
        runShellSafe("wm dismiss-keyguard")
        runCatching { device.wakeUp() }
        runCatching { device.setOrientationNatural() }
    }

    @After
    fun tearDown() {
        flushLedger()
        val scale = if (originalFontScale.isBlank() || originalFontScale == "null") "1.0" else originalFontScale
        runShellSafe("settings put system font_scale $scale")
        applyLocale("en")
        setInterfaceScale(InterfaceSize.DEFAULT)
        runCatching {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        originalConfig?.let {
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(it, context.resources.displayMetrics)
            Locale.setDefault(it.locales[0])
        }
    }

    @Test
    fun runUiAuditSweep() {
        try {
            val baselineCfg = "${apiPrefix}_en_default_1.0"
            setSystemFontScale(1.0f)
            setInterfaceScale(InterfaceSize.DEFAULT)
            applyLocale("en")

            sweepHomeAndTasks(baselineCfg)
            sweepChatUnloaded(baselineCfg)
            sweepChatLifecycle(baselineCfg)
            sweepSettingsScreens(baselineCfg)
            sweepHistoryAndDialogs(baselineCfg)
            sweepToolConfirmation(baselineCfg)
            sweepCameraControls(baselineCfg)
            recordHardwarePlaceholders(baselineCfg)

            if (matrixMode == "full") {
                sweepScaledLocaleConfig("${apiPrefix}_pl_large_2.0", "pl", InterfaceSize.LARGE, 2.0f)
                sweepScaledLocaleConfig("${apiPrefix}_en_compact_1.0", "en", InterfaceSize.COMPACT, 1.0f)
                sweepImeOpenConfig("${apiPrefix}_en_ime_open")
                sweepLandscapeConfig("${apiPrefix}_en_landscape")
            } else if (matrixMode == "ci") {
                sweepScaledLocaleConfig("${apiPrefix}_pl_large_2.0", "pl", InterfaceSize.LARGE, 2.0f, coreOnly = true)
            }
        } finally {
            flushLedger()
        }
        assertTrue("Expected non-empty click_ledger.jsonl", ledgerFile.isFile && ledgerRows.isNotEmpty())
        val pass = ledgerRows.count { it.optString("status") == "PASS" }
        val fail = ledgerRows.count { it.optString("status") == "FAIL" }
        val dev = ledgerRows.count { it.optString("status") == "NEEDS_DEVICE" }
        Log.i(
            "UiAuditSweep",
            "Done matrix=$matrixMode api=${Build.VERSION.SDK_INT}: PASS=$pass FAIL=$fail NEEDS_DEVICE=$dev",
        )
    }

    private fun seedFakeModel(name: String = "AuditModel.gguf"): File {
        val file = File(context.filesDir, "ui-audit-dummy.gguf")
        TestGgufFixtures.model(file)
        val ok = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            .edit().clear()
            .putString("model", file.absolutePath)
            .putString("model_name", name)
            .putBoolean("search_enabled", false)
            .putString(AppLanguage.PREF_APP_LANGUAGE, currentLangTag())
            .putFloat("interface_scale", InterfaceSize.read(context))
            .commit()
        assertTrue("Failed to seed fake model prefs", ok)
        return file
    }

    private fun clearModelPrefsAndUnload() {
        device.waitForIdle(400)
        val rt = app.existingRuntime()
        if (rt != null && rt.handle() != 0L) {
            val done = CountDownLatch(1)
            rt.unload("audit_reset") { done.countDown() }
            done.await(5, TimeUnit.SECONDS)
        }
        val ok = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            .edit().clear()
            .putBoolean("search_enabled", false)
            .putString(AppLanguage.PREF_APP_LANGUAGE, currentLangTag())
            .putFloat("interface_scale", InterfaceSize.DEFAULT)
            .commit()
        assertTrue("Failed to clear prefs", ok)
        app.scriptedEngine().resetForTest()
        val afterRt = app.existingRuntime()
        assertTrue("Model handle leaked before unloaded check", afterRt == null || afterRt.handle() == 0L)
    }

    private fun seedHistoryConversation(title: String, userText: String, assistantText: String): String {
        val dao = HistoryDatabase.get(context).history()
        val id = "audit-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        dao.insertConversation(HistoryConversation(id = id, title = title, createdAt = now, updatedAt = now))
        dao.insertMessage(HistoryMessage("msg-u-${UUID.randomUUID()}", id, 1L, "user", userText, null, now))
        dao.insertMessage(
            HistoryMessage("msg-a-${UUID.randomUUID()}", id, 2L, "assistant", assistantText, null, now + 10, "Plan."),
        )
        return id
    }

    private fun currentLangTag(): String = AppLanguage.selectedTag(context) ?: "en"

    private fun setInterfaceScale(scale: Float) {
        context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            .edit().putFloat("interface_scale", InterfaceSize.clamp(scale)).commit()
    }

    private fun setSystemFontScale(scale: Float) {
        runShellSafe("settings put system font_scale $scale")
        SystemClock.sleep(250)
    }

    private fun applyLocale(lang: String) {
        val tag = if (lang == "pl") "pl" else "en"
        val bcp47 = if (tag == "pl") "pl-PL" else "en-US"
        context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            .edit().putString(AppLanguage.PREF_APP_LANGUAGE, tag).commit()
        val locale = Locale.forLanguageTag(bcp47)
        Locale.setDefault(locale)
        val conf = Configuration(context.resources.configuration).apply { setLocales(LocaleList(locale)) }
        @Suppress("DEPRECATION")
        context.resources.updateConfiguration(conf, context.resources.displayMetrics)
        if (Build.VERSION.SDK_INT >= 33) {
            runShellSafe("cmd locale set-app-locales $pkg --locales $bcp47")
        }
    }

    private fun capture(cfg: String, name: String): Pair<String, String> {
        device.waitForIdle(400)
        val shotFile = File(auditRoot, "screenshots/$cfg/$name.png").apply { parentFile?.mkdirs() }
        val dumpFile = File(auditRoot, "dumps/$cfg/$name.xml").apply { parentFile?.mkdirs() }
        device.takeScreenshot(shotFile)
        runCatching { device.dumpWindowHierarchy(dumpFile) }
            .onFailure {
                runCatching { dumpFile.writeText("<hierarchy error=\"dump_failed\"/>", Charsets.UTF_8) }
            }
        return "screenshots/$cfg/$name.png" to "dumps/$cfg/$name.xml"
    }

    private fun record(entry: LedgerEntry) {
        ledgerRows.add(
            JSONObject()
                .put("control_id", entry.controlId)
                .put("screen", entry.screen)
                .put("config", entry.cfg)
                .put("source", "emulator")
                .put("pre_state", entry.preState)
                .put("action", entry.action)
                .put("expected_effect", entry.expected)
                .put("observed_effect", entry.observed)
                .put("status", entry.status)
                .put("screenshot", entry.artifacts.first)
                .put("hierarchy_dump", entry.artifacts.second)
                .put("ut_ids", JSONArray(entry.utIds)),
        )
    }

    private fun flushLedger() {
        runCatching {
            auditRoot.mkdirs()
            ledgerFile.writeText(ledgerRows.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        }
    }

    private fun auditLayout(target: AuditTarget) {
        val findings = collectHierarchyFindings(target.activity)
        val id = "layout_audit_${target.shotName}"
        if (findings.isEmpty()) {
            val expected = "No clipped controls, off-screen targets, <48dp touch floors, or double insets"
            record(
                LedgerEntry(
                    id, target.screen, target.cfg, target.shotName,
                    "layout_check", expected, "OK", "PASS", target.artifacts, target.utIds,
                ),
            )
            return
        }
        for (finding in findings.take(12)) {
            record(
                LedgerEntry(
                    id, target.screen, target.cfg, target.shotName,
                    "layout_check", "No layout defects", finding, "FAIL", target.artifacts, target.utIds,
                ),
            )
        }
    }

    private fun sweepHomeAndTasks(cfg: String) {
        clearModelPrefsAndUnload()
        ActivityScenario.launch(ComposeHostActivity::class.java).use { scenario ->
            val wordmark = awaitText("Hanami")
            val setup = awaitId("home_import_model")
            val art = capture(cfg, "home_empty")
            scenario.onActivity { auditLayout(AuditTarget(it, "Home", cfg, "home_empty", art, listOf("UT-01"))) }
            val ok = wordmark != null && setup != null
            record(
                LedgerEntry(
                    "home_empty_state", "Home", cfg, "no_model", "render",
                    "Wordmark and setup strip", "w=${wordmark != null},s=${setup != null}",
                    statusLabel(ok), art, listOf("UT-01"),
                ),
            )
        }
        seedFakeModel("HanamiAudit.gguf")
        ActivityScenario.launch(ComposeHostActivity::class.java).use { scenario ->
            val ok = awaitId("open_chat") != null &&
                awaitText("HanamiAudit.gguf") != null &&
                awaitId("history_open") != null &&
                awaitId("home_settings") != null
            val art = capture(cfg, "home_loaded")
            scenario.onActivity { auditLayout(AuditTarget(it, "Home", cfg, "home_loaded", art, listOf("UT-01"))) }
            record(
                LedgerEntry(
                    "home_loaded_state", "Home", cfg, "model_saved", "render",
                    "Home controls visible", "ok=$ok", statusLabel(ok), art, listOf("UT-01"),
                ),
            )
            scrollHomeUntilVisible("home_about")?.click()
            val back = awaitText(context.getString(R.string.back_to_home), 4000)
            record(
                LedgerEntry(
                    "home_about_route", "Home", cfg, "home_loaded", "tap",
                    "Opens About with Back to home", "back=${back != null}",
                    statusLabel(back != null), capture(cfg, "home_about"), listOf("UT-01"),
                ),
            )
            back?.click()
            awaitId("open_chat")
        }
    }

    private fun sweepChatUnloaded(cfg: String) {
        clearModelPrefsAndUnload()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val emptyBtn = awaitId("chat_empty_open_settings", 8000)
            val art = capture(cfg, "chat_unloaded")
            val uts = listOf("UT-01", "UT-05")
            scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_unloaded", art, uts)) }
            record(
                LedgerEntry(
                    "chat_unloaded_state", "Chat", cfg, "no_model", "render",
                    "Shows open-settings CTA when unloaded", "visible=${emptyBtn != null}",
                    statusLabel(emptyBtn != null), art, uts,
                ),
            )
        }
    }

    private fun sweepChatLifecycle(cfg: String) {
        seedFakeModel("HanamiAudit.gguf")
        app.scriptedEngine().resetForTest()
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_FRESH_CHAT, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertNotNull("Expected chat_attach_toggle enabled", awaitEnabled("chat_attach_toggle"))
            val artIdle = capture(cfg, "chat_idle")
            val idleUts = listOf("UT-01", "UT-08")
            scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_idle", artIdle, idleUts)) }
            val stopAbsent = device.findObject(By.res(pkg, "chat_stop")) == null
            val trayAbsent = device.findObject(By.res(pkg, "chat_photo")) == null
            record(
                LedgerEntry(
                    "chat_stop_hidden_idle", "Chat", cfg, "idle", "assert_absent",
                    "chat_stop hidden idle", "absent=$stopAbsent", statusLabel(stopAbsent), artIdle, listOf("UT-08"),
                ),
            )
            record(
                LedgerEntry(
                    "chat_attach_tray_collapsed_default", "Chat", cfg, "idle", "assert_absent",
                    "Attach tray collapsed", "absent=$trayAbsent", statusLabel(trayAbsent),
                    artIdle, listOf("UT-03", "UT-05"),
                ),
            )
            checkAttachTray(scenario, cfg)
            streamAndCheckReasoning(scenario, cfg)
            checkOverflowAndNewChat(cfg)
        }
    }

    private fun checkAttachTray(scenario: ActivityScenario<MainActivity>, cfg: String) {
        awaitEnabled("chat_attach_toggle")?.click()
        val ok = awaitId("chat_photo") != null &&
            awaitId("chat_camera") != null &&
            awaitId("chat_document") != null
        val art = capture(cfg, "chat_attach_expanded")
        scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_attach_expanded", art, listOf("UT-03"))) }
        record(
            LedgerEntry(
                "chat_attach_toggle", "Chat", cfg, "collapsed", "tap",
                "Expands photo/camera/document", "ok=$ok", statusLabel(ok), art, listOf("UT-03"),
            ),
        )
        awaitEnabled("chat_attach_toggle")?.click()
        device.wait(Until.gone(By.res(pkg, "chat_photo")), 3000)
    }

    private fun streamAndCheckReasoning(scenario: ActivityScenario<MainActivity>, cfg: String) {
        val scripted = "<think>Audit plan step one\nAudit plan step two</think>Clean streamed answer"
        app.scriptedEngine().setAssistantTokenOverride(scripted)
        SettingsScrollHelper.typeIntoChat(device, pkg, "Audit prompt 1", WAIT_MS).click()
        val tx = device.wait(
            Until.findObject(By.res(pkg, "chat_transcript").textContains("Clean streamed answer")),
            WAIT_MS,
        )
        val stopBtn = awaitEnabled("chat_stop", 5000)
        val noRawThink = tx != null && !tx.text.contains("<think>")
        record(
            LedgerEntry(
                "chat_send", "Chat", cfg, "model_loaded", "tap",
                "Streams answer without raw think tags",
                "match=${tx != null},clean=$noRawThink,stop=${stopBtn != null}",
                statusLabel(noRawThink && stopBtn != null),
                capture(cfg, "chat_streaming"),
                listOf("UT-02", "UT-04", "UT-08"),
            ),
        )
        stopBtn?.click()
        val stopped = device.wait(
            Until.findObject(By.res(pkg, "chat_live_status").textContains("Response stopped")),
            WAIT_MS,
        )
        val artAfter = capture(cfg, "chat_after_send")
        val afterUts = listOf("UT-02", "UT-08")
        scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_after_send", artAfter, afterUts)) }
        record(
            LedgerEntry(
                "chat_stop", "Chat", cfg, "streaming", "tap",
                "Cancels active stream", "stopped=${stopped != null}",
                statusLabel(stopped != null), artAfter, listOf("UT-08"),
            ),
        )
        val header = awaitText(context.getString(R.string.chat_reasoning), 4000)
        header?.click()
        val body = device.wait(Until.findObject(By.textContains("Audit plan step two")), 3000)
        record(
            LedgerEntry(
                "reasoning_rail_toggle", "Chat", cfg, "collapsed", "tap",
                "Expands reasoning rail", "visible=${body != null}",
                statusLabel(body != null), capture(cfg, "chat_reasoning_expanded"), listOf("UT-04"),
            ),
        )
        header?.click()
    }

    private fun checkOverflowAndNewChat(cfg: String) {
        awaitEnabled("chat_overflow")?.click()
        val itemsOk = awaitText(context.getString(R.string.history), 3000) != null &&
            awaitText(context.getString(R.string.settings_title), 3000) != null
        record(
            LedgerEntry(
                "chat_overflow", "Chat", cfg, "ready", "tap",
                "Shows History and Settings items", "ok=$itemsOk", statusLabel(itemsOk),
                capture(cfg, "chat_overflow_menu"), listOf("UT-05", "UT-08"),
            ),
        )
        device.pressBack()
        awaitEnabled("chat_new_chat")?.click()
        val emptyTitle = context.getString(R.string.chat_empty_title)
        val resetTx = device.wait(Until.findObject(By.res(pkg, "chat_transcript").textContains(emptyTitle)), WAIT_MS)
        record(
            LedgerEntry(
                "chat_new_chat", "Chat", cfg, "has_turn", "tap",
                "Resets transcript", "reset=${resetTx != null}", statusLabel(resetTx != null),
                capture(cfg, "chat_after_new_chat"), listOf("UT-08"),
            ),
        )
    }

    private fun sweepSettingsScreens(cfg: String) {
        seedFakeModel("HanamiAudit.gguf")
        app.scriptedEngine().resetForTest()
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertNotNull("Expected Settings scroll container", awaitId("model_configuration_scroll"))
            val artList = capture(cfg, "settings_list")
            val listUts = listOf("UT-01", "UT-05")
            scenario.onActivity { auditLayout(AuditTarget(it, "Settings", cfg, "settings_list", artList, listUts)) }
            val listOk = awaitId("settings_search_input") != null &&
                awaitId("settings_group_normal") != null &&
                awaitId("settings_group_advanced") != null
            record(
                LedgerEntry(
                    "settings_list", "Settings", cfg, "settings_open", "render",
                    "Screen-based Settings list renders", "ok=$listOk", statusLabel(listOk), artList, listUts,
                ),
            )
            checkSettingsSections(scenario, cfg)
            checkSettingsDialog(scenario, cfg, R.id.settings_shortcut_add, "settings_shortcut_add", "dialog_shortcut")
            checkSettingsDialog(scenario, cfg, R.id.settings_mcp_add, "settings_mcp_add", "dialog_mcp")
            SettingsScrollHelper.scrollToViewId(scenario, device, R.id.settings_crash_log_view)
            scenario.onActivity { settleFrames(it, device) }
            val diagOk = awaitId("settings_crash_log_view", 4000) != null
            record(
                LedgerEntry(
                    "settings_crash_log_view", "Settings", cfg, "diagnostics_open", "scroll",
                    "Diagnostics crash log control visible", "ok=$diagOk", statusLabel(diagOk),
                    capture(cfg, "settings_diagnostics"), listOf("UT-05"),
                ),
            )
            SettingsScrollHelper.backToSettingsList(device, pkg, WAIT_MS)
            val backOk = awaitId("settings_search_input", 4000) != null
            record(
                LedgerEntry(
                    "settings_back", "Settings", cfg, "section_open", "tap",
                    "Returns to Settings list", "ok=$backOk", statusLabel(backOk),
                    capture(cfg, "settings_back_to_list"), listOf("UT-05"),
                ),
            )
        }
    }

    private fun checkSettingsSections(scenario: ActivityScenario<MainActivity>, cfg: String) {
        SettingsScrollHelper.scrollToViewId(scenario, device, R.id.settings_interface_large)
        scenario.onActivity { settleFrames(it, device) }
        val appearOk = awaitId("settings_interface_compact", 4000) != null &&
            awaitId("settings_interface_slider", 4000) != null
        record(
            LedgerEntry(
                "settings_appearance_controls", "Settings", cfg, "appearance_open", "scroll",
                "Interface presets and slider visible", "ok=$appearOk", statusLabel(appearOk),
                capture(cfg, "settings_appearance"), listOf("UT-01", "UT-05"),
            ),
        )
        SettingsScrollHelper.scrollToViewId(scenario, device, R.id.settings_prompt_lookup)
        scenario.onActivity { settleFrames(it, device, frames = 4) }
        val artAdv = capture(cfg, "settings_advanced")
        val advUts = listOf("UT-01", "UT-05")
        scenario.onActivity { auditLayout(AuditTarget(it, "Settings", cfg, "settings_advanced", artAdv, advUts)) }
        val advOk = awaitId("settings_reasoning_auto", 4000) != null
        record(
            LedgerEntry(
                "settings_advanced_section", "Settings", cfg, "inference_open", "scroll",
                "Inference/Advanced section committed and visible", "ok=$advOk",
                statusLabel(advOk), artAdv, listOf("UT-05"),
            ),
        )
    }

    private fun checkSettingsDialog(
        scenario: ActivityScenario<MainActivity>,
        cfg: String,
        viewId: Int,
        controlId: String,
        shotName: String,
    ) {
        SettingsScrollHelper.scrollToViewId(scenario, device, viewId)
        scenario.onActivity { settleFrames(it, device) }
        awaitEnabled(controlId, 4000)?.click()
        val cancel = awaitText(context.getString(android.R.string.cancel), 3000)
        record(
            LedgerEntry(
                controlId, "Settings", cfg, "section_open", "tap",
                "Opens Stillwater-styled dialog", "visible=${cancel != null}",
                statusLabel(cancel != null), capture(cfg, shotName), listOf("UT-05", "UT-07"),
            ),
        )
        cancel?.click()
        device.waitForIdle(200)
    }

    private fun sweepHistoryAndDialogs(cfg: String) {
        seedHistoryConversation("Audit Conversation", "What is offline FTS search?", "Offline FTS searches Room.")
        ActivityScenario.launch(HistoryActivity::class.java).use { scenario ->
            assertNotNull("Expected history_list_title", awaitId("history_list_title"))
            val artList = capture(cfg, "history_list")
            val histUts = listOf("UT-01", "UT-06")
            scenario.onActivity { auditLayout(AuditTarget(it, "History", cfg, "history_list", artList, histUts)) }
            val search = awaitId("history_search_input")
            search?.setText("Offline FTS")
            val hit = awaitId("history_search_result", 6000)
            record(
                LedgerEntry(
                    "history_search_input", "History", cfg, "populated", "type",
                    "Shows matching FTS snippet", "hit=${hit != null}", statusLabel(hit != null),
                    capture(cfg, "history_search_results"), listOf("UT-06"),
                ),
            )
            search?.setText("")
            device.waitForIdle(350)
            awaitId("history_item")?.click()
            val reader = awaitId("history_reader")
            record(
                LedgerEntry(
                    "history_item", "History", cfg, "list", "tap",
                    "Opens saved conversation reader", "reader=${reader != null}",
                    statusLabel(reader != null), capture(cfg, "history_reader"), listOf("UT-06"),
                ),
            )
            awaitId("history_back")?.click()
            awaitId("history_list_title")
            checkHistoryDeleteAll(cfg)
        }
    }

    private fun checkHistoryDeleteAll(cfg: String) {
        awaitId("history_delete_all")?.click()
        val confirm = awaitId("history_confirm_delete_all", 4000)
        record(
            LedgerEntry(
                "history_delete_all_dialog", "History", cfg, "list", "tap",
                "Opens Compose delete-all AlertDialog", "confirm=${confirm != null}",
                statusLabel(confirm != null), capture(cfg, "history_delete_all_dialog"), listOf("UT-06"),
            ),
        )
        confirm?.click()
        SystemClock.sleep(500)
        val empty = HistoryDatabase.get(context).history().conversationPreviews().isEmpty()
        record(
            LedgerEntry(
                "history_confirm_delete_all", "History", cfg, "dialog_open", "tap",
                "Deletes conversations from Room DB", "empty=$empty",
                statusLabel(empty), capture(cfg, "history_after_delete"), listOf("UT-06"),
            ),
        )
    }

    private fun sweepToolConfirmation(cfg: String) {
        val req = ToolRegistry().parse("{\"tool\":\"set_alarm\",\"arguments\":{\"hour\":7,\"minute\":30}}").request
        app.resetTools()
        val p1 = app.toolCoordinator().propose(req, ToolCoordinator.Source.MODEL_PROPOSAL)
        val p1Id = requireNotNull(p1.proposal) { "Expected alarm proposal" }.id
        val i1 = Intent(context, ToolConfirmationActivity::class.java).putExtra("proposal_id", p1Id)
        ActivityScenario.launch<ToolConfirmationActivity>(i1).use { scenario ->
            val details = awaitId("tool_details")
            val art = capture(cfg, "tool_confirm_pending")
            val uts = listOf("UT-07")
            scenario.onActivity {
                auditLayout(AuditTarget(it, "ToolConfirmation", cfg, "tool_confirm_pending", art, uts))
            }
            awaitEnabled("tool_approve")?.click()
            val statusOk = device.wait(
                Until.findObject(By.res(pkg, "tool_status").textContains("TEST_ALARM_REQUEST_OPENED")),
                WAIT_MS,
            ) != null
            val ok = details != null && statusOk && app.toolCalls() == 1
            record(
                LedgerEntry(
                    "tool_approve", "ToolConfirmation", cfg, "pending", "tap",
                    "Executes once", "ok=$ok", statusLabel(ok), capture(cfg, "tool_confirm_approved"), uts,
                ),
            )
        }
        app.resetTools()
        val p2 = app.toolCoordinator().propose(req, ToolCoordinator.Source.MODEL_PROPOSAL)
        val p2Id = requireNotNull(p2.proposal) { "Expected alarm proposal" }.id
        val i2 = Intent(context, ToolConfirmationActivity::class.java).putExtra("proposal_id", p2Id)
        ActivityScenario.launch<ToolConfirmationActivity>(i2).use {
            awaitEnabled("tool_reject")?.click()
            val declined = device.wait(
                Until.findObject(By.res(pkg, "tool_status").textContains("DECLINED")),
                WAIT_MS,
            ) != null
            val ok = declined && app.toolCalls() == 0
            record(
                LedgerEntry(
                    "tool_reject", "ToolConfirmation", cfg, "pending", "tap",
                    "Declines with zero executions", "ok=$ok", statusLabel(ok),
                    capture(cfg, "tool_confirm_rejected"), listOf("UT-07"),
                ),
            )
        }
    }

    private fun sweepCameraControls(cfg: String) {
        ActivityScenario.launch(CameraCaptureActivity::class.java).use { scenario ->
            val preview = awaitId("camera_preview", 6000)
            val captureBtn = awaitId("camera_capture", 6000)
            val cancel = awaitId("camera_cancel", 6000)
            val art = capture(cfg, "camera_controls")
            scenario.onActivity { auditLayout(AuditTarget(it, "Camera", cfg, "camera_controls", art, listOf("UT-01"))) }
            val renderOk = preview != null && captureBtn != null && cancel != null
            record(
                LedgerEntry(
                    "camera_controls_render", "Camera", cfg, "launched", "render",
                    "Preview, shutter, cancel visible", "ok=$renderOk", statusLabel(renderOk), art, listOf("UT-01"),
                ),
            )
            cancel?.click()
            val deadline = SystemClock.uptimeMillis() + 4000L
            while (scenario.state != Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(100)
            }
            val finished = scenario.state == Lifecycle.State.DESTROYED
            record(
                LedgerEntry(
                    "camera_cancel", "Camera", cfg, "launched", "tap",
                    "Finishes CameraCaptureActivity", "destroyed=$finished",
                    statusLabel(finished), art, listOf("UT-01"),
                ),
            )
        }
    }

    private fun recordHardwarePlaceholders(cfg: String) {
        val dummy = "screenshots/$cfg/camera_controls.png" to "dumps/$cfg/camera_controls.xml"
        val items = listOf(
            "camera_sensor_capture" to "Physical camera lens focus/exposure requires real device",
            "flashlight_led_toggle" to "Hardware torch LED verification requires real device",
            "mic_tts_audio_quality" to "Microphone capture & speaker TTS acoustics require real device",
        )
        for ((cid, msg) in items) {
            record(
                LedgerEntry(
                    cid, "Hardware", cfg, "emulator", "skip_hardware",
                    msg, msg, "NEEDS_DEVICE", dummy, listOf("UT-08"),
                ),
            )
        }
    }

    private fun sweepScaledLocaleConfig(
        cfg: String,
        lang: String,
        interfaceScale: Float,
        fontScale: Float,
        coreOnly: Boolean = false,
    ) {
        applyLocale(lang)
        setInterfaceScale(interfaceScale)
        setSystemFontScale(fontScale)
        seedFakeModel("HanamiAudit.gguf")
        ActivityScenario.launch(ComposeHostActivity::class.java).use { scenario ->
            awaitId("open_chat")
            val art = capture(cfg, "home")
            if (lang == "pl") {
                val plOk = awaitText("Otwórz czat", 3000) != null || awaitText("Ustawienia", 3000) != null
                record(
                    LedgerEntry(
                        "locale_pl_verified", "Home", cfg, "pl_large_2.0", "assert_text",
                        "Polish UI text rendered", "plVisible=$plOk", statusLabel(plOk), art, listOf("UT-01"),
                    ),
                )
            }
            scenario.onActivity { auditLayout(AuditTarget(it, "Home", cfg, "home", art, listOf("UT-01"))) }
        }
        val settingsIntent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
        ActivityScenario.launch<MainActivity>(settingsIntent).use { scenario ->
            awaitId("model_configuration_scroll")
            val art = capture(cfg, "settings_list")
            val uts = listOf("UT-01", "UT-05")
            scenario.onActivity { auditLayout(AuditTarget(it, "Settings", cfg, "settings_list", art, uts)) }
        }
        if (!coreOnly) {
            seedHistoryConversation("Scale Check", "Hello", "World")
            ActivityScenario.launch(HistoryActivity::class.java).use { scenario ->
                awaitId("history_list_title")
                val art = capture(cfg, "history")
                val uts = listOf("UT-01", "UT-06")
                scenario.onActivity { auditLayout(AuditTarget(it, "History", cfg, "history", art, uts)) }
            }
        }
    }

    private fun sweepImeOpenConfig(cfg: String) {
        applyLocale("en")
        setInterfaceScale(InterfaceSize.DEFAULT)
        setSystemFontScale(1.0f)
        seedFakeModel("HanamiAudit.gguf")
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_FRESH_CHAT, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertNotNull(awaitEnabled("chat_attach_toggle"))
            SettingsScrollHelper.openAttachTray(device, pkg, WAIT_MS)
            scenario.onActivity { it.setImeVisibleForTest(true) }
            SystemClock.sleep(400)
            val trayCollapsed = device.findObject(By.res(pkg, "chat_photo")) == null
            val art = capture(cfg, "chat_ime_open")
            val uts = listOf("UT-03", "UT-08")
            scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_ime_open", art, uts)) }
            record(
                LedgerEntry(
                    "chat_ime_inset_check", "Chat", cfg, "attach_expanded", "ime_open",
                    "Collapses open attach tray when IME opens", "trayGone=$trayCollapsed",
                    statusLabel(trayCollapsed), art, uts,
                ),
            )
            scenario.onActivity { it.setImeVisibleForTest(false) }
        }
    }

    private fun sweepLandscapeConfig(cfg: String) {
        applyLocale("en")
        setInterfaceScale(InterfaceSize.DEFAULT)
        setSystemFontScale(1.0f)
        seedFakeModel("HanamiAudit.gguf")
        runCatching { device.setOrientationLeft() }
        SystemClock.sleep(500)
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_FRESH_CHAT, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            val send = awaitId("chat_send")
            val art = capture(cfg, "chat_landscape")
            scenario.onActivity { auditLayout(AuditTarget(it, "Chat", cfg, "chat_landscape", art, listOf("UT-08"))) }
            record(
                LedgerEntry(
                    "chat_landscape_check", "Chat", cfg, "landscape", "rotate",
                    "Composer usable in landscape", "sendVisible=${send != null}",
                    statusLabel(send != null), art, listOf("UT-08"),
                ),
            )
        }
        runCatching {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    private fun scrollHomeUntilVisible(resourceId: String): UiObject2? {
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(10) {
            val target = device.findObject(By.res(pkg, resourceId))
            if (target != null && target.visibleBounds.height() > 0 && target.visibleBounds.bottom <= h * 17 / 20) {
                return target
            }
            device.swipe(w / 2, h * 2 / 3, w / 2, h / 4, 25)
            device.waitForIdle(400)
        }
        return device.findObject(By.res(pkg, resourceId))
    }

    private fun awaitId(id: String, timeoutMs: Long = WAIT_MS): UiObject2? =
        device.wait(Until.findObject(By.res(pkg, id)), timeoutMs)

    private fun awaitEnabled(id: String, timeoutMs: Long = WAIT_MS): UiObject2? =
        device.wait(Until.findObject(By.res(pkg, id).enabled(true)), timeoutMs)

    private fun awaitText(text: String, timeoutMs: Long = WAIT_MS): UiObject2? =
        device.wait(Until.findObject(By.text(text)), timeoutMs)

    private fun shellOrEmpty(cmd: String): String =
        runCatching { device.executeShellCommand(cmd).trim() }.getOrDefault("")

    private fun runShellSafe(cmd: String) {
        runCatching { device.executeShellCommand(cmd) }
    }

    private data class LedgerEntry(
        val controlId: String,
        val screen: String,
        val cfg: String,
        val preState: String,
        val action: String,
        val expected: String,
        val observed: String,
        val status: String,
        val artifacts: Pair<String, String>,
        val utIds: List<String>,
    )

    private data class AuditTarget(
        val activity: Activity,
        val screen: String,
        val cfg: String,
        val shotName: String,
        val artifacts: Pair<String, String>,
        val utIds: List<String>,
    )

    companion object {
        private const val WAIT_MS = 12_000L
    }
}
