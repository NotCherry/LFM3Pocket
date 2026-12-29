@file:Suppress(
    "LongParameterList",
    "LongMethod",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "UnusedParameter",
) // mechanical conversion, pre-existing complexity

package com.notcherry.lfm3pocket

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.EnumMap
import java.util.concurrent.ExecutorService
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier

/** Settings scroll section for Web Search provider selection, credentials/endpoint, live test probe, and toggle. */
class SearchSettingsSection(
    private val host: MainActivitySettingsHost,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val config: Supplier<SearchConfig?>?,
        @JvmField val savedApiKeyFor: Function<SearchProvider, String?>?,
        @JvmField val persist: Consumer<SearchConfig>,
        @JvmField val setChatIdleMode: Consumer<Boolean>,
        @JvmField val updateControls: Runnable,
        @JvmField val activityBusy: BooleanSupplier,
        @JvmField val openSearchSettings: Runnable,
        @JvmField val chatStatus: Consumer<CharSequence>,
        @JvmField val ioWorker: ExecutorService,
        @JvmField val runOnUiThread: Consumer<Runnable>,
    )

    private val providerButtons: MutableMap<SearchProvider, Button> =
        EnumMap<SearchProvider, Button>(SearchProvider::class.java)
    private val draftApiKeys: MutableMap<SearchProvider, String> =
        EnumMap<SearchProvider, String>(SearchProvider::class.java)
    private var selectedProvider: SearchProvider = SearchProvider.SEARXNG
    private var providerHelp: TextView? = null
    private var searchEndpointField: EditText? = null
    private var searchApiKeyField: EditText? = null
    private var searchEnabledBox: CheckBox? = null
    private var testButton: Button? = null
    private var testStatus: TextView? = null
    private var bindingFields: Boolean = false
    private var testing: Boolean = false
    private val saveHandler = Handler(Looper.getMainLooper())
    private val pendingSave = Runnable { saveInline() }

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val initial = currentConfig()
        selectedProvider = initial.provider

        val card = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.search_heading),
        )

        val searxBtn = providerChoice(
            SearchProvider.SEARXNG, R.string.search_provider_searxng,
            R.id.search_provider_searxng,
        )
        val wikiBtn = providerChoice(
            SearchProvider.WIKIPEDIA, R.string.search_provider_wikipedia,
            R.id.search_provider_wikipedia,
        )
        StillwaterReadable.addFlexibleButtonRow(card, host.settingsActivity(), 44, searxBtn, wikiBtn)

        val braveBtn = providerChoice(
            SearchProvider.BRAVE, R.string.search_provider_brave,
            R.id.search_provider_brave,
        )
        val tavilyBtn = providerChoice(
            SearchProvider.TAVILY, R.string.search_provider_tavily,
            R.id.search_provider_tavily,
        )
        StillwaterReadable.addFlexibleButtonRow(card, host.settingsActivity(), 44, braveBtn, tavilyBtn)

        val help = host.label(helpTextFor(selectedProvider), 13, inkMuted)
        providerHelp = help
        help.setPadding(0, host.dp(8), 0, host.dp(10))
        StillwaterReadable.prepareWrappingLabel(help)
        card.addView(help)

        val endpointField = EditText(host.settingsActivity())
        searchEndpointField = endpointField
        endpointField.setId(R.id.search_endpoint)
        endpointField.setSingleLine(true)
        endpointField.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        endpointField.setHint("https://your-searxng.example.org/search")
        StillwaterReadable.setTextSizeSp(endpointField, 14.5f)
        endpointField.setTypeface(StillwaterUi.mono(host.settingsActivity()))
        StillwaterUi.styleBoxedInput(endpointField)
        endpointField.setMinimumHeight(
            maxOf(host.dp(48), InterfaceSize.minTouchPx(host.settingsActivity())),
        )
        endpointField.setHintTextColor(StillwaterUi.DISABLED)
        endpointField.setText(initial.endpoint)
        card.addView(endpointField, LinearLayout.LayoutParams(-1, -2))

        val apiKeyField = EditText(host.settingsActivity())
        searchApiKeyField = apiKeyField
        apiKeyField.setId(R.id.search_api_key)
        apiKeyField.setSingleLine(true)
        apiKeyField.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        StillwaterReadable.setTextSizeSp(apiKeyField, 14.5f)
        apiKeyField.setTypeface(StillwaterUi.mono(host.settingsActivity()))
        StillwaterUi.styleBoxedInput(apiKeyField)
        apiKeyField.setMinimumHeight(
            maxOf(host.dp(48), InterfaceSize.minTouchPx(host.settingsActivity())),
        )
        apiKeyField.setHintTextColor(StillwaterUi.DISABLED)
        apiKeyField.setText(initial.apiKey)
        val keyParams = LinearLayout.LayoutParams(-1, -2)
        keyParams.topMargin = host.dp(8)
        card.addView(apiKeyField, keyParams)

        val enabledBox = CheckBox(host.settingsActivity())
        searchEnabledBox = enabledBox
        enabledBox.setId(R.id.search_enabled)
        enabledBox.setText(R.string.use_web_search)
        StillwaterUi.styleCheck(enabledBox)
        enabledBox.setChecked(initial.enabled)
        enabledBox.setOnCheckedChangeListener { _, checked ->
            if (!bindingFields) {
                applyCheckboxToggle(checked)
            }
        }
        val checkParams = LinearLayout.LayoutParams(-1, -2)
        checkParams.topMargin = host.dp(10)
        card.addView(enabledBox, checkParams)

        // Batch 5: endpoint/key edits save instantly (debounced), with the
        // confirmation in this card. No sticky "Save search" bar.
        val instantSaveWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (bindingFields) return
                saveHandler.removeCallbacks(pendingSave)
                saveHandler.postDelayed(pendingSave, INSTANT_SAVE_DELAY_MS)
            }
        }
        endpointField.addTextChangedListener(instantSaveWatcher)
        apiKeyField.addTextChangedListener(instantSaveWatcher)

        val testBtn = host.button(host.getString(R.string.search_test_button))
        testButton = testBtn
        testBtn.setId(R.id.search_test)
        StillwaterUi.outlined(testBtn)
        testBtn.setOnClickListener { runEndpointTest() }
        StillwaterReadable.addFlexibleFullWidth(card, testBtn, 48)

        val status = host.label("", 13, inkMuted)
        testStatus = status
        status.setId(R.id.search_test_status)
        status.setPadding(0, host.dp(6), 0, 0)
        StillwaterReadable.prepareWrappingLabel(status)
        card.addView(status)

        paintProviderUi()
        paintWebSearchControl(deps.activityBusy.getAsBoolean())
    }


    fun syncFields() {
        if (searchEndpointField == null) return
        val current = currentConfig()
        bindingFields = true
        selectedProvider = current.provider
        draftApiKeys.clear()
        for (p in SearchProvider.values()) {
            if (p.needsApiKey || p.supportsOptionalToken) {
                draftApiKeys[p] =
                    deps.savedApiKeyFor?.apply(p)?.trim { it <= ' ' } ?: ""
            }
        }
        draftApiKeys[selectedProvider] = current.apiKey
        searchEndpointField?.setText(current.endpoint)
        searchApiKeyField?.setText(current.apiKey)
        searchEnabledBox?.setChecked(current.enabled)
        paintProviderUi()
        bindingFields = false
    }

    private fun syncEnabledCheckbox(enabled: Boolean) {
        if (searchEnabledBox == null) return
        bindingFields = true
        searchEnabledBox?.setChecked(enabled)
        bindingFields = false
    }

    fun focusEndpointField() {
        if (selectedProvider == SearchProvider.SEARXNG && searchEndpointField != null) {
            searchEndpointField?.requestFocus()
        } else if (selectedProvider.needsApiKey && searchApiKeyField != null) {
            searchApiKeyField?.requestFocus()
        }
    }

    fun dispose() {
        saveHandler.removeCallbacks(pendingSave)
    }

    fun saveInline() {
        if (host.isHostFinishing() || deps.activityBusy.asBoolean || searchEndpointField == null) return
        val rawEndpoint = readEndpoint()
        val rawApiKey = readApiKey()
        if (selectedProvider == SearchProvider.SEARXNG && !SearchEndpointPolicy.accepts(rawEndpoint)) {
            val requested = searchEnabledBox?.isChecked == true
            if (requested) {
                syncEnabledCheckbox(false)
                testStatus?.text = SearchEndpointPolicy.SEARXNG_ENDPOINT_ERROR
                testStatus?.setTextColor(StillwaterUi.DANGER)
            }
            // Persist the draft disabled so instant save never loses typing;
            // enabling still requires a valid HTTPS endpoint (checkbox path).
            draftApiKeys[selectedProvider] = rawApiKey
            deps.persist.accept(SearchConfig(selectedProvider, rawEndpoint, rawApiKey, false))
            deps.setChatIdleMode.accept(false)
            deps.updateControls.run()
            return
        }
        val normalizedEndpoint = if (selectedProvider == SearchProvider.SEARXNG) {
            WebSearch.normalizeEndpoint(rawEndpoint)
        } else {
            rawEndpoint
        }
        if (selectedProvider == SearchProvider.SEARXNG && normalizedEndpoint != rawEndpoint) {
            bindingFields = true
            searchEndpointField?.setText(normalizedEndpoint)
            bindingFields = false
        }
        val requested = searchEnabledBox?.isChecked == true
        val validationError: String? =
            SearchEndpointPolicy.validationError(selectedProvider, normalizedEndpoint, rawApiKey)
        val enabled = requested && validationError == null
        if (requested && !enabled) {
            syncEnabledCheckbox(false)
            validationError?.let {
                testStatus?.text = it
                testStatus?.setTextColor(StillwaterUi.DANGER)
            }
        }
        draftApiKeys[selectedProvider] = rawApiKey
        val next = SearchConfig(selectedProvider, normalizedEndpoint, rawApiKey, enabled)
        deps.persist.accept(next)
        deps.setChatIdleMode.accept(enabled)
        deps.updateControls.run()
        if (!requested || enabled) {
            testStatus?.text =
                host.getString(R.string.search_saved, selectedProvider.displayName)
            testStatus?.setTextColor(StillwaterUi.OK)
        }
    }

    private fun providerChoice(provider: SearchProvider, labelRes: Int, viewId: Int): Button {
        val button = host.button(host.getString(labelRes))
        button.setId(viewId)
        button.setOnClickListener { selectProvider(provider) }
        providerButtons[provider] = button
        return button
    }

    private fun selectProvider(nextProvider: SearchProvider?) {
        if (deps.activityBusy.asBoolean || nextProvider == null || nextProvider == selectedProvider) return
        if (searchApiKeyField != null &&
            (selectedProvider.needsApiKey || selectedProvider.supportsOptionalToken)
        ) {
            draftApiKeys[selectedProvider] = readApiKey()
        }
        selectedProvider = nextProvider
        bindingFields = true
        if (searchApiKeyField != null) {
            var restoredKey = draftApiKeys[selectedProvider]
            if (restoredKey == null) {
                restoredKey = deps.savedApiKeyFor?.apply(selectedProvider)
            }
            searchApiKeyField?.setText(restoredKey ?: "")
        }
        paintProviderUi()
        testStatus?.setText("")
        bindingFields = false

        // If web search is currently enabled, keep persisted state consistent when switching providers.
        val current = currentConfig()
        val rawEndpoint = readEndpoint()
        val rawApiKey = readApiKey()
        val normalizedEndpoint =
            if (selectedProvider == SearchProvider.SEARXNG &&
                SearchEndpointPolicy.accepts(rawEndpoint)
            ) {
                WebSearch.normalizeEndpoint(rawEndpoint)
            } else {
                current.endpoint
            }
        val canStayEnabled = current.enabled &&
            SearchEndpointPolicy.configured(selectedProvider, normalizedEndpoint, rawApiKey)
        if (current.enabled && !canStayEnabled) {
            bindingFields = true
            searchEnabledBox?.setChecked(false)
            bindingFields = false
        }
        val updated = SearchConfig(selectedProvider, normalizedEndpoint, rawApiKey, canStayEnabled)
        deps.persist.accept(updated)
        deps.setChatIdleMode.accept(canStayEnabled)
        deps.updateControls.run()
    }

    private fun paintProviderUi() {
        for ((provider, button) in providerButtons) {
            StillwaterUi.segmented(button, provider == selectedProvider)
        }
        providerHelp?.setText(helpTextFor(selectedProvider))
        searchEndpointField?.setVisibility(
            if (selectedProvider.needsEndpoint) View.VISIBLE else View.GONE,
        )
        val apiKeyField = searchApiKeyField
        if (apiKeyField != null) {
            val showKey = selectedProvider.needsApiKey || selectedProvider.supportsOptionalToken
            apiKeyField.setVisibility(if (showKey) View.VISIBLE else View.GONE)
            if (selectedProvider == SearchProvider.BRAVE) {
                apiKeyField.setHint(R.string.search_key_hint_brave)
            } else if (selectedProvider == SearchProvider.TAVILY) {
                apiKeyField.setHint(R.string.search_key_hint_tavily)
            } else if (selectedProvider == SearchProvider.SEARXNG) {
                apiKeyField.setHint(R.string.search_token_hint_searxng)
            }
        }
    }

    private fun helpTextFor(provider: SearchProvider): String {
        return when (provider) {
            SearchProvider.WIKIPEDIA -> host.getString(R.string.search_help_wikipedia)
            SearchProvider.BRAVE -> host.getString(R.string.search_help_brave)
            SearchProvider.TAVILY -> host.getString(R.string.search_help_tavily)
            SearchProvider.SEARXNG -> host.getString(R.string.search_help_searxng)
            else -> host.getString(R.string.search_help_searxng)
        }
    }

    private fun applyCheckboxToggle(checked: Boolean) {
        if (searchEndpointField == null) return
        if (deps.activityBusy.asBoolean) {
            syncEnabledCheckbox(!checked)
            return
        }
        val rawEndpoint = readEndpoint()
        val rawApiKey = readApiKey()
        if (!checked) {
            val persistedEndpoint =
                if (selectedProvider == SearchProvider.SEARXNG &&
                    SearchEndpointPolicy.accepts(rawEndpoint)
                ) {
                    WebSearch.normalizeEndpoint(rawEndpoint)
                } else {
                    currentConfig().endpoint
                }
            draftApiKeys[selectedProvider] = rawApiKey
            deps.persist.accept(
                SearchConfig(selectedProvider, persistedEndpoint, rawApiKey, false),
            )
            deps.setChatIdleMode.accept(false)
            deps.updateControls.run()
            return
        }
        val normalizedEndpoint = if (selectedProvider == SearchProvider.SEARXNG) {
            WebSearch.normalizeEndpoint(rawEndpoint)
        } else {
            rawEndpoint
        }
        val validationError: String? =
            SearchEndpointPolicy.validationError(selectedProvider, normalizedEndpoint, rawApiKey)
        if (validationError != null) {
            syncEnabledCheckbox(false)
            deps.chatStatus.accept(validationError)
            deps.updateControls.run()
            return
        }
        if (selectedProvider == SearchProvider.SEARXNG && normalizedEndpoint != rawEndpoint) {
            searchEndpointField?.setText(normalizedEndpoint)
        }
        draftApiKeys[selectedProvider] = rawApiKey
        deps.persist.accept(SearchConfig(selectedProvider, normalizedEndpoint, rawApiKey, true))
        deps.setChatIdleMode.accept(true)
        deps.updateControls.run()
    }

    private fun runEndpointTest() {
        if (testing || deps.activityBusy.asBoolean || searchEndpointField == null) return
        val rawEndpoint = readEndpoint()
        val rawApiKey = readApiKey()
        val normalizedEndpoint = if (selectedProvider == SearchProvider.SEARXNG) {
            WebSearch.normalizeEndpoint(rawEndpoint)
        } else {
            rawEndpoint
        }
        val validationError: String? =
            SearchEndpointPolicy.validationError(selectedProvider, normalizedEndpoint, rawApiKey)
        if (validationError != null) {
            deps.chatStatus.accept(validationError)
            val status = testStatus
            if (status != null) {
                status.setText(validationError)
                status.setTextColor(StillwaterUi.DANGER)
            }
            return
        }
        if (selectedProvider == SearchProvider.SEARXNG && normalizedEndpoint != rawEndpoint) {
            searchEndpointField?.setText(normalizedEndpoint)
        }
        val testConfig = SearchConfig(selectedProvider, normalizedEndpoint, rawApiKey, true)
        testing = true
        testButton?.setEnabled(false)
        val statusBefore = testStatus
        if (statusBefore != null) {
            statusBefore.setText(
                host.getString(R.string.search_testing_provider, selectedProvider.displayName),
            )
            statusBefore.setTextColor(StillwaterUi.MUTED)
        }
        val startedMs = System.currentTimeMillis()
        deps.ioWorker.execute {
            var error: String? = null
            var count = 0
            try {
                val sources = WebSearch.search(testConfig, "test", "")
                count = sources?.size ?: 0
            } catch (e: Throwable) {
                error = e.message ?: e.toString()
            }
            val elapsedMs = maxOf(1L, System.currentTimeMillis() - startedMs)
            val failure = error
            val found = count
            deps.runOnUiThread.accept {
                testing = false
                if (!host.isHostFinishing()) {
                    paintWebSearchControl(deps.activityBusy.getAsBoolean())
                    val status = testStatus
                    if (status != null) {
                        if (failure != null) {
                            val msg = host.getString(R.string.search_test_failed, failure)
                            status.setText(msg)
                            status.setTextColor(StillwaterUi.DANGER)
                            deps.chatStatus.accept(msg)
                        } else if (found == 0) {
                            val msg = host.getString(R.string.search_test_empty, elapsedMs)
                            status.setText(msg)
                            status.setTextColor(StillwaterUi.MUTED)
                            deps.chatStatus.accept(msg)
                        } else {
                            val msg = host.getQuantityString(R.plurals.search_test_ok, found, found, elapsedMs)
                            status.setText(msg)
                            status.setTextColor(StillwaterUi.OK)
                            deps.chatStatus.accept(msg)
                        }
                    }
                }
            }
        }
    }

    fun paintWebSearchControl(busy: Boolean) {
        searchEnabledBox?.setEnabled(!busy)
        searchEndpointField?.setEnabled(!busy)
        searchApiKeyField?.setEnabled(!busy)
        for (button in providerButtons.values) {
            button.setEnabled(!busy)
        }
        testButton?.setEnabled(!busy && !testing)
    }

    private fun currentConfig(): SearchConfig {
        val cfg = deps.config?.get()
        return cfg ?: SearchConfig(SearchProvider.SEARXNG, "", "", false)
    }

    private fun readEndpoint(): String {
        return searchEndpointField?.text?.toString()?.trim { it <= ' ' } ?: ""
    }

    private fun readApiKey(): String {
        return searchApiKeyField?.text?.toString()?.trim { it <= ' ' } ?: ""
    }

    private companion object {
        const val INSTANT_SAVE_DELAY_MS = 700L
    }
}
