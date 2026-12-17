package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Starter jobs: catalog shape and availability/repair mapping. */
class StarterRecipeTest {
    private val ready = RecipeEnvironment(modelReady = true, visionReady = true, vaultReady = true)
    private val nothing = RecipeEnvironment(modelReady = false, visionReady = false, vaultReady = false)

    private fun recipe(id: String): StarterRecipe =
        StarterRecipes.byId(id) ?: error("missing recipe $id")

    @Test
    fun catalogHasSixUniqueRecipesInDemoOrder() {
        assertEquals(
            listOf(
                "voice_capture", "review_contract", "ask_vault",
                "menu_abroad", "meeting_notes", "airplane_check",
            ),
            StarterRecipes.all.map { it.id },
        )
        assertEquals(6, StarterRecipes.all.map { it.titleRes }.toSet().size)
        assertNull(StarterRecipes.byId("nope"))
    }

    @Test
    fun everyRecipeNeedsAModelExceptVoiceCapture() {
        // Voice capture is deterministic (offline STT + classifier), so it
        // is the one starter job that works before any model is loaded.
        assertTrue(
            StarterRecipes.all.filter { it.id != "voice_capture" }
                .all { RecipeRequirement.MODEL in it.requirements },
        )
        assertTrue(recipe("voice_capture").requirements.isEmpty())
        assertEquals(RecipeInput.VOICE, recipe("voice_capture").input)
        assertEquals(
            listOf("airplane_check"),
            StarterRecipes.all.filter { it.sendImmediately }.map { it.id },
        )
        assertEquals(RecipeInput.NONE, recipe("airplane_check").input)
    }

    @Test
    fun inputStepsMatchExistingFeatures() {
        assertEquals(RecipeInput.DOCUMENT, recipe("review_contract").input)
        assertEquals(RecipeInput.VAULT, recipe("ask_vault").input)
        assertEquals(RecipeInput.PHOTO, recipe("menu_abroad").input)
        assertEquals(RecipeInput.TEXT, recipe("meeting_notes").input)
    }

    @Test
    fun allReadyWhenEnvironmentIsComplete() {
        StarterRecipes.all.forEach { recipe ->
            assertEquals(RecipeAvailability.Ready, StarterRecipes.availability(recipe, ready))
        }
    }

    @Test
    fun missingModelIsFirstBlockerExceptVoiceCapture() {
        StarterRecipes.all.filter { it.id != "voice_capture" }.forEach { recipe ->
            assertEquals(
                RecipeAvailability.Unavailable(RecipeRequirement.MODEL, RecipeRepair.OPEN_SETTINGS),
                StarterRecipes.availability(recipe, nothing),
            )
        }
        assertEquals(
            RecipeAvailability.Ready,
            StarterRecipes.availability(recipe("voice_capture"), nothing),
        )
    }

    @Test
    fun menuWithoutVisionOffersSettingsRepair() {
        val env = RecipeEnvironment(modelReady = true, visionReady = false, vaultReady = true)
        assertEquals(
            RecipeAvailability.Unavailable(RecipeRequirement.VISION, RecipeRepair.OPEN_SETTINGS),
            StarterRecipes.availability(recipe("menu_abroad"), env),
        )
        // Vision only gates the menu job, not the text jobs.
        assertEquals(RecipeAvailability.Ready, StarterRecipes.availability(recipe("review_contract"), env))
    }

    @Test
    fun vaultWithoutFolderOffersChooseVaultRepair() {
        val env = RecipeEnvironment(modelReady = true, visionReady = true, vaultReady = false)
        assertEquals(
            RecipeAvailability.Unavailable(RecipeRequirement.VAULT, RecipeRepair.CHOOSE_VAULT),
            StarterRecipes.availability(recipe("ask_vault"), env),
        )
        assertEquals(RecipeAvailability.Ready, StarterRecipes.availability(recipe("meeting_notes"), env))
    }
}
