package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Test

/** Starter job tap mapping: input step → host action, draft shaping. */
class MainRecipeActionsTest {
    private fun recipe(id: String): StarterRecipe =
        StarterRecipes.byId(id) ?: error("missing recipe $id")

    @Test
    fun contractOpensDocumentPickerWithPrefilledPrompt() {
        assertEquals(RecipeAction.PREFILL_AND_PICK_DOCUMENT, recipeActionFor(recipe("review_contract")))
        assertEquals("P", recipeDraftText("P", recipe("review_contract")))
    }

    @Test
    fun menuOpensCameraWithPrefilledPrompt() {
        assertEquals(RecipeAction.PREFILL_AND_TAKE_PHOTO, recipeActionFor(recipe("menu_abroad")))
        assertEquals("P", recipeDraftText("P", recipe("menu_abroad")))
    }

    @Test
    fun vaultAndMeetingPrefillWithRoomForUserText() {
        assertEquals(RecipeAction.PREFILL, recipeActionFor(recipe("ask_vault")))
        assertEquals("P ", recipeDraftText("P", recipe("ask_vault")))
        assertEquals(RecipeAction.PREFILL, recipeActionFor(recipe("meeting_notes")))
        assertEquals("P\n\n", recipeDraftText("P", recipe("meeting_notes")))
    }

    @Test
    fun voiceCaptureStartsRecordingFlow() {
        assertEquals(RecipeAction.VOICE_CAPTURE, recipeActionFor(recipe("voice_capture")))
    }

    @Test
    fun airplaneSendsImmediatelyWithoutInputStep() {
        assertEquals(RecipeAction.SEND_NOW, recipeActionFor(recipe("airplane_check")))
    }
}
