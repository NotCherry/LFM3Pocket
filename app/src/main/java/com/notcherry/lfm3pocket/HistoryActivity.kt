package com.notcherry.lfm3pocket

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.core.view.WindowCompat
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import java.util.UUID
import java.util.concurrent.Executors

internal data class HistoryPreview(
    val id: String,
    val title: String,
    val preview: String,
    val updatedAt: Long,
)

internal data class HistoryTranscript(
    val conversation: HistoryConversation,
    val messages: List<HistoryMessage>,
    val outcomes: List<HistoryToolOutcome>,
)

private val MARKDOWN_NOISE = Regex("""(`{1,3}|#{1,6}\s*|\*{1,2}|_{1,2})""")
private val WHITESPACE_RUN = Regex("""\s+""")
// Inline remnants of a citation the line stripper could not take whole
// (truncated quote, cite mid-sentence): the label is model syntax and
// never reaches the surface (docs/design-standards.md rule 7).
private val CITE_LABEL = Regex("""\[cite:[^\]]*]""")
private val MARKDOWN_LINK = Regex("""\[([^\]]+)]\([^)]*\)""")


/**
 * One clean line for the History list: no model syntax (`[cite: …]`
 * lines or labels), no markdown scaffolding, no thinking block. A
 * cite-only answer previews as its quote, not as syntax.
 */
internal fun cleanHistoryPreviewText(role: String, raw: String): String {
    val body = if (role == "assistant") {
        // Legacy rows checkpointed mid-tool-call hold raw protocol markup.
        ModelToolBridge.stripToolCallMarkup(ThinkingSanitizer.clean(raw).answer)
    } else {
        raw
    }
    val withoutCiteLines = GroundedCitations.stripCitationLines(body)
    val source = withoutCiteLines.ifBlank {
        body.replace(CITE_LABEL, " ")
    }
    return source
        .replace(CITE_LABEL, " ")
        .replace(MARKDOWN_LINK, "$1")
        .replace(MARKDOWN_NOISE, "")
        .replace(WHITESPACE_RUN, " ")
        .trim()
        .trim('"', '\u201c', '\u201d')
        .trim()
        .take(140)
}

/** Day buckets for the History list, newest first. */
internal enum class HistoryGroup { TODAY, YESTERDAY, EARLIER }

/**
 * Bucket by local calendar day, not by 24h distance: a conversation
 * from 23:59 yesterday is Yesterday at 00:01 today. Future timestamps
 * (clock skew) count as Today rather than vanishing into Earlier.
 */
internal fun historyGroup(
    updatedAt: Long,
    now: Long,
    zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
): HistoryGroup {
    fun startOfDay(at: Long): java.util.Calendar {
        val cal = java.util.Calendar.getInstance(zone)
        cal.timeInMillis = at
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal
    }
    val today = startOfDay(now)
    val yesterday = startOfDay(now).apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
    val day = startOfDay(updatedAt).timeInMillis
    return when {
        day >= today.timeInMillis -> HistoryGroup.TODAY
        day >= yesterday.timeInMillis -> HistoryGroup.YESTERDAY
        else -> HistoryGroup.EARLIER
    }
}

@Suppress("TooGenericExceptionCaught")
class HistoryActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val searchWorker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var searchGeneration = 0
    private var searchDebounce: Runnable? = null
    private lateinit var dao: HistoryDao
    private lateinit var repository: HistoryRepository
    private var conversations by mutableStateOf<List<HistoryPreview>>(emptyList())
    private var selected by mutableStateOf<HistoryTranscript?>(null)
    private var loading by mutableStateOf(true)
    private var error by mutableStateOf<String?>(null)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<HistorySearchHit>>(emptyList())
    private var searchLoading by mutableStateOf(false)
    private var scrollToMessageId by mutableStateOf<String?>(null)

    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AndroidPermissionGate.usesLegacySystemBarColorApis(android.os.Build.VERSION.SDK_INT)) {
            window.statusBarColor = StillwaterUi.SURFACE
            window.navigationBarColor = StillwaterUi.SURFACE
        }
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
        val database = HistoryDatabase.get(this)
        dao = database.history()
        repository = HistoryRepository(database)
        setContent {
            PocketTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize()) {
                    HistoryScreen(
                        packageName = packageName,
                        conversations = conversations,
                        selected = selected,
                        loading = loading,
                        error = error,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        searchLoading = searchLoading,
                        scrollToMessageId = scrollToMessageId,
                        onSearchQueryChange = ::updateSearchQuery,
                        onOpen = ::openConversation,
                        onOpenSearchHit = ::openSearchHit,
                        onContinueChat = ::continueConversationInChat,
                        onDeleteConversation = ::deleteConversation,
                        onDeleteAll = ::deleteAllConversations,
                        onBack = {
                            if (selected != null) {
                                selected = null
                                scrollToMessageId = null
                            } else {
                                finish()
                            }
                        },
                        onNewChat = ::startNewChat,
                        onScrollToMessageConsumed = { scrollToMessageId = null },
                        modifier = Modifier.weight(1f),
                    )
                    TextBottomNavigation(
                        active = NavTab.HISTORY,
                        packageName = packageName,
                        onSelect = ::onNavTabSelected,
                    )
                    }
                }
            }
        }
        refreshConversations()
    }

    private fun onNavTabSelected(tab: NavTab) {
        when (tab) {
            NavTab.CHAT -> startActivity(BottomNavIntents.chat(this))
            NavTab.TASKS -> startActivity(BottomNavIntents.tasks(this))
            NavTab.HISTORY -> Unit
            NavTab.VOICE -> startActivity(BottomNavIntents.voice(this))
            NavTab.SETTINGS -> startActivity(BottomNavIntents.settings(this))
        }
    }

    private fun refreshConversations(cleanupError: String? = null) {
        loading = true
        worker.execute {
            try {
                val rows = dao.conversationPreviews().map { row ->
                    val snippet = if (row.lastMessageRole != null && row.lastMessageText != null) {
                        cleanHistoryPreviewText(row.lastMessageRole, row.lastMessageText)
                    } else {
                        ""
                    }
                    val title = cleanHistoryPreviewText("user", row.title).ifBlank { row.title }
                    HistoryPreview(row.id, title, snippet, row.updatedAt)
                }
                main.post { conversations = rows; loading = false; error = cleanupError }
            } catch (failure: Throwable) {
                main.post {
                    loading = false
                    error = failure.message ?: getString(R.string.history_read_error)
                }
            }
        }
    }

    private fun openConversation(id: String, messageId: String? = null) {
        worker.execute {
            try {
                val conversation = dao.conversation(id) ?: return@execute
                val transcript = HistoryTranscript(conversation, dao.messages(id), dao.toolOutcomes(id))
                main.post {
                    selected = transcript
                    scrollToMessageId = messageId
                    error = null
                }
            } catch (failure: Throwable) {
                main.post {
                    error = failure.message ?: getString(R.string.history_open_error)
                }
            }
        }
    }

    private fun openSearchHit(hit: HistorySearchHit) {
        cancelSearchDebounce()
        ++searchGeneration
        searchQuery = ""
        searchResults = emptyList()
        searchLoading = false
        openConversation(hit.conversationId, hit.messageId)
    }

    private fun cancelSearchDebounce() {
        searchDebounce?.let { main.removeCallbacks(it) }
        searchDebounce = null
    }

    private fun runSearchNow(trimmed: String) {
        searchLoading = true
        val generation = ++searchGeneration
        searchWorker.execute {
            try {
                val hits = repository.searchMessages(trimmed)
                main.post {
                    if (generation == searchGeneration && searchQuery.trim() == trimmed) {
                        searchResults = hits
                        searchLoading = false
                    }
                }
            } catch (failure: Throwable) {
                main.post {
                    if (generation == searchGeneration && searchQuery.trim() == trimmed) {
                        searchLoading = false
                        error = failure.message ?: getString(R.string.history_read_error)
                    }
                }
            }
        }
    }

    private fun refreshSearchIfActive() {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) return
        cancelSearchDebounce()
        runSearchNow(trimmed)
    }

    private fun updateSearchQuery(query: String) {
        searchQuery = query
        cancelSearchDebounce()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            ++searchGeneration
            searchResults = emptyList()
            searchLoading = false
            return
        }
        searchLoading = true
        val task = Runnable {
            searchDebounce = null
            runSearchNow(trimmed)
        }
        searchDebounce = task
        main.postDelayed(task, 250L)
    }

    private fun continueConversationInChat(conversation: HistoryConversation) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_HISTORY_CONVERSATION_ID, conversation.id)
                .putExtra(MainActivity.EXTRA_HISTORY_TITLE, conversation.title),
        )
        finish()
    }

    private fun deleteConversation(id: String) {
        worker.execute {
            try {
                dao.deleteConversation(id)
                val durableClean = HistoryMediaStore.deleteConversation(this, id)
                val mediaClean = HistoryMediaCleanup.deleteTemporaryAttachments(this) && durableClean
                main.post {
                    if (selected?.conversation?.id == id) selected = null
                    refreshConversations(
                        if (mediaClean) null
                        else getString(R.string.history_delete_media_error),
                    )
                    refreshSearchIfActive()
                }
            } catch (failure: Throwable) {
                main.post {
                    error = failure.message ?: getString(R.string.history_delete_media_error)
                }
            }
        }
    }

    private fun deleteAllConversations() {
        worker.execute {
            try {
                dao.deleteAllConversations()
                repository.optimizeMessagesFts()
                val durableClean = HistoryMediaStore.deleteAll(this)
                val mediaClean = HistoryMediaCleanup.deleteTemporaryAttachments(this) && durableClean
                main.post {
                    selected = null
                    refreshConversations(
                        if (mediaClean) null
                        else getString(R.string.history_delete_all_media_error),
                    )
                    refreshSearchIfActive()
                }
            } catch (failure: Throwable) {
                main.post {
                    error = failure.message ?: getString(R.string.history_delete_all_media_error)
                }
            }
        }
    }

    private fun startNewChat() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_HISTORY_CONVERSATION_ID, UUID.randomUUID().toString())
                .putExtra(MainActivity.EXTRA_HISTORY_TITLE, getString(R.string.new_conversation_title)),
        )
        finish()
    }

    override fun onDestroy() {
        cancelSearchDebounce()
        super.onDestroy()
        worker.shutdown()
        searchWorker.shutdown()
    }
}


internal fun historySearchSnippetAnnotated(rawSnippet: String, base: SpanStyle, highlight: SpanStyle) = buildAnnotatedString {
    // Same rule as the list preview: [cite: …] labels and raw tool-call
    // markup are model syntax. Highlight markers are private-use chars
    // and survive the strip.
    val snippet = ModelToolBridge.stripToolCallMarkup(rawSnippet)
        .replace(CITE_LABEL, " ")
    val start = HistoryFtsQuery.SNIPPET_HIGHLIGHT_START
    val end = HistoryFtsQuery.SNIPPET_HIGHLIGHT_END
    var runStart = 0
    var inHighlight = false
    for (i in snippet.indices) {
        val ch = snippet[i]
        if (ch == start || ch == end) {
            if (i > runStart) {
                withStyle(if (inHighlight) highlight else base) { append(snippet, runStart, i) }
            }
            inHighlight = ch == start
            runStart = i + 1
        }
    }
    if (runStart < snippet.length) {
        withStyle(if (inHighlight) highlight else base) { append(snippet, runStart, snippet.length) }
    }
}

