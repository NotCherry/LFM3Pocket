package com.notcherry.lfm3pocket

/**
 * Starter job taps for [MainActivity]. A recipe only prefills the composer,
 * opens an existing picker/camera, or sends one ordinary turn through
 * [MainActivity.send] — the same path as the Send button, so tool
 * Approve/Reject cards and attachment handling are never bypassed.
 */
internal class MainRecipeActions(
    private val host: MainActivity,
) {
    fun onRecipe(recipe: StarterRecipe) {
        if (host.isBusy() || host.chatPanel == null) return
        val prompt = host.getString(recipe.promptRes)
        when (recipeActionFor(recipe)) {
            RecipeAction.SEND_NOW -> sendOffline(prompt)
            RecipeAction.PREFILL_AND_PICK_DOCUMENT -> {
                host.chatPanel.setRecipeDraft(recipeDraftText(prompt, recipe))
                host.pickDocument()
            }
            RecipeAction.PREFILL_AND_TAKE_PHOTO -> {
                host.chatPanel.setRecipeDraft(recipeDraftText(prompt, recipe))
                host.takePhoto()
            }
            RecipeAction.PREFILL -> host.chatPanel.setRecipeDraft(recipeDraftText(prompt, recipe))
            RecipeAction.VOICE_CAPTURE -> host.startVoiceCapture()
        }
    }

    fun onRepair(repair: RecipeRepair) {
        when (repair) {
            RecipeRepair.OPEN_SETTINGS -> host.setSettingsOpen(true)
            RecipeRepair.CHOOSE_VAULT -> host.pickWorkspaceFolder()
        }
    }

    /**
     * Airplane Mode check must prove the offline path even if the user left
     * web search on: suppress search for this one synchronous submission,
     * then restore the toggle exactly as it was.
     */
    private fun sendOffline(prompt: String) {
        val searchWasEnabled = host.searchEnabled
        host.searchEnabled = false
        try {
            host.send(prompt)
        } finally {
            host.searchEnabled = searchWasEnabled
        }
    }
}

internal enum class RecipeAction {
    PREFILL,
    VOICE_CAPTURE,
    PREFILL_AND_PICK_DOCUMENT,
    PREFILL_AND_TAKE_PHOTO,
    SEND_NOW,
}

internal fun recipeActionFor(recipe: StarterRecipe): RecipeAction =
    when {
        recipe.sendImmediately -> RecipeAction.SEND_NOW
        recipe.input == RecipeInput.DOCUMENT -> RecipeAction.PREFILL_AND_PICK_DOCUMENT
        recipe.input == RecipeInput.PHOTO -> RecipeAction.PREFILL_AND_TAKE_PHOTO
        recipe.input == RecipeInput.VOICE -> RecipeAction.VOICE_CAPTURE
        else -> RecipeAction.PREFILL
    }

/** Draft text with room for the user's own words where the recipe needs them. */
internal fun recipeDraftText(
    prompt: String,
    recipe: StarterRecipe,
): String =
    when (recipe.input) {
        RecipeInput.VAULT -> "$prompt "
        RecipeInput.TEXT -> "$prompt\n\n"
        else -> prompt
    }
