package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Regression contract for #535: after the vault folder grant the banner
 * updated but the ask_vault starter card stayed "vault not connected",
 * because the grant path never repainted the recipe environment. The
 * workspace section must notify the host after storing/clearing the
 * target, and the host must wire that to updateControls() (the only
 * setRecipeEnvironment caller, which re-reads workspaceTreeUri()).
 */
class WorkspaceRecipeRefreshContractTest {
    @Test
    fun vaultCardFlipsToReadyWhenVaultBecomesReady() {
        val recipe = StarterRecipes.byId("ask_vault") ?: error("missing ask_vault recipe")
        val beforeGrant = RecipeEnvironment(modelReady = true, visionReady = true, vaultReady = false)
        val afterGrant = beforeGrant.copy(vaultReady = true)
        assertEquals(
            RecipeAvailability.Unavailable(RecipeRequirement.VAULT, RecipeRepair.CHOOSE_VAULT),
            StarterRecipes.availability(recipe, beforeGrant),
        )
        assertEquals(RecipeAvailability.Ready, StarterRecipes.availability(recipe, afterGrant))
    }

    @Test
    fun folderGrantAndClearNotifyHostAfterStoringTarget() {
        val section = readMain("WorkspaceSettingsSection.kt")
        assertNotifiesAfterStore(section, "fun onFolderPicked(")
        assertNotifiesAfterStore(section, "private fun clearWorkspace()")
    }

    @Test
    fun hostWiresWorkspaceChangeToRecipeEnvironmentRefresh() {
        val builder = readMain("MainActivityUiBuilder.kt")
        val depsStart = builder.indexOf("WorkspaceSettingsSection.Deps(")
        assertTrue("WorkspaceSettingsSection.Deps construction missing", depsStart >= 0)
        val depsEnd = builder.indexOf("host.workspaceSettingsSection.mount", depsStart)
        assertTrue("workspace section mount missing after Deps", depsEnd > depsStart)
        val deps = builder.substring(depsStart, depsEnd)
        assertTrue(
            "workspace change must repaint via host.updateControls()",
            deps.contains("Runnable { host.updateControls() }"),
        )
        assertTrue(
            "updateControls must derive vaultReady from the stored workspace URI",
            builder.contains("vaultReady = RuntimePreferences(host).workspaceTreeUri().isNotBlank()"),
        )
    }

    private fun assertNotifiesAfterStore(source: String, functionMarker: String) {
        val start = source.indexOf(functionMarker)
        assertTrue("$functionMarker missing", start >= 0)
        val body = source.substring(start)
        val stored = body.indexOf("setWorkspaceTarget(")
        val notified = body.indexOf("deps.onWorkspaceChanged.run()")
        assertTrue("$functionMarker must store the workspace target", stored >= 0)
        assertTrue(
            "$functionMarker must notify onWorkspaceChanged after storing the target",
            notified > stored,
        )
    }

    private fun readMain(fileName: String): String =
        repoRoot()
            .resolve("app/src/main/java/com/notcherry/lfm3pocket/$fileName")
            .toFile()
            .readText()

    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (!Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        return dir
    }
}
