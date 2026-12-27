@file:Suppress("MaxLineLength") // Long localized UI readability test strings.

package com.notcherry.lfm3pocket

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Compose Settings *recipe* labels remain fully on-screen at large fontScale / narrow width /
 * Polish locale / interface-size presets. Production Settings chrome is covered by
 * [TextReadableAtScaleE2eTest] against MainActivity views; this suite also asserts Compose
 * semantics report no visual overflow.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ComposeTextReadableTest {
    @get:Rule val compose = createComposeRule()

    private val packageName = "com.notcherry.lfm3pocket"

    @Test fun settingsScreenReadableAtFontScaleTwoEnglish() {
        renderSettings(fontScale = 2f, widthDp = 320, heightDp = 1200, locale = Locale.ENGLISH)
        assertDisplayedWithoutOverflow("Settings")
        // Instant save (#555): one Saved receipt instead of Save buttons.
        assertDisplayedWithoutOverflow("Saved")
        assertDisplayedWithoutOverflow("Interface size")
        assertScrollableDisplayedWithoutOverflow(
            "Context, threads and response length are automatic. Replies run until " +
                "the model finishes or the context fills; Stop ends them anytime.",
        )
        assertScrollableDisplayedWithoutOverflow("Model")
    }

    @Test fun settingsScreenReadableAtFontScaleTwoPolish() {
        renderSettings(
            fontScale = 2f,
            widthDp = 320,
            heightDp = 1400,
            locale = Locale.forLanguageTag("pl"),
        )
        assertDisplayedWithoutOverflow("Ustawienia")
        assertDisplayedWithoutOverflow("Zapisano")
        assertDisplayedWithoutOverflow("Rozmiar interfejsu")
        assertScrollableDisplayedWithoutOverflow(
            "Kontekst, wątki i długość odpowiedzi ustawiają się automatycznie. " +
                "Odpowiedź trwa, aż model skończy albo kontekst się zapełni; " +
                "Stop przerywa ją w każdej chwili.",
        )
        assertScrollableDisplayedWithoutOverflow("Model")
    }

    @Test fun settingsScreenReadableAtSmallFont() {
        renderSettings(fontScale = 0.85f, widthDp = 411, heightDp = 800, locale = Locale.ENGLISH)
        assertDisplayedWithoutOverflow("Settings")
        assertScrollableDisplayedWithoutOverflow(
            "Context, threads and response length are automatic. Replies run until " +
                "the model finishes or the context fills; Stop ends them anytime.",
        )
        assertDisplayedWithoutOverflow("Compact")
    }

    @Test fun settingsScreenReadableAtFontScaleOnePointThree() {
        renderSettings(fontScale = 1.3f, widthDp = 360, heightDp = 1000, locale = Locale.ENGLISH)
        assertDisplayedWithoutOverflow("Settings")
        assertDisplayedWithoutOverflow("Saved")
        assertDisplayedWithoutOverflow("Default")
    }

    @Test fun settingsScreenReadableAtEachInterfaceSizePreset() {
        // One setContent; drive presets through mutable state (cannot call setContent twice).
        var scaleState: (Float) -> Unit = {}
        compose.setContent {
            var interfaceScale by remember { mutableFloatStateOf(InterfaceSize.COMPACT) }
            scaleState = { interfaceScale = it }
            renderSettingsContent(
                fontScale = 1.0f,
                widthDp = 360,
                heightDp = 800,
                locale = Locale.ENGLISH,
                interfaceScale = interfaceScale,
                onInterfaceScaleChange = { interfaceScale = it },
            )
        }
        for (scale in floatArrayOf(InterfaceSize.COMPACT, InterfaceSize.DEFAULT, InterfaceSize.LARGE)) {
            compose.runOnIdle { scaleState(scale) }
            compose.waitForIdle()
            assertDisplayedWithoutOverflow("Interface size")
            assertDisplayedWithoutOverflow("Compact")
            assertDisplayedWithoutOverflow("Default")
            assertDisplayedWithoutOverflow("Large")
            assertDisplayedWithoutOverflow("Settings")
        }
    }

    @Test fun settingsScreenReadableAtCompactInterfaceAndLargeFontPolish() {
        renderSettings(
            fontScale = 2f,
            widthDp = 320,
            heightDp = 1400,
            locale = Locale.forLanguageTag("pl"),
            interfaceScale = InterfaceSize.COMPACT,
        )
        assertDisplayedWithoutOverflow("Rozmiar interfejsu")
        assertDisplayedWithoutOverflow("Kompaktowy")
        assertDisplayedWithoutOverflow("Ustawienia")
    }

    @Test fun markdownBlocksReadableAtFontScaleTwoEnglish() {
        renderMarkdownSample(fontScale = 2f, widthDp = 320, locale = Locale.ENGLISH)
        assertScrollableDisplayedWithoutOverflow("Kotlin")
        assertScrollableDisplayedWithoutOverflow("Wrap")
        assertAllScrollableDisplayedWithoutOverflow("Copy")
        assertScrollableDisplayedWithoutOverflow("Table")
        assertScrollableDisplayedWithoutOverflow("Formula")
        assertScrollableDisplayedWithoutOverflow("Note")
    }

    @Test fun markdownBlocksReadableAtFontScaleTwoPolish() {
        renderMarkdownSample(fontScale = 2f, widthDp = 320, locale = Locale.forLanguageTag("pl"))
        assertScrollableDisplayedWithoutOverflow("Kotlin")
        assertScrollableDisplayedWithoutOverflow("Zawijaj")
        assertAllScrollableDisplayedWithoutOverflow("Kopiuj")
        assertScrollableDisplayedWithoutOverflow("Tabela")
        assertScrollableDisplayedWithoutOverflow("Wzór")
        assertScrollableDisplayedWithoutOverflow("Uwaga")
    }

    private fun renderMarkdownSample(
        fontScale: Float,
        widthDp: Int,
        locale: Locale,
    ) {
        val sample =
            """
            # Release Notes
            > [!NOTE]
            > Offline block rendering works with **bold**, `snake_case`, and ${'$'}x^2${'$'}.

            ```kotlin
            fun greet(name: String): String {
                val msg = "Hello, ${'$'}name"
                return msg
            }
            ```

            | Item | Status |
            | :--- | ---: |
            | Parser | Done |

            $$
            \frac{a + b}{c}
            $$

            - [x] Nested list
              - Sub-item
            """.trimIndent()
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.FontScale(fontScale)
                    then DeviceConfigurationOverride.ForcedSize(DpSize(widthDp.dp, 1600.dp)),
            ) {
                val configuration =
                    Configuration(LocalConfiguration.current).apply {
                        setLocale(locale)
                        this.fontScale = fontScale
                        screenWidthDp = widthDp
                        screenHeightDp = 1600
                    }
                val localized = LocalContext.current.createConfigurationContext(configuration)
                CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                    PocketTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
                            MarkdownBody(markdown = sample)
                        }
                    }
                }
            }
        }
    }

    private fun assertAllScrollableDisplayedWithoutOverflow(text: String) {
        val nodes = compose.onAllNodesWithText(text)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("expected at least one node for: $text", count > 0)
        for (idx in 0 until count) {
            val interaction = nodes[idx]
            interaction.performScrollTo()
            interaction.assertIsDisplayed()
            assertNodeUnclipped(interaction, "$text[$idx]")
        }
    }

    private fun assertDisplayedWithoutOverflow(text: String) {
        assertReadable(text, scroll = false)
    }

    private fun assertScrollableDisplayedWithoutOverflow(text: String) {
        assertReadable(text, scroll = true)
    }

    private fun assertReadable(
        text: String,
        scroll: Boolean,
    ) {
        val interaction = compose.onNodeWithText(text)
        if (scroll) interaction.performScrollTo()
        interaction.assertIsDisplayed()
        assertNodeUnclipped(interaction, text)
    }

    private fun assertNodeUnclipped(
        interaction: androidx.compose.ui.test.SemanticsNodeInteraction,
        label: String,
    ) {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = interaction.fetchSemanticsNode()
        val fetched =
            node.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(layouts)
                ?: false
        assertTrue("no TextLayoutResult for: $label", fetched && layouts.isNotEmpty())
        val layout = layouts[0]
        val nodeH = node.boundsInRoot.height
        val nodeW = node.boundsInRoot.width
        assertTrue(
            "Compose text clipped vertically: $label layoutH=${layout.size.height} nodeH=$nodeH",
            layout.size.height <= nodeH + 3f,
        )
        assertTrue(
            "Compose text clipped horizontally: $label layoutW=${layout.size.width} nodeW=$nodeW lines=${layout.lineCount}",
            layout.lineCount > 1 || layout.size.width <= nodeW + 3f,
        )
    }

    private fun renderSettings(
        fontScale: Float,
        widthDp: Int,
        heightDp: Int,
        locale: Locale,
        interfaceScale: Float = InterfaceSize.DEFAULT,
    ) {
        compose.setContent {
            renderSettingsContent(
                fontScale = fontScale,
                widthDp = widthDp,
                heightDp = heightDp,
                locale = locale,
                interfaceScale = interfaceScale,
                onInterfaceScaleChange = {},
            )
        }
    }

    @Composable
    private fun renderSettingsContent(
        fontScale: Float,
        widthDp: Int,
        heightDp: Int,
        locale: Locale,
        interfaceScale: Float,
        onInterfaceScaleChange: (Float) -> Unit,
    ) {
        DeviceConfigurationOverride(
            DeviceConfigurationOverride.FontScale(fontScale)
                then DeviceConfigurationOverride.ForcedSize(DpSize(widthDp.dp, heightDp.dp)),
        ) {
            val context = LocalContext.current
            val configuration =
                Configuration(LocalConfiguration.current).apply {
                    setLocale(locale)
                    this.fontScale = fontScale
                    screenWidthDp = widthDp
                    screenHeightDp = heightDp
                }
            val localized = context.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides configuration,
            ) {
                PocketTheme {
                    var endpoint by remember { mutableStateOf("") }
                    var search by remember { mutableStateOf(false) }
                    var size by remember(interfaceScale) { mutableFloatStateOf(interfaceScale) }
                    SettingsScreen(
                        packageName = packageName,
                        modelSummary = "Model: None selected",
                        searchEndpoint = endpoint,
                        searchEnabled = search,
                        error = null,
                        onEndpointChange = { endpoint = it },
                        onSearchEnabledChange = { search = it },
                        onSaveSearch = {},
                        modifier = Modifier.fillMaxSize(),
                        interfaceScale = size,
                        onInterfaceScaleChange = {
                            size = it
                            onInterfaceScaleChange(it)
                        },
                    )
                }
            }
        }
    }
}
