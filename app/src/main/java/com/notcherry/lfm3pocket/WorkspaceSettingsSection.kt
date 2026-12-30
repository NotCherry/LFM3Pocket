package com.notcherry.lfm3pocket

import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import android.widget.TextView
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Settings card for picking and clearing an offline Local Workspace / Markdown vault folder
 * via Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`).
 */
@Suppress("SwallowedException")
class WorkspaceSettingsSection(
    private val host: MainActivitySettingsHost,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val preferences: Supplier<RuntimePreferences>,
        @JvmField val pickWorkspaceFolder: Runnable,
        @JvmField val chatStatus: Consumer<CharSequence>,
        // Notified after the workspace target is stored or cleared so the host
        // can repaint state derived from it (starter-recipe vault readiness).
        @JvmField val onWorkspaceChanged: Runnable = Runnable {},
    )

    private var statusText: TextView? = null

    fun mount(configuration: LinearLayout, ink: Int) {
        val card = StillwaterSettingsLedger.flatSection(
            configuration,
            host.getString(R.string.workspace_heading),
        )
        StillwaterUi.settingsHelp(card, host.getString(R.string.workspace_help))

        val status = host.label(host.getString(R.string.workspace_none_picked), 14, ink)
        statusText = status
        status.id = R.id.settings_workspace_status
        status.setPadding(0, host.dp(2), 0, host.dp(8))
        StillwaterReadable.prepareWrappingLabel(status)
        card.addView(status)

        val pickButton = host.button(host.getString(R.string.workspace_pick_button))
        pickButton.id = R.id.settings_workspace_pick
        StillwaterUi.outlined(pickButton)
        pickButton.setOnClickListener { deps.pickWorkspaceFolder.run() }

        val clearButton = host.button(host.getString(R.string.workspace_clear_button))
        clearButton.id = R.id.settings_workspace_clear
        StillwaterUi.dangerQuiet(clearButton)
        clearButton.setOnClickListener { clearWorkspace() }

        StillwaterReadable.addFlexibleButtonRow(
            card,
            host.settingsActivity(),
            48,
            pickButton,
            clearButton,
        )
    }

    fun refreshStatus() {
        val status = statusText ?: return
        val prefs = deps.preferences.get()
        val uri = prefs.workspaceTreeUri()
        if (uri.trim { it <= ' ' }.isEmpty()) {
            status.text = host.getString(R.string.workspace_none_picked)
            return
        }
        var label = prefs.workspaceLabel()
        if (label.trim { it <= ' ' }.isEmpty()) label = uri.trim { it <= ' ' }
        status.text = host.getString(R.string.workspace_picked, label)
    }

    fun onFolderPicked(treeUri: Uri?, intentFlags: Int) {
        if (treeUri == null) return
        var takeFlags = intentFlags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (takeFlags == 0) {
            takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        try {
            host.settingsActivity().contentResolver
                .takePersistableUriPermission(treeUri, takeFlags)
        } catch (ignored: SecurityException) {
            try {
                host.settingsActivity().contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (ignored2: SecurityException) {
                // Provider does not support persistable grants.
            }
        }
        val label = AndroidWorkspaceGateway.queryTreeLabel(host.settingsActivity(), treeUri)
        deps.preferences.get().setWorkspaceTarget(treeUri.toString(), label)
        deps.onWorkspaceChanged.run()
        refreshStatus()
        deps.chatStatus.accept(host.getString(R.string.workspace_picked, label))
    }

    private fun clearWorkspace() {
        val prefs = deps.preferences.get()
        val existing = prefs.workspaceTreeUri()
        if (existing.trim { it <= ' ' }.isNotEmpty()) {
            try {
                host.settingsActivity().contentResolver.releasePersistableUriPermission(
                    Uri.parse(existing),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (ignored: RuntimeException) {
                // Grant may already be gone.
            }
        }
        prefs.setWorkspaceTarget("", "")
        deps.onWorkspaceChanged.run()
        refreshStatus()
        deps.chatStatus.accept(host.getString(R.string.workspace_cleared))
    }
}
