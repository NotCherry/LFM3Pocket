package com.notcherry.lfm3pocket

import androidx.annotation.StringRes

/**
 * Starter jobs ("use-case recipes"): one-tap cards on the empty chat state
 * that turn Hanami's existing features into ready-made work. Recipes are
 * plain data in this file so a new one needs no UI changes; the card UI and
 * the action wiring only read [StarterRecipes.all].
 *
 * A recipe never bypasses the existing Approve/Reject tool cards: it only
 * prefills a prompt, opens an existing picker, or sends one ordinary chat
 * turn through the same path as the Send button.
 */

/** Input the user still has to provide after tapping the card. */
enum class RecipeInput {
    NONE,
    DOCUMENT,
    PHOTO,
    VAULT,
    TEXT,
    VOICE,
}

/** Capability that must already be in place for the recipe to run. */
enum class RecipeRequirement {
    MODEL,
    VISION,
    VAULT,
}

/** Concrete repair step offered when a requirement is missing. */
enum class RecipeRepair {
    OPEN_SETTINGS,
    CHOOSE_VAULT,
}

data class StarterRecipe(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    @StringRes val promptRes: Int,
    val icon: String,
    val input: RecipeInput,
    val requirements: Set<RecipeRequirement>,
    val sendImmediately: Boolean,
)

/** What the device currently offers; read from existing host state. */
data class RecipeEnvironment(
    val modelReady: Boolean,
    val visionReady: Boolean,
    val vaultReady: Boolean,
)

sealed interface RecipeAvailability {
    data object Ready : RecipeAvailability

    data class Unavailable(
        val missing: RecipeRequirement,
        val repair: RecipeRepair,
    ) : RecipeAvailability
}

object StarterRecipes {
    val all: List<StarterRecipe> =
        listOf(
            // Deterministic classifier + offline STT: the one starter job
            // that needs no loaded model, so it leads the empty chat.
            StarterRecipe(
                id = "voice_capture",
                titleRes = R.string.recipe_voice_title,
                subtitleRes = R.string.recipe_voice_subtitle,
                promptRes = R.string.recipe_voice_prompt,
                icon = "🎙",
                input = RecipeInput.VOICE,
                requirements = emptySet(),
                sendImmediately = false,
            ),
            StarterRecipe(
                id = "review_contract",
                titleRes = R.string.recipe_contract_title,
                subtitleRes = R.string.recipe_contract_subtitle,
                promptRes = R.string.recipe_contract_prompt,
                icon = "§",
                input = RecipeInput.DOCUMENT,
                requirements = setOf(RecipeRequirement.MODEL),
                sendImmediately = false,
            ),
            StarterRecipe(
                id = "ask_vault",
                titleRes = R.string.recipe_vault_title,
                subtitleRes = R.string.recipe_vault_subtitle,
                promptRes = R.string.recipe_vault_prompt,
                icon = "⌂",
                input = RecipeInput.VAULT,
                requirements = setOf(RecipeRequirement.MODEL, RecipeRequirement.VAULT),
                sendImmediately = false,
            ),
            StarterRecipe(
                id = "menu_abroad",
                titleRes = R.string.recipe_menu_title,
                subtitleRes = R.string.recipe_menu_subtitle,
                promptRes = R.string.recipe_menu_prompt,
                icon = "◉",
                input = RecipeInput.PHOTO,
                requirements = setOf(RecipeRequirement.MODEL, RecipeRequirement.VISION),
                sendImmediately = false,
            ),
            StarterRecipe(
                id = "meeting_notes",
                titleRes = R.string.recipe_meeting_title,
                subtitleRes = R.string.recipe_meeting_subtitle,
                promptRes = R.string.recipe_meeting_prompt,
                icon = "✎",
                input = RecipeInput.TEXT,
                requirements = setOf(RecipeRequirement.MODEL),
                sendImmediately = false,
            ),
            StarterRecipe(
                id = "airplane_check",
                titleRes = R.string.recipe_airplane_title,
                subtitleRes = R.string.recipe_airplane_subtitle,
                promptRes = R.string.recipe_airplane_prompt,
                icon = "✈",
                input = RecipeInput.NONE,
                requirements = setOf(RecipeRequirement.MODEL),
                sendImmediately = true,
            ),
        )

    fun byId(id: String): StarterRecipe? = all.firstOrNull { it.id == id }

    /**
     * First missing requirement wins, in MODEL → VISION → VAULT order, so
     * the repair step always fixes the earliest blocker (no point choosing
     * a vault before a model can answer).
     */
    fun availability(
        recipe: StarterRecipe,
        env: RecipeEnvironment,
    ): RecipeAvailability {
        val missing =
            RecipeRequirement.entries.firstOrNull { requirement ->
                requirement in recipe.requirements && !isMet(requirement, env)
            }
        return if (missing == null) {
            RecipeAvailability.Ready
        } else {
            RecipeAvailability.Unavailable(missing, repairFor(missing))
        }
    }

    private fun isMet(
        requirement: RecipeRequirement,
        env: RecipeEnvironment,
    ): Boolean =
        when (requirement) {
            RecipeRequirement.MODEL -> env.modelReady
            RecipeRequirement.VISION -> env.visionReady
            RecipeRequirement.VAULT -> env.vaultReady
        }

    private fun repairFor(missing: RecipeRequirement): RecipeRepair =
        when (missing) {
            RecipeRequirement.MODEL, RecipeRequirement.VISION -> RecipeRepair.OPEN_SETTINGS
            RecipeRequirement.VAULT -> RecipeRepair.CHOOSE_VAULT
        }
}
