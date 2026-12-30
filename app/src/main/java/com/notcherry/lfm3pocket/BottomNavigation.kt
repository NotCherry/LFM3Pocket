package com.notcherry.lfm3pocket

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Constant bottom navigation (docs/design-standards.md): text only,
 * Chat / Tasks / History / Voice / Settings, gold hairline over the
 * active tab. No icons, no tiles — typography carries it. The same bar
 * is mounted by every top-level host — Compose home/tasks/voice,
 * chat and settings in [MainActivity], [HistoryActivity] — so the
 * five destinations never move.
 */
enum class NavTab {
    CHAT,
    TASKS,
    HISTORY,
    VOICE,
    SETTINGS,
}

/** Routes inside [ComposeHostActivity] that a tab can request. */
object NavRoutes {
    const val EXTRA_DESTINATION = "nav_destination"
    const val HOME = "home"
    const val TASKS = "tasks"
    const val DICTATION = "dictation"
    const val ABOUT = "about"
}

/**
 * Cross-activity tab intents. Chat/settings and the Compose host are
 * reused with CLEAR_TOP so switching tabs never stacks copies of a
 * destination; History is pushed so Back returns to where you were.
 */
object BottomNavIntents {
    /** Settings section a Home card asks to land on (see [reflexes]). */
    const val EXTRA_SETTINGS_SECTION = "settings_section"
    const val SECTION_REFLEXES = "reflexes"

    fun chat(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_NAV_OPEN_CHAT, true)

    fun settings(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)

    /** Settings, scrolled to Reflexes — the Home candidate card's target. */
    fun reflexes(context: Context): Intent =
        settings(context).putExtra(EXTRA_SETTINGS_SECTION, SECTION_REFLEXES)

    fun history(context: Context): Intent = Intent(context, HistoryActivity::class.java)

    fun tasks(context: Context): Intent = composeHost(context, NavRoutes.TASKS)

    fun voice(context: Context): Intent = composeHost(context, NavRoutes.DICTATION)

    fun recipe(context: Context, recipeId: String): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_RECIPE_ID, recipeId)

    private fun composeHost(context: Context, destination: String): Intent =
        Intent(context, ComposeHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(NavRoutes.EXTRA_DESTINATION, destination)
}

@Composable
fun TextBottomNavigation(
    active: NavTab,
    packageName: String,
    onSelect: (NavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    Column(
        modifier
            .fillMaxWidth()
            .background(atlas.surface)
            .navigationBarsPadding()
            // The bar sits outside each screen's semantics scope, so it
            // must opt in itself or its tab selectors never reach
            // UiAutomator as resource ids (deep E2E, batch 3).
            .semantics { testTagsAsResourceId = true },
    ) {
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        // ADR 0038: scroll horizontally at large font scales so tab words never split mid-word.
        val largeFont = LocalDensity.current.fontScale >= StillwaterReadable.STACK_AT_FONT_SCALE
        val rowModifier = if (largeFont) {
            Modifier.fillMaxWidth().selectableGroup().horizontalScroll(rememberScrollState())
        } else {
            Modifier.fillMaxWidth().selectableGroup()
        }
        Row(
            rowModifier,
            horizontalArrangement = if (largeFont) {
                androidx.compose.foundation.layout.Arrangement.SpaceEvenly
            } else {
                androidx.compose.foundation.layout.Arrangement.Start
            },
        ) {
            NavTab.entries.forEach { tab ->
                NavTabItem(
                    tab = tab,
                    active = tab == active,
                    packageName = packageName,
                    onSelect = { onSelect(tab) },
                    modifier = if (largeFont) Modifier.widthIn(min = 64.dp) else Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun NavTabItem(
    tab: NavTab,
    active: Boolean,
    packageName: String,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val largeFont = LocalDensity.current.fontScale >= StillwaterReadable.STACK_AT_FONT_SCALE
    val label = stringResource(tab.labelRes())
    Column(
        modifier
            .heightIn(min = 56.dp)
            .testTag("$packageName:id/${tab.testTagSuffix()}")
            .semantics(mergeDescendants = true) {}
            .selectable(selected = active, role = Role.Tab) { onSelect() }
            .padding(horizontal = if (largeFont) space.space3 else space.space1, vertical = space.space2),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Gold means one thing here: this is where you are. The slot is
        // always reserved so labels never jump when the tab changes.
        Box(
            Modifier
                .width(22.dp)
                .height(2.dp)
                .background(if (active) atlas.accent else atlas.surface),
        )
        Text(
            text = label,
            style = type.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 14.sp),
            color = if (active) atlas.ink else atlas.inkMuted,
            textAlign = TextAlign.Center,
            maxLines = if (largeFont) 1 else 2,
            softWrap = !largeFont,
            modifier = Modifier.padding(top = space.space2),
        )
    }
}

private fun NavTab.labelRes(): Int =
    when (this) {
        NavTab.CHAT -> R.string.nav_chat
        NavTab.TASKS -> R.string.nav_tasks
        NavTab.HISTORY -> R.string.history
        NavTab.VOICE -> R.string.nav_voice
        NavTab.SETTINGS -> R.string.settings_title
    }

// History / Voice / Settings keep the selectors the E2E journeys
// already use from Home; Chat and Tasks are new destinations.
private fun NavTab.testTagSuffix(): String =
    when (this) {
        NavTab.CHAT -> "nav_chat"
        NavTab.TASKS -> "nav_tasks"
        NavTab.HISTORY -> "history_open"
        NavTab.VOICE -> "home_dictation"
        NavTab.SETTINGS -> "home_settings"
    }

/** View host for [MainActivity], which is still a Views shell. */
internal class BottomNavigationView(
    context: Context,
    private val onSelect: (NavTab) -> Unit,
) : AbstractComposeView(context) {
    private var activeTab by mutableStateOf(NavTab.CHAT)

    fun setActive(tab: NavTab) {
        activeTab = tab
    }

    @Composable
    override fun Content() {
        PocketTheme {
            TextBottomNavigation(
                active = activeTab,
                packageName = context.packageName,
                onSelect = onSelect,
            )
        }
    }
}
