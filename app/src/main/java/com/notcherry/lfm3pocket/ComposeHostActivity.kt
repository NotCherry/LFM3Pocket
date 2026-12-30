package com.notcherry.lfm3pocket

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.notcherry.lfm3pocket.ui.theme.PocketTheme

/**
 * Home shell. Native inference, import, media and chat stay in [MainActivity].
 */
class ComposeHostActivity : ComponentActivity() {
    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null
    private var preloadSettingsStore: InferenceSettingsStore? = null

    /** Tab requested by another activity (bottom navigation), consumed once. */
    private var requestedDestination by mutableStateOf<String?>(null)

    override fun attachBaseContext(newBase: Context) {
        attachedInterfaceScale = InterfaceSize.read(newBase)
        attachedLanguageTag = AppLanguage.selectedTag(newBase)
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)))
    }

    override fun onResume() {
        super.onResume()
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale)
        AppLanguage.recreateIfChanged(this, attachedLanguageTag)
    }

    override fun onDestroy() {
        preloadSettingsStore?.close()
        preloadSettingsStore = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (routeExternalAsk(intent)) return
        requestedDestination = intent?.getStringExtra(NavRoutes.EXTRA_DESTINATION)
        val runtime = (application as? Lfm3PocketApplication)?.modelRuntime()
        if (runtime != null) {
            val store = InferenceSettingsStore(this)
            preloadSettingsStore = store
            store.load(
                { settings ->
                    runtime.engine().configure(settings)
                    store.close()
                    if (preloadSettingsStore === store) preloadSettingsStore = null
                },
                {
                    store.close()
                    if (preloadSettingsStore === store) preloadSettingsStore = null
                },
            )
            runtime.preloadSavedModel()
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (AndroidPermissionGate.usesLegacySystemBarColorApis(android.os.Build.VERSION.SDK_INT)) {
            window.statusBarColor = StillwaterUi.SURFACE
            window.navigationBarColor = StillwaterUi.SURFACE
        }
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
        setContent {
            PocketTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    HomeNavigation()
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun HomeNavigation() {
        PocketNavigation(
            onOpenChat = {
                // Resume the live session. A fresh id would wipe a reply that is
                // still generating after the user stepped back to Home.
                startActivity(Intent(this@ComposeHostActivity, MainActivity::class.java))
            },
            onNewChat = {
                startActivity(
                    Intent(this@ComposeHostActivity, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_REQUEST_NEW_CHAT, true),
                )
            },
            onOpenHistory = {
                startActivity(Intent(this@ComposeHostActivity, HistoryActivity::class.java))
            },
            onOpenSettings = {
                startActivity(BottomNavIntents.settings(this@ComposeHostActivity))
            },
            onOpenReflexes = {
                startActivity(BottomNavIntents.reflexes(this@ComposeHostActivity))
            },
            onOpenRecipe = { recipe ->
                startActivity(BottomNavIntents.recipe(this@ComposeHostActivity, recipe.id))
            },
            requestedDestination = requestedDestination,
            onDestinationConsumed = { requestedDestination = null },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (routeExternalAsk(intent)) return
        requestedDestination = intent.getStringExtra(NavRoutes.EXTRA_DESTINATION)
    }

    /**
     * Share targets and typed ASK intents open chat with a draft. They never
     * authorize a tool; only the user can approve from the phone UI.
     */
    private fun routeExternalAsk(intent: Intent?): Boolean {
        if (intent == null) return false
        val draft = when {
            Intent.ACTION_SEND == intent.action && intent.type?.startsWith("text/") == true ->
                intent.getStringExtra(Intent.EXTRA_TEXT)
            "com.notcherry.lfm3pocket.action.ASK" == intent.action ->
                intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.getStringExtra("prompt")
            else -> null
        }?.trim().orEmpty()
        val sharedImage = when {
            Intent.ACTION_SEND == intent.action && intent.type?.startsWith("image/") == true ->
                intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            else -> null
        }
        val sharedDocs = ArrayList<android.net.Uri>()
        if (Intent.ACTION_SEND == intent.action && sharedImage == null) {
            val stream = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            if (stream != null) sharedDocs.add(stream)
        } else if (Intent.ACTION_SEND_MULTIPLE == intent.action) {
            val streams = intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            if (streams != null) {
                for (u in streams) {
                    if (u != null && sharedDocs.size < DocumentAttachmentReader.MAX_FILES) {
                        sharedDocs.add(u)
                    }
                }
            }
        }
        if (draft.isEmpty() && sharedImage == null && sharedDocs.isEmpty()) return false
        val chat = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (draft.isNotEmpty()) chat.putExtra(MainActivity.EXTRA_DRAFT_TEXT, draft)
        if (sharedImage != null) {
            chat.data = sharedImage
            chat.clipData = android.content.ClipData.newUri(contentResolver, "shared-image", sharedImage)
            chat.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            chat.putExtra(MainActivity.EXTRA_SHARED_IMAGE, sharedImage.toString())
        }
        if (sharedDocs.isNotEmpty()) {
            val uriStrings = ArrayList<String>(sharedDocs.size)
            var clip: android.content.ClipData? = chat.clipData
            for (u in sharedDocs) {
                uriStrings.add(u.toString())
                if (clip == null) {
                    clip = android.content.ClipData.newUri(contentResolver, "shared-doc", u)
                } else {
                    clip.addItem(android.content.ClipData.Item(u))
                }
            }
            chat.clipData = clip
            chat.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            chat.putStringArrayListExtra(MainActivity.EXTRA_SHARED_DOCUMENTS, uriStrings)
        }
        startActivity(chat)
        finish()
        return true
    }
}
