package com.notcherry.lfm3pocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.accessibility.AccessibilityRenderExtension
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.notcherry.lfm3pocket.dictation.DictationAsrChoice
import com.notcherry.lfm3pocket.dictation.DictationAsrSheetContent
import com.notcherry.lfm3pocket.dictation.DictationAsrStatus
import com.notcherry.lfm3pocket.dictation.RecommendedPackSection
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import org.junit.Rule
import org.junit.Test

/**
 * L1 visual regression + accessibility (validation stage 0, docs/VALIDATION.md).
 *
 * Critical cards only, no cartesian explosion: languages EN/PL/ES/PT-BR/DE at
 * font scale 1.0, plus DE (longest strings) and EN at font scale 2.0 where
 * Approve/Reject must stay reachable and unclipped (AGENTS.md UI contract).
 * Goldens live in src/test/snapshots; regenerate with recordPaparazziSmokeDebug
 * and review the image diff in the PR — never auto-accept in the same PR.
 * Paparazzi renders on the JVM: this catches truncation/missing labels, not
 * TalkBack behaviour (pre-stable device check).
 */
class CriticalScreensSnapshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        theme = "android:Theme.Material.NoActionBar",
        renderExtensions = setOf(AccessibilityRenderExtension()),
    )

    private fun snap(
        name: String,
        locale: String,
        fontScale: Float,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        paparazzi.unsafeUpdateConfig(
            deviceConfig = DeviceConfig.PIXEL_5.copy(locale = locale, fontScale = fontScale),
        )
        paparazzi.snapshot(name = name) {
            PocketTheme {
                Column(Modifier.padding(16.dp)) { content() }
            }
        }
    }

    @Test
    fun citationCardsLanguages() {
        for (locale in listOf("en", "pl", "es", "pt-rBR", "de")) {
            snap("citation_$locale", locale, 1.0f) {
                CitationCards(
                    citations = listOf(
                        "notes/trip.md#Budget" to
                            "The train to Gdańsk costs 189 zł and leaves at 06:12.",
                        "notes/work.md#Contract" to
                            "The notice period is three months from the end of " +
                            "the calendar quarter.",
                    ),
                    packageName = "dev.notcherry.hanami",
                )
            }
        }
        snap("citation_de_font2", "de", 2.0f) {
            CitationCards(
                citations = listOf(
                    "notes/trip.md#Budget" to
                        "The train to Gdańsk costs 189 zł and leaves at 06:12.",
                ),
                packageName = "dev.notcherry.hanami",
            )
        }
    }

    @Test
    fun toolApprovalCard() {
        val card = ChatPanel.ToolCardState(
            details = "note_create\npath: vault/notes/very/long/path/meeting-notes-2026-12-18.md\n" +
                "content: Summary of the meeting with action items for the whole team.",
            risk = "Writes a file in your vault.",
            status = "Waiting for your approval.",
            result = "",
            pending = true,
            approve = Runnable {},
            reject = Runnable {},
        )
        for ((name, locale, font) in listOf(
            Triple("tool_approve_en", "en", 1.0f),
            Triple("tool_approve_de", "de", 1.0f),
            Triple("tool_approve_de_font2", "de", 2.0f),
            Triple("tool_approve_en_font2", "en", 2.0f),
        )) {
            snap(name, locale, font) {
                ChatToolCard(
                    card = card,
                    tag = { "dev.notcherry.hanami:id/$it" },
                    onDismiss = {},
                    openSettings = Runnable {},
                )
            }
        }
    }

    @Test
    fun starterRecipesNumberedList() {
        // Batch 4: empty-chat recipes are the numbered typographic list,
        // no cards, no emoji icons, requirement stated in the row.
        for ((name, locale, font) in listOf(
            Triple("recipes_en", "en", 1.0f),
            Triple("recipes_de", "de", 1.0f),
            Triple("recipes_es", "es", 1.0f),
            Triple("recipes_de_font2", "de", 2.0f),
        )) {
            snap(name, locale, font) {
                StarterTaskList(
                    recipes = StarterRecipes.all,
                    environment = RecipeEnvironment(
                        modelReady = true,
                        visionReady = false,
                        vaultReady = false,
                    ),
                    packageName = "dev.notcherry.hanami",
                    onRecipe = {},
                    onRepair = {},
                )
            }
        }
    }

    @Test
    fun chatComposerPill() {
        // Batch 2: one pill, Send quiet when empty, gold with text,
        // Compact/Clear/Trace behind the overflow dots.
        val actions = ChatComposerActions(onInputChange = {}, onSend = {})
        val tag: (String) -> String = { "dev.notcherry.hanami:id/$it" }
        snap("composer_empty_en", "en", 1.0f) {
            ChatComposer(
                state = ChatComposerState(input = "", hostCanSend = true),
                actions = actions,
                tag = tag,
            )
        }
        snap("composer_text_pl", "pl", 1.0f) {
            ChatComposer(
                state = ChatComposerState(
                    input = "Jaki jest kod projektu w moich notatkach?",
                    hostCanSend = true,
                    showCompact = true,
                    showClear = true,
                    traceAvailable = true,
                ),
                actions = actions,
                tag = tag,
            )
        }
        for (locale in listOf("en", "pl")) {
            snap("composer_generating_${locale}_font2", locale, 2.0f) {
                ChatComposer(
                    state = ChatComposerState(
                        input = "",
                        hostCanSend = false,
                        showStop = true,
                        showCompact = true,
                        showClear = true,
                        traceAvailable = true,
                    ),
                    actions = actions,
                    tag = tag,
                )
            }
        }
        snap("composer_empty_de_font2", "de", 2.0f) {
            ChatComposer(
                state = ChatComposerState(
                    input = "",
                    hostCanSend = true,
                    showCompact = true,
                    showClear = true,
                    traceAvailable = true,
                ),
                actions = actions,
                tag = tag,
            )
        }
    }

    @Test
    fun textBottomNavigation() {
        // Batch 3a: text-only tabs, gold hairline on the active one.
        // DE at fontScale 2.0 is the clipping risk (Einstellungen).
        snap("bottom_nav_en", "en", 1.0f) {
            TextBottomNavigation(
                active = NavTab.CHAT,
                packageName = "dev.notcherry.hanami",
                onSelect = {},
            )
        }
        snap("bottom_nav_pl_tasks", "pl", 1.0f) {
            TextBottomNavigation(
                active = NavTab.TASKS,
                packageName = "dev.notcherry.hanami",
                onSelect = {},
            )
        }
        snap("bottom_nav_de_font2", "de", 2.0f) {
            TextBottomNavigation(
                active = NavTab.SETTINGS,
                packageName = "dev.notcherry.hanami",
                onSelect = {},
            )
        }
    }

    @Test
    fun starterTaskList() {
        // Batch 3b: numbered typographic rows; the unavailable row
        // states the missing requirement and the repair in the row.
        snap("task_list_en", "en", 1.0f) {
            StarterTaskList(
                recipes = StarterRecipes.all.take(3),
                environment = RecipeEnvironment(
                    modelReady = true,
                    visionReady = true,
                    vaultReady = false,
                ),
                packageName = "dev.notcherry.hanami",
                onRecipe = {},
                onRepair = {},
            )
        }
        snap("task_list_de_font2", "de", 2.0f) {
            StarterTaskList(
                recipes = StarterRecipes.all.take(3),
                environment = RecipeEnvironment(
                    modelReady = false,
                    visionReady = false,
                    vaultReady = false,
                ),
                packageName = "dev.notcherry.hanami",
                onRecipe = {},
                onRepair = {},
            )
        }
    }

    @Test
    fun historyGroupedCleanPreview() {
        // Batch 4: grouped Today/Yesterday/Earlier, clean previews,
        // delete-all at the bottom. Timestamps are relative so the
        // groups are stable whenever the golden is recorded.
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val conversations = listOf(
            HistoryPreview(
                id = "today",
                title = "Train to Gdańsk",
                preview = "The train costs 189 zł and leaves at 06:12.",
                updatedAt = now,
            ),
            HistoryPreview(
                id = "yesterday",
                title = "Contract review",
                preview = "The notice period is three months.",
                updatedAt = now - day,
            ),
            HistoryPreview(
                id = "earlier",
                title = "Meeting notes",
                preview = "Decisions and action items for the team.",
                updatedAt = now - 9 * day,
            ),
        )
        for ((name, locale, font) in listOf(
            Triple("history_en", "en", 1.0f),
            Triple("history_pl", "pl", 1.0f),
            Triple("history_de_font2", "de", 2.0f),
        )) {
            snap(name, locale, font) {
                HistoryScreen(
                    packageName = "dev.notcherry.hanami",
                    conversations = conversations,
                    selected = null,
                    loading = false,
                    error = null,
                    searchQuery = "",
                    searchResults = emptyList(),
                    searchLoading = false,
                    scrollToMessageId = null,
                    onSearchQueryChange = {},
                    onOpen = {},
                    onOpenSearchHit = {},
                    onContinueChat = {},
                    onDeleteConversation = {},
                    onDeleteAll = {},
                    onBack = {},
                    onNewChat = {},
                    onScrollToMessageConsumed = {},
                )
            }
        }
    }

    @Test
    fun historyNarrow() {
        // Defect 2026-12-22: 28dp margins squished content on the sides
        // and the stock undo snackbar covered much of the list. Narrow
        // 320dp width (no extra test padding — the screen margin is the
        // only one) at fontScale 1.0 and 2.0, plus the compact one-line
        // undo bar with a long title that used to wrap over lines.
        val now = System.currentTimeMillis()
        val conversations = listOf(
            HistoryPreview(
                id = "today",
                title = "Train to Gdańsk and the very long contract review thread",
                preview = "The train costs 189 zł and leaves at 06:12 from platform two.",
                updatedAt = now,
            ),
            HistoryPreview(
                id = "earlier",
                title = "Meeting notes",
                preview = "Decisions and action items for the team.",
                updatedAt = now - 9 * 86_400_000L,
            ),
        )
        for ((name, locale, font) in listOf(
            Triple("history_narrow_en", "en", 1.0f),
            Triple("history_narrow_pl_font2", "pl", 2.0f),
        )) {
            paparazzi.unsafeUpdateConfig(
                deviceConfig = DeviceConfig.PIXEL_5.copy(locale = locale, fontScale = font),
            )
            paparazzi.snapshot(name = name) {
                PocketTheme {
                    Box(Modifier.width(320.dp).height(640.dp)) {
                        HistoryScreen(
                            packageName = "dev.notcherry.hanami",
                            conversations = conversations,
                            selected = null,
                            loading = false,
                            error = null,
                            searchQuery = "",
                            searchResults = emptyList(),
                            searchLoading = false,
                            scrollToMessageId = null,
                            onSearchQueryChange = {},
                            onOpen = {},
                            onOpenSearchHit = {},
                            onContinueChat = {},
                            onDeleteConversation = {},
                            onDeleteAll = {},
                            onBack = {},
                            onNewChat = {},
                            onScrollToMessageConsumed = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun historyUndoBarNarrow() {
        for ((name, locale, font) in listOf(
            Triple("history_undo_narrow_en", "en", 1.0f),
            Triple("history_undo_narrow_pl_font2", "pl", 2.0f),
        )) {
            paparazzi.unsafeUpdateConfig(
                deviceConfig = DeviceConfig.PIXEL_5.copy(locale = locale, fontScale = font),
            )
            paparazzi.snapshot(name = name) {
                PocketTheme {
                    Box(Modifier.width(320.dp).padding(16.dp)) {
                        HistoryUndoSnackbar(
                            message = "Deleted Train to Gdańsk and the very long " +
                                "contract review thread with all the details",
                            actionLabel = if (locale == "pl") "Cofnij" else "Undo",
                            onAction = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun reflexCandidateHomeCard() {
        // Batch 6: a candidate surfaces on Home as one quiet decision
        // card; DE at font 2.0 is the unclipped worst case.
        for ((name, locale, font) in listOf(
            Triple("reflex_candidate_en", "en", 1.0f),
            Triple("reflex_candidate_pl", "pl", 1.0f),
            Triple("reflex_candidate_de_font2", "de", 2.0f),
        )) {
            snap(name, locale, font) {
                ReflexCandidateCard(
                    support = 4,
                    accuracyPercent = 100,
                    packageName = "dev.notcherry.hanami",
                    onReview = {},
                )
            }
        }
    }

    @Test
    fun aboutThreeStatements() {
        // Batch 6: About is three statements + one gold starter-task
        // action; DE at font 2.0 is the unclipped worst case.
        for ((name, locale, font) in listOf(
            Triple("about_en", "en", 1.0f),
            Triple("about_pl", "pl", 1.0f),
            Triple("about_de_font2", "de", 2.0f),
        )) {
            snap(name, locale, font) {
                AboutContent(
                    versionName = "0.42.0",
                    onBack = {},
                    onStartTask = {},
                    onFeedback = {},
                )
            }
        }
    }

    @Test
    fun dictationRecommendedPack() {
        // Batch 5: one recommended pack for the user's language with
        // progress in place; the catalog stays under "All models".
        snap("dictation_recommended_pl", "pl", 1.0f) {
            RecommendedPackSection(
                asrStatus = DictationAsrStatus(),
                languageTag = "pl",
                onDownload = {},
                onCancel = {},
                onSelect = {},
            )
        }
        snap("dictation_recommended_en", "en", 1.0f) {
            RecommendedPackSection(
                asrStatus = DictationAsrStatus(),
                languageTag = "en",
                onDownload = {},
                onCancel = {},
                onSelect = {},
            )
        }
        snap("dictation_recommended_de_font2", "de", 2.0f) {
            RecommendedPackSection(
                asrStatus = DictationAsrStatus(
                    parakeetV3Downloading = true,
                    downloadProgressText = "412 MB / 671 MB",
                ),
                languageTag = "de",
                onDownload = {},
                onCancel = {},
                onSelect = {},
            )
        }
    }

    @Test
    fun dictationModelSelectGrouping() {
        // Dawid's state: Nemotron + tstt both downloaded. Live shows Ready,
        // Saved shows exactly one Selected; no second "Active" anywhere.
        snap("dictation_model_select_en", "en", 1.0f) {
            DictationAsrSheetContent(
                asrStatus = DictationAsrStatus(
                    selectedChoice = DictationAsrChoice.TSTT,
                    activeBackend = SpeechInputMode.TSTT_STT,
                    nemotronLiveAsrReady = true,
                    nemotronLiveDiarReady = true,
                    tsttReady = true,
                    tsttAccurateReady = true,
                    activeTsttVariant = TsttModelManifest.Variant.ACCURATE,
                ),
                onSelectEngine = {},
                onDownloadParakeetV3 = { ModelDownloadManager.StartResult.STARTED },
                onCancelParakeetV3 = {},
                onRemoveParakeetV3 = {},
                onDownloadDiarization = { ModelDownloadManager.StartResult.STARTED },
                onCancelDiarization = {},
                onRemoveDiarization = {},
                onDownloadNemotronLiveAsr = { ModelDownloadManager.StartResult.STARTED },
                onCancelNemotronLiveAsr = {},
                onRemoveNemotronLiveAsr = {},
                onDownloadNemotronLiveDiar = { ModelDownloadManager.StartResult.STARTED },
                onCancelNemotronLiveDiar = {},
                onRemoveNemotronLiveDiar = {},
                onDownloadTstt = { _, _ -> ModelDownloadManager.StartResult.STARTED },
                onDownloadWhistle = { ModelDownloadManager.StartResult.STARTED },
                onCancelDownload = {},
                onNotice = {},
            )
        }
    }
}
