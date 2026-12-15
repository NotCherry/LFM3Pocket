package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import java.util.function.Consumer
import java.util.function.IntSupplier
import java.util.function.Supplier
import kotlin.math.max

/** Settings scroll section for keep-loaded, idle unload, lock preview, and loopback. */
@Suppress("UnusedParameter")
class BackgroundSettingsSection(
    private val host: MainActivitySettingsHost,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val preferences: Supplier<RuntimePreferences>,
        @JvmField val apply: BackgroundApply,
        @JvmField val loopbackToken: Supplier<String>,
        @JvmField val loopbackPort: IntSupplier,
        @JvmField val chatStatus: Consumer<CharSequence>,
    )

    fun interface BackgroundApply {
        fun apply(keepLoaded: Boolean, idleMinutes: Int, lockPreview: Boolean, loopback: Boolean)
    }

    private var bindingBackground = false
    private var keepLoadedBox: CheckBox? = null
    private var idleOffButton: Button? = null
    private var idle15Button: Button? = null
    private var idle60Button: Button? = null
    private var lockPreviewBox: CheckBox? = null
    private var loopbackBox: CheckBox? = null

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val card = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.background_heading),
        )

        val keepLoaded = CheckBox(host.settingsActivity())
        keepLoadedBox = keepLoaded
        keepLoaded.id = R.id.settings_keep_loaded
        keepLoaded.setText(R.string.keep_model_loaded)
        StillwaterUi.styleCheck(keepLoaded)
        keepLoaded.setOnCheckedChangeListener { _, _ -> saveBackgroundSettings() }
        card.addView(keepLoaded)

        val idleTitle = host.label(host.getString(R.string.unload_after_idle), 16, ink)
        idleTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        idleTitle.setPadding(0, host.dp(12), 0, host.dp(4))
        card.addView(idleTitle)

        idleOffButton = idleChoice(host.getString(R.string.idle_off), 0, R.id.settings_idle_off)
        idle15Button = idleChoice(host.getString(R.string.idle_15), 15, R.id.settings_idle_15)
        idle60Button = idleChoice(host.getString(R.string.idle_60), 60, R.id.settings_idle_60)
        val idleRow = StillwaterReadable.addFlexibleButtonRow(
            card,
            host.settingsActivity(),
            48,
            idleOffButton,
            idle15Button,
            idle60Button,
        )
        idleRow.id = R.id.settings_idle_unload

        StillwaterUi.settingsDivider(card)

        val lockPreview = CheckBox(host.settingsActivity())
        lockPreviewBox = lockPreview
        lockPreview.id = R.id.settings_lock_preview
        lockPreview.setText(R.string.lock_screen_preview)
        StillwaterUi.styleCheck(lockPreview)
        lockPreview.setOnCheckedChangeListener { _, _ -> saveBackgroundSettings() }
        card.addView(lockPreview)

        val loopback = CheckBox(host.settingsActivity())
        loopbackBox = loopback
        loopback.id = R.id.settings_loopback
        loopback.setText(R.string.loopback_prompts)
        StillwaterUi.styleCheck(loopback)
        loopback.setOnCheckedChangeListener { _, _ -> saveBackgroundSettings() }
        card.addView(loopback)

        val loopbackTokenButton = host.button(host.getString(R.string.loopback_show_token))
        loopbackTokenButton.id = R.id.settings_loopback_token
        StillwaterUi.outlined(loopbackTokenButton)
        loopbackTokenButton.setOnClickListener { showLoopbackToken() }
        StillwaterReadable.addFlexibleFullWidth(card, loopbackTokenButton, 48)
    }

    fun syncControls() {
        val keepLoaded = keepLoadedBox ?: return
        val prefs = deps.preferences.get()
        bindingBackground = true
        keepLoaded.isChecked = prefs.keepLoaded()
        lockPreviewBox?.isChecked = prefs.lockPreview()
        loopbackBox?.isChecked = prefs.loopbackEnabled()
        paintIdle(prefs.idleMinutes())
        bindingBackground = false
    }

    private fun saveBackgroundSettings() {
        val keepLoaded = keepLoadedBox ?: return
        if (bindingBackground) return
        val idle = when {
            idle15Button?.isSelected == true -> 15
            idle60Button?.isSelected == true -> 60
            else -> 0
        }
        deps.apply.apply(
            keepLoaded.isChecked,
            idle,
            lockPreviewBox?.isChecked == true,
            loopbackBox?.isChecked == true,
        )
        paintIdle(idle)
    }

    private fun showLoopbackToken() {
        val token = deps.loopbackToken.get()
        val port = deps.loopbackPort.asInt
        val message = host.getString(R.string.loopback_token_message, port, token)
        val context = host.settingsActivity()
        val dialogBody = LinearLayout(context)
        dialogBody.orientation = LinearLayout.VERTICAL
        dialogBody.setPadding(host.dp(20), host.dp(12), host.dp(20), host.dp(4))
        val codeView = host.label(message, 12, StillwaterUi.INK)
        codeView.typeface = StillwaterUi.mono(context)
        codeView.setTextIsSelectable(true)
        val codeBg = GradientDrawable()
        codeBg.setColor(StillwaterUi.CODE_BG)
        codeBg.cornerRadius = 2f * context.resources.displayMetrics.density
        codeBg.setStroke(max(1, host.dp(1)), StillwaterUi.LINE)
        codeView.background = codeBg
        codeView.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10))
        dialogBody.addView(codeView)

        StillwaterUi.showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.loopback_token_title)
                .setView(dialogBody)
                .setPositiveButton(R.string.copy) { _, _ ->
                    val clipboard =
                        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText("Hanami loopback token", token),
                        )
                        deps.chatStatus.accept(host.getString(R.string.loopback_token_copied))
                    }
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun idleChoice(label: String, minutes: Int, id: Int): Button {
        val choice = host.button(label)
        choice.id = id
        StillwaterUi.outlined(choice)
        choice.setOnClickListener {
            idleOffButton?.isSelected = minutes == 0
            idle15Button?.isSelected = minutes == 15
            idle60Button?.isSelected = minutes == 60
            saveBackgroundSettings()
        }
        return choice
    }

    private fun paintIdle(minutes: Int) {
        StillwaterUi.segmented(idleOffButton, minutes == 0)
        StillwaterUi.segmented(idle15Button, minutes == 15)
        StillwaterUi.segmented(idle60Button, minutes == 60)
    }
}
