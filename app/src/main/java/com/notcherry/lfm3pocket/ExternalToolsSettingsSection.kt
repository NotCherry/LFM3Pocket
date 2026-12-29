package com.notcherry.lfm3pocket

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Settings card for Sprint 3 external capabilities: offline Contacts lookup
 * permission, custom offline local URI/Intent shortcuts, and open MCP
 * Streamable HTTP servers.
 */
@Suppress("LongMethod", "TooGenericExceptionCaught")
class ExternalToolsSettingsSection(
    private val host: MainActivitySettingsHost,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val shortcutStore: Supplier<CustomShortcutStore>,
        @JvmField val mcpProvider: Supplier<McpToolProvider>,
        @JvmField val requestContactsPermission: Runnable,
        @JvmField val worker: ExecutorService,
        @JvmField val runOnUiThread: Consumer<Runnable>,
        @JvmField val chatStatus: Consumer<CharSequence>,
    )

    private var contactsStatus: TextView? = null
    private var shortcutsList: LinearLayout? = null
    private var mcpList: LinearLayout? = null
    private var mcpStatus: TextView? = null

    fun mount(configuration: LinearLayout, ink: Int) {
        val card = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.external_tools_heading),
        )
        StillwaterUi.settingsHelp(card, host.getString(R.string.external_tools_help))

        val contacts = host.label(host.getString(R.string.contacts_status_off), 14, ink)
        contactsStatus = contacts
        contacts.id = R.id.settings_contacts_status
        contacts.setPadding(0, host.dp(2), 0, host.dp(6))
        StillwaterReadable.prepareWrappingLabel(contacts)
        card.addView(contacts)

        val grantContacts = host.button(host.getString(R.string.contacts_grant_button))
        grantContacts.id = R.id.settings_contacts_grant
        StillwaterUi.outlined(grantContacts)
        grantContacts.setOnClickListener { deps.requestContactsPermission.run() }
        StillwaterReadable.addFlexibleFullWidth(card, grantContacts, 48)

        StillwaterUi.settingsDivider(card)

        val scHeading = host.label(host.getString(R.string.shortcuts_subheading), 15, ink)
        scHeading.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(scHeading)
        card.addView(scHeading)
        StillwaterUi.settingsHelp(card, host.getString(R.string.shortcuts_help))

        val shortcuts = LinearLayout(host.settingsActivity())
        shortcutsList = shortcuts
        shortcuts.orientation = LinearLayout.VERTICAL
        card.addView(shortcuts, LinearLayout.LayoutParams(-1, -2))

        val addShortcut = host.button(host.getString(R.string.shortcuts_add_button))
        addShortcut.id = R.id.settings_shortcut_add
        StillwaterUi.outlined(addShortcut)
        addShortcut.setOnClickListener { showAddShortcutDialog() }
        StillwaterReadable.addFlexibleFullWidth(card, addShortcut, 48)

        StillwaterUi.settingsDivider(card)

        val mcpHeading = host.label(host.getString(R.string.mcp_subheading), 15, ink)
        mcpHeading.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(mcpHeading)
        card.addView(mcpHeading)
        StillwaterUi.settingsHelp(card, host.getString(R.string.mcp_help))

        val servers = LinearLayout(host.settingsActivity())
        mcpList = servers
        servers.orientation = LinearLayout.VERTICAL
        card.addView(servers, LinearLayout.LayoutParams(-1, -2))

        val status = host.label("", 13, StillwaterUi.MUTED)
        mcpStatus = status
        StillwaterReadable.prepareWrappingLabel(status)
        status.setPadding(0, host.dp(2), 0, host.dp(6))
        status.visibility = View.GONE
        card.addView(status)

        val addMcp = host.button(host.getString(R.string.mcp_add_button))
        addMcp.id = R.id.settings_mcp_add
        StillwaterUi.outlined(addMcp)
        addMcp.setOnClickListener { showAddMcpDialog() }
        StillwaterReadable.addFlexibleFullWidth(card, addMcp, 48)
    }

    fun refreshStatus() {
        contactsStatus?.let { status ->
            val granted = host.settingsActivity()
                .checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED
            status.text = host.getString(
                if (granted) R.string.contacts_status_ready else R.string.contacts_status_off,
            )
        }
        renderShortcuts()
        renderMcpServers()
    }

    private fun renderShortcuts() {
        val list = shortcutsList ?: return
        list.removeAllViews()
        val items = deps.shortcutStore.get().list()
        if (items.isEmpty()) {
            val empty = host.label(host.getString(R.string.shortcuts_empty), 13, StillwaterUi.MUTED)
            empty.setPadding(0, host.dp(4), 0, host.dp(8))
            list.addView(empty)
            return
        }
        for (shortcut in items) {
            val row = LinearLayout(host.settingsActivity())
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, host.dp(4), 0, host.dp(8))
            val info = host.label(
                shortcut.label + " (" + shortcut.wireName() + ")\n" + shortcut.uriTemplate,
                13,
                StillwaterUi.INK,
            )
            StillwaterReadable.prepareWrappingLabel(info)
            row.addView(info)
            val remove = host.button(host.getString(R.string.remove_item))
            StillwaterUi.dangerOutlined(remove)
            remove.setOnClickListener {
                deps.shortcutStore.get().remove(shortcut.id)
                renderShortcuts()
                deps.chatStatus.accept(host.getString(R.string.shortcuts_removed, shortcut.label))
            }
            StillwaterReadable.addFlexibleFullWidth(row, remove, 44)
            list.addView(row)
        }
    }

    private fun renderMcpServers() {
        val list = mcpList ?: return
        list.removeAllViews()
        val servers = deps.mcpProvider.get().listServers()
        if (servers.isEmpty()) {
            val empty = host.label(host.getString(R.string.mcp_empty), 13, StillwaterUi.MUTED)
            empty.setPadding(0, host.dp(4), 0, host.dp(8))
            list.addView(empty)
            return
        }
        for (server in servers) {
            val row = LinearLayout(host.settingsActivity())
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, host.dp(4), 0, host.dp(8))
            val summary = server.label + " · " + server.cachedTools.size + " tools\n" + server.url
            val info = host.label(summary, 13, StillwaterUi.INK)
            StillwaterReadable.prepareWrappingLabel(info)
            row.addView(info)

            val syncBtn = host.button(host.getString(R.string.mcp_sync_button))
            StillwaterUi.outlined(syncBtn)
            syncBtn.setOnClickListener { syncServer(server, syncBtn) }

            val removeBtn = host.button(host.getString(R.string.remove_item))
            StillwaterUi.dangerOutlined(removeBtn)
            removeBtn.setOnClickListener {
                deps.mcpProvider.get().remove(server.id)
                renderMcpServers()
                deps.chatStatus.accept(host.getString(R.string.mcp_removed, server.label))
            }
            StillwaterReadable.addFlexibleButtonRow(
                row,
                host.settingsActivity(),
                44,
                syncBtn,
                removeBtn,
            )
            list.addView(row)
        }
    }

    private fun setMcpStatus(text: CharSequence?, color: Int) {
        val status = mcpStatus ?: return
        status.text = text
        status.setTextColor(color)
        status.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun syncServer(server: McpServerConfig, button: Button) {
        button.isEnabled = false
        val syncing = host.getString(R.string.mcp_syncing, server.label)
        setMcpStatus(syncing, StillwaterUi.MUTED)
        deps.chatStatus.accept(syncing)
        deps.worker.execute {
            try {
                val tools = deps.mcpProvider.get().syncServer(server.id)
                deps.runOnUiThread.accept {
                    if (host.isHostFinishing()) return@accept
                    button.isEnabled = true
                    renderMcpServers()
                    val okMsg = host.getQuantityString(R.plurals.mcp_sync_ok, tools.size, server.label, tools.size)
                    setMcpStatus(okMsg, StillwaterUi.OK)
                    deps.chatStatus.accept(okMsg)
                }
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                deps.runOnUiThread.accept {
                    if (host.isHostFinishing()) return@accept
                    button.isEnabled = true
                    val errMsg = host.getString(R.string.mcp_sync_failed, server.label, msg)
                    setMcpStatus(errMsg, StillwaterUi.DANGER)
                    deps.chatStatus.accept(errMsg)
                }
            }
        }
    }

    private fun showAddShortcutDialog() {
        val form = LinearLayout(host.settingsActivity())
        form.orientation = LinearLayout.VERTICAL
        form.setPadding(host.dp(18), host.dp(10), host.dp(18), host.dp(4))

        val nameField = boxedInput(host.getString(R.string.shortcuts_name_hint), InputType.TYPE_CLASS_TEXT)
        val uriField = boxedInput(
            host.getString(R.string.shortcuts_uri_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val descField = boxedInput(host.getString(R.string.shortcuts_desc_hint), InputType.TYPE_CLASS_TEXT)
        val pkgField = boxedInput(host.getString(R.string.shortcuts_pkg_hint), InputType.TYPE_CLASS_TEXT)
        form.addView(nameField)
        form.addView(uriField)
        form.addView(descField)
        form.addView(pkgField)

        StillwaterUi.showDialog(
            AlertDialog.Builder(host.settingsActivity())
                .setTitle(R.string.shortcuts_add_button)
                .setView(form)
                .setPositiveButton(R.string.save) { _, _ ->
                    try {
                        val label = textOf(nameField)
                        val shortcut = CustomShortcut(
                            label,
                            label,
                            textOf(descField),
                            textOf(uriField),
                            textOf(pkgField),
                        )
                        deps.shortcutStore.get().addOrReplace(shortcut)
                        renderShortcuts()
                        deps.chatStatus.accept(
                            host.getString(R.string.shortcuts_saved, shortcut.label),
                        )
                    } catch (e: RuntimeException) {
                        deps.chatStatus.accept(e.message ?: "Invalid shortcut.")
                    }
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun showAddMcpDialog() {
        val form = LinearLayout(host.settingsActivity())
        form.orientation = LinearLayout.VERTICAL
        form.setPadding(host.dp(18), host.dp(10), host.dp(18), host.dp(4))

        val labelField = boxedInput(host.getString(R.string.mcp_label_hint), InputType.TYPE_CLASS_TEXT)
        val urlField = boxedInput(
            host.getString(R.string.mcp_url_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val tokenField = boxedInput(
            host.getString(R.string.mcp_token_hint),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val lanBox = CheckBox(host.settingsActivity())
        lanBox.setText(R.string.mcp_allow_lan_http)
        StillwaterUi.styleCheck(lanBox)
        form.addView(labelField)
        form.addView(urlField)
        form.addView(tokenField)
        form.addView(lanBox)

        StillwaterUi.showDialog(
            AlertDialog.Builder(host.settingsActivity())
                .setTitle(R.string.mcp_add_button)
                .setView(form)
                .setPositiveButton(R.string.save) { _, _ ->
                    try {
                        val label = textOf(labelField)
                        val cfg = McpServerConfig(
                            label,
                            label,
                            textOf(urlField),
                            textOf(tokenField),
                            true,
                            lanBox.isChecked,
                            null,
                        )
                        deps.mcpProvider.get().addOrReplace(cfg)
                        renderMcpServers()
                        val savedMsg = host.getString(R.string.mcp_saved, cfg.label)
                        setMcpStatus(savedMsg, StillwaterUi.OK)
                        deps.chatStatus.accept(savedMsg)
                    } catch (e: RuntimeException) {
                        val errMsg = e.message ?: "Invalid MCP server."
                        setMcpStatus(errMsg, StillwaterUi.DANGER)
                        deps.chatStatus.accept(errMsg)
                    }
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun boxedInput(hint: String, inputType: Int): EditText {
        val field = EditText(host.settingsActivity())
        field.hint = hint
        field.inputType = inputType
        field.isSingleLine = true
        StillwaterUi.styleBoxedInput(field)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.bottomMargin = host.dp(8)
        field.layoutParams = lp
        return field
    }

    private fun textOf(field: EditText): String =
        field.text?.toString()?.trim { it <= ' ' } ?: ""
}
