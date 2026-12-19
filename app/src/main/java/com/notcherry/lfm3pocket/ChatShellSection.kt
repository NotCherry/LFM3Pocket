package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.util.Locale
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import kotlin.math.max

/** Primary chat viewport: top bar, status line, ChatPanel, and media controls. */
// Mechanical conversion (ADR 0070): view tree, ids, and literals preserved as-is.
@Suppress("TooManyFunctions", "LongMethod")
internal class ChatShellSection(
    private val ui: SettingsUiFactory,
    private val deps: Deps,
) {
    // Mechanical conversion: dependency bundle keeps the Java constructor shape.
    @Suppress("LongParameterList")
    class ChatPanelDeps(
        val send: Consumer<String>,
        val stopActiveWork: Runnable,
        val onNewChat: Runnable,
        val onRetryTurn: Consumer<String>,
        val requestCompact: Runnable,
        openAttachment: Consumer<ChatSnapshot.AttachmentRef>?,
        clearActiveDocuments: Runnable?,
        clearActiveImages: Runnable?,
        onRecipe: Consumer<StarterRecipe>? = null,
        onRecipeRepair: Consumer<RecipeRepair>? = null,
    ) {
        val openAttachment: Consumer<ChatSnapshot.AttachmentRef> = openAttachment ?: Consumer {}
        val clearActiveDocuments: Runnable = clearActiveDocuments ?: Runnable {}
        val clearActiveImages: Runnable = clearActiveImages ?: Runnable {}
        val onRecipe: Consumer<StarterRecipe> = onRecipe ?: Consumer {}
        val onRecipeRepair: Consumer<RecipeRepair> = onRecipeRepair ?: Consumer {}

        constructor(
            send: Consumer<String>,
            stopActiveWork: Runnable,
            onNewChat: Runnable,
            onRetryTurn: Consumer<String>,
            requestCompact: Runnable,
        ) : this(
            send,
            stopActiveWork,
            onNewChat,
            onRetryTurn,
            requestCompact,
            Consumer {},
            Runnable {},
            Runnable {},
        )
    }

    // Mechanical conversion: dependency bundle keeps the Java constructor shape.
    @Suppress("LongParameterList")
    class Deps(
        val historyTitle: Supplier<String>,
        val searchEnabled: BooleanSupplier,
        val requestNewChat: Runnable,
        val openSettings: Runnable,
        val showSearchSettings: Runnable,
        openModelSwitcher: Runnable?,
        val chatPanel: ChatPanelDeps,
    ) {
        val openModelSwitcher: Runnable = openModelSwitcher ?: Runnable {}

        constructor(
            historyTitle: Supplier<String>,
            searchEnabled: BooleanSupplier,
            requestNewChat: Runnable,
            openSettings: Runnable,
            showSearchSettings: Runnable,
            chatPanel: ChatPanelDeps,
        ) : this(
            historyTitle,
            searchEnabled,
            requestNewChat,
            openSettings,
            showSearchSettings,
            Runnable {},
            chatPanel,
        )
    }

    private var topBarView: View? = null
    private var topDividerView: View? = null
    private var brandTitle: TextView? = null
    private var modePill: TextView? = null
    private var status: TextView? = null
    private var chatShellView: View? = null
    private var mediaHostView: View? = null
    private var attachTrayView: View? = null
    private var chatPanelView: ChatPanel? = null
    private var attachToggleButton: Button? = null
    private var photoButtonView: Button? = null
    private var cameraButtonView: Button? = null
    private var documentButtonView: Button? = null
    private var recordButtonView: Button? = null
    private var speakButtonView: Button? = null
    private var attachTrayExpanded = false
    private var lastHasSpokenTarget = false

    fun mountChrome(
        root: LinearLayout,
        ink: Int,
        inkMuted: Int,
        accent: Int,
    ) {
        val minTouch = InterfaceSize.minTouchPx(ui.settingsActivity())

        val topBar = LinearLayout(ui.settingsActivity())
        topBar.orientation = LinearLayout.HORIZONTAL
        topBar.gravity = Gravity.CENTER_VERTICAL
        topBar.setPadding(0, ui.dp(6), 0, ui.dp(8))

        val titles = LinearLayout(ui.settingsActivity())
        titles.orientation = LinearLayout.VERTICAL
        val brand = ui.label(deps.historyTitle.get(), 20, ink)
        brandTitle = brand
        brand.typeface = StillwaterUi.serif(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(brand)
        titles.addView(brand)

        // Subtle search indicator only when web search is active (avoids duplicating composer mode line).
        val pill = ui.label(ui.getString(R.string.mode_web_search_short), 12, accent)
        modePill = pill
        pill.typeface = StillwaterUi.sansMedium(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(pill)
        pill.visibility = if (deps.searchEnabled.asBoolean) View.VISIBLE else View.GONE
        titles.addView(pill)

        val titlesParams = LinearLayout.LayoutParams(0, -2, 1f)
        titlesParams.rightMargin = ui.dp(8)
        topBar.addView(titles, titlesParams)

        val newChat = ui.button(ui.getString(R.string.new_chat))
        newChat.id = R.id.chat_new_chat
        StillwaterUi.accentOutlined(newChat)
        StillwaterReadable.setTextSizeSp(newChat, 13.5f)
        newChat.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
        newChat.setOnClickListener { deps.requestNewChat.run() }
        newChat.minWidth = minTouch
        newChat.minimumWidth = minTouch
        newChat.minHeight = minTouch
        newChat.minimumHeight = minTouch
        StillwaterReadable.prepareWrappingControl(newChat, minTouch)
        val newChatParams = LinearLayout.LayoutParams(-2, -2)
        newChatParams.rightMargin = ui.dp(6)
        topBar.addView(newChat, newChatParams)

        val overflow = ui.button("⋮")
        overflow.id = R.id.chat_overflow
        overflow.contentDescription = ui.getString(R.string.chat_more_options)
        StillwaterReadable.setTextSizeSp(overflow, 20f)
        overflow.gravity = Gravity.CENTER
        overflow.setPadding(0, 0, 0, 0)
        StillwaterUi.outlined(overflow)
        overflow.setOnClickListener { view ->
            val menuContext = ContextThemeWrapper(ui.settingsActivity(), R.style.Theme_Stillwater)
            val menu = PopupMenu(menuContext, view)
            menu.menu.add(0, 4, 0, ui.getString(R.string.switch_model_menu))
            menu.menu.add(0, 1, 1, ui.getString(R.string.history))
            menu.menu.add(0, 2, 2, ui.getString(R.string.web_search_menu))
            menu.menu.add(0, 3, 3, ui.getString(R.string.settings_title))
            menu.setOnMenuItemClickListener { item ->
                if (item.itemId == 4) {
                    deps.openModelSwitcher.run()
                } else if (item.itemId == 1) {
                    ui.settingsActivity().startActivity(
                        Intent(ui.settingsActivity(), HistoryActivity::class.java),
                    )
                } else if (item.itemId == 2) {
                    deps.showSearchSettings.run()
                } else if (item.itemId == 3) {
                    deps.openSettings.run()
                }
                true
            }
            menu.show()
        }
        overflow.minWidth = minTouch
        overflow.minimumWidth = minTouch
        overflow.minHeight = minTouch
        overflow.minimumHeight = minTouch
        topBar.addView(overflow, LinearLayout.LayoutParams(minTouch, minTouch))

        topBarView = topBar
        root.addView(topBar)

        val topDivider = View(ui.settingsActivity())
        topDividerView = topDivider
        topDivider.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        root.addView(topDivider, LinearLayout.LayoutParams(-1, max(1, ui.dp(1))))

        val statusView = ui.label(ui.getString(R.string.starting), 13, inkMuted)
        status = statusView
        statusView.id = R.id.chat_status
        statusView.setPadding(0, ui.dp(4), 0, ui.dp(4))
        statusView.maxLines = 2
        statusView.ellipsize = TextUtils.TruncateAt.END
        statusView.setOnClickListener {
            val full: CharSequence? = statusView.text
            if (full == null || full.length < 60) return@setOnClickListener
            StillwaterUi.showDialog(
                AlertDialog
                    .Builder(ui.settingsActivity())
                    .setTitle(R.string.status_details_title)
                    .setMessage(full)
                    .setPositiveButton(android.R.string.ok, null),
            )
        }
        root.addView(statusView)
    }

    fun mountViewport(
        root: LinearLayout,
        surface: Int,
    ) {
        // Measure EXACTLY at the offered height so LinearLayout weight
        // distribution runs: ChatPanel (weight 1) takes the remainder after
        // the media host. Under AT_MOST, LinearLayout measures the weighted
        // ChatPanel at intrinsic height first and starves the media rail
        // (attach_toggle clipped, voice_record collapsed to 1px when the
        // tray opened at fontScale 2.0 on 320x640; deep E2E, #560).
        val chatRoot =
            object : LinearLayout(ui.settingsActivity()) {
                override fun onMeasure(
                    widthMeasureSpec: Int,
                    heightMeasureSpec: Int,
                ) {
                    val heightSize = MeasureSpec.getSize(heightMeasureSpec)
                    if (heightSize > 0 &&
                        MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                        childCount == 2
                    ) {
                        // Media host first: it is wrap-content chrome that must
                        // never clip; ChatPanel gets exactly the remainder.
                        val panel = getChildAt(0)
                        val media = getChildAt(1)
                        media.measure(
                            widthMeasureSpec,
                            MeasureSpec.makeMeasureSpec(heightSize, MeasureSpec.AT_MOST),
                        )
                        val panelParams = panel.layoutParams as LayoutParams
                        val previousHeight = panelParams.height
                        panelParams.height =
                            maxOf(0, heightSize - media.measuredHeight)
                        super.onMeasure(
                            widthMeasureSpec,
                            MeasureSpec.makeMeasureSpec(heightSize, MeasureSpec.EXACTLY),
                        )
                        panelParams.height = previousHeight
                    } else {
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }
            }
        chatRoot.orientation = LinearLayout.VERTICAL
        val panel = deps.chatPanel
        val chatPanel =
            ChatPanel(
                ui.settingsActivity(),
                panel.send,
                panel.stopActiveWork,
                panel.onNewChat,
                panel.onRetryTurn,
                panel.requestCompact,
                deps.openSettings,
                panel.openAttachment,
                panel.clearActiveDocuments,
                panel.clearActiveImages,
                panel.onRecipe,
                panel.onRecipeRepair,
            )
        chatPanelView = chatPanel
        chatRoot.addView(chatPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        val mediaHost = LinearLayout(ui.settingsActivity())
        mediaHost.orientation = LinearLayout.VERTICAL
        mediaHost.setBackgroundColor(surface)
        mediaHost.setPadding(0, ui.dp(4), 0, ui.dp(2))

        // Collapsible attachment tray (Photo, Camera, Document) stays hidden at rest so the
        // primary chat viewport is not bombarded with 5 permanent buttons.
        val attachTray = LinearLayout(ui.settingsActivity())
        attachTray.id = R.id.chat_attach_tray
        attachTray.orientation = LinearLayout.VERTICAL
        attachTray.setPadding(0, 0, 0, ui.dp(4))
        attachTray.visibility = View.GONE
        val photo = mediaButton(ui.getString(R.string.photo), R.drawable.ic_still_photo, false)
        photoButtonView = photo
        photo.id = R.id.chat_photo
        val camera = mediaButton(ui.getString(R.string.camera), R.drawable.ic_still_camera, false)
        cameraButtonView = camera
        camera.id = R.id.chat_camera
        val document =
            mediaButton(
                ui.getString(R.string.attach_document),
                R.drawable.ic_still_document,
                false,
            )
        documentButtonView = document
        document.id = R.id.chat_document
        document.contentDescription = ui.getString(R.string.attach_document_talkback)
        if (StillwaterReadable.shouldStack(ui.settingsActivity())) {
            StillwaterReadable.addScrollableButtonRail(
                attachTray,
                ui.settingsActivity(),
                48,
                false,
                photo,
                camera,
                document,
            )
        } else {
            StillwaterReadable.addFlexibleButtonRow(
                attachTray,
                ui.settingsActivity(),
                48,
                floatArrayOf(1f, 1f, 1.15f),
                photo,
                camera,
                document,
            )
        }
        attachTrayView = attachTray
        mediaHost.addView(attachTray, LinearLayout.LayoutParams(-1, -2))

        // Quiet single-row utility strip: Attach (+) + Voice input (+ contextual Speak reply).
        val attachToggle =
            mediaButton(
                ui.getString(R.string.attach_media),
                R.drawable.ic_still_attach,
                true,
            )
        attachToggleButton = attachToggle
        attachToggle.id = R.id.chat_attach_toggle
        syncAttachToggleAccessibility(false)
        attachToggle.setOnClickListener { setAttachTrayExpanded(!attachTrayExpanded) }
        ViewCompat.setAccessibilityDelegate(
            attachToggle,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(
                        if (attachTrayExpanded) {
                            AccessibilityNodeInfoCompat.ACTION_COLLAPSE
                        } else {
                            AccessibilityNodeInfoCompat.ACTION_EXPAND
                        },
                    )
                }

                override fun performAccessibilityAction(
                    host: View,
                    action: Int,
                    args: Bundle?,
                ): Boolean {
                    if (action == AccessibilityNodeInfoCompat.ACTION_EXPAND &&
                        !attachTrayExpanded
                    ) {
                        setAttachTrayExpanded(true)
                        return true
                    }
                    if (action == AccessibilityNodeInfoCompat.ACTION_COLLAPSE &&
                        attachTrayExpanded
                    ) {
                        setAttachTrayExpanded(false)
                        return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            },
        )
        val record = mediaButton(ui.getString(R.string.voice_input), R.drawable.ic_still_mic, true)
        recordButtonView = record
        record.id = R.id.voice_record
        val speak = mediaButton(ui.getString(R.string.speak_reply), R.drawable.ic_still_speak, true)
        speakButtonView = speak
        speak.id = R.id.voice_speak
        speak.visibility = View.GONE
        if (StillwaterReadable.shouldStack(ui.settingsActivity())) {
            StillwaterReadable.addScrollableButtonRail(
                mediaHost,
                ui.settingsActivity(),
                48,
                false,
                attachToggle,
                record,
                speak,
            )
        } else {
            StillwaterReadable.addFlexibleButtonRow(
                mediaHost,
                ui.settingsActivity(),
                48,
                floatArrayOf(0.85f, 1f, 1f),
                attachToggle,
                record,
                speak,
            )
        }
        mediaHostView = mediaHost
        chatRoot.addView(mediaHost)
        chatShellView = chatRoot
        root.addView(chatRoot, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    fun setAttachTrayExpanded(expanded: Boolean) {
        attachTrayExpanded = expanded
        attachTrayView?.visibility = if (expanded) View.VISIBLE else View.GONE
        val toggle = attachToggleButton
        if (toggle != null) {
            toggle.text =
                ui.getString(
                    if (expanded) R.string.attach_media_hide else R.string.attach_media,
                )
            StillwaterUi.quietPill(toggle, expanded)
            StillwaterReadable.setTextSizeSp(toggle, 13.5f)
            StillwaterUi.tintStatefulIcon(toggle)
            syncAttachToggleAccessibility(expanded)
        }
    }

    private fun syncAttachToggleAccessibility(expanded: Boolean) {
        val toggle = attachToggleButton ?: return
        toggle.contentDescription =
            ui.getString(
                if (expanded) R.string.attach_media_hide_cd else R.string.attach_media_cd,
            )
        ViewCompat.setStateDescription(
            toggle,
            ui.getString(
                if (expanded) {
                    R.string.attach_media_state_expanded
                } else {
                    R.string.attach_media_state_collapsed
                },
            ),
        )
    }

    fun collapseAttachTray() {
        if (attachTrayExpanded) {
            setAttachTrayExpanded(false)
        }
    }

    fun paintQuietDockControls(
        busy: Boolean,
        hasSpokenTarget: Boolean,
    ) {
        lastHasSpokenTarget = hasSpokenTarget
        attachToggleButton?.isEnabled = !busy
        applySpeakButtonVisibility()
    }

    private fun applySpeakButtonVisibility() {
        val speak = speakButtonView ?: return
        speak.visibility = if (lastHasSpokenTarget) View.VISIBLE else View.GONE
    }

    /**
     * Non-chat notices only (model load, import, voice, settings feedback),
     * already localized by their producers. Chat turn status renders exactly
     * once, localized, in ChatLiveStatus above the composer
     * (docs/design-standards.md: status once, one line, app language) — it
     * must never be mirrored here in its English wire form.
     */
    fun setChatStatus(message: CharSequence?) {
        val statusView = status ?: return
        val cleaned = cleanStatusMessage(message)
        statusView.text = cleaned
        statusView.setTextColor(statusColorFor(cleaned))
        statusView.visibility = if (cleaned.isEmpty()) View.GONE else View.VISIBLE
    }

    /** A chat status update supersedes any stale shell notice: one status line total. */
    fun clearChatStatusForTurn() {
        val statusView = status ?: return
        statusView.text = ""
        statusView.visibility = View.GONE
    }

    private fun cleanStatusMessage(message: CharSequence?): CharSequence {
        if (message == null) return ""
        val raw = message.toString()
        return raw
            .replace("java.io.IOException: ", "")
            .replace("java.lang.IllegalArgumentException: ", "")
            .replace("java.lang.RuntimeException: ", "")
    }

    private fun statusColorFor(message: CharSequence?): Int {
        if (message == null || message.isEmpty()) return StillwaterUi.MUTED
        val lower = message.toString().lowercase(Locale.ROOT)
        if (lower.startsWith("model error") ||
            lower.startsWith("import failed") ||
            lower.contains("failed") ||
            lower.contains("could not") ||
            lower.contains("must be") ||
            lower.contains("exceeds") ||
            lower.contains("not enough storage") ||
            lower.contains("błąd") ||
            lower.contains("nie udało")
        ) {
            return StillwaterUi.DANGER
        }
        return StillwaterUi.MUTED
    }

    fun chatStatusText(): CharSequence? = status?.text ?: ""

    fun paintModePill(searchEnabled: Boolean) {
        val pill = modePill ?: return
        pill.text = ui.getString(R.string.mode_web_search_short)
        pill.visibility = if (searchEnabled) View.VISIBLE else View.GONE
    }

    fun setBrandTitle(title: CharSequence?) {
        brandTitle?.text = title
    }

    fun hideChatUiWhenSettingsOpen(settingsOpen: Boolean) {
        topBarView?.visibility = if (settingsOpen) View.GONE else View.VISIBLE
        topDividerView?.visibility = if (settingsOpen) View.GONE else View.VISIBLE
        chatShellView?.visibility = if (settingsOpen) View.GONE else View.VISIBLE
        // The shell status line lives outside chatShellView, so it used to leak
        // chat status ("Conversation restored.") above Settings. Notices are
        // transient: clear on every toggle; a notice set while Settings is
        // open still shows until the user leaves Settings.
        clearChatStatusForTurn()
    }

    fun setImeVisible(imeVisible: Boolean) {
        if (imeVisible) {
            collapseAttachTray()
        }
        mediaHostView?.visibility = if (imeVisible) View.GONE else View.VISIBLE
    }

    fun chatPanel(): ChatPanel? = chatPanelView

    fun chatShell(): View? = chatShellView

    fun photoButton(): Button? = photoButtonView

    fun cameraButton(): Button? = cameraButtonView

    fun documentButton(): Button? = documentButtonView

    fun recordButton(): Button? = recordButtonView

    fun speakButton(): Button? = speakButtonView

    private fun mediaButton(
        title: String,
        icon: Int,
        quietStyle: Boolean,
    ): Button {
        val button = ui.button(title)
        if (quietStyle) {
            StillwaterUi.quietPill(button, false)
        } else {
            StillwaterUi.outlined(button)
        }
        StillwaterReadable.setTextSizeSp(button, 13.5f)
        button.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        // Vertical padding stays small: the 48dp minHeight floor below is the
        // touch target, and at fontScale 2.0 the text alone needs most of it.
        // dp(10) top/bottom double-counted that floor and clipped the label
        // in the scrollable rail on a 320x640 viewport (deep E2E, #560).
        button.setPadding(ui.dp(12), ui.dp(4), ui.dp(10), ui.dp(4))
        button.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        button.compoundDrawablePadding = ui.dp(8)
        StillwaterUi.tintStatefulIcon(button)
        val floor = max(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        button.minimumHeight = floor
        StillwaterReadable.prepareWrappingControl(button, floor)
        return button
    }
}
