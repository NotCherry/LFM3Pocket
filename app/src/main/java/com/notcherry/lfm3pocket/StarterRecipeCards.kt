package com.notcherry.lfm3pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Starter job cards on the empty chat state. Title is the job, subtitle is
 * the outcome. An unavailable recipe stays visible and tappable: it shows
 * what is missing and the concrete repair step instead of failing silently.
 */
@Composable
fun StarterRecipeCards(
    packageName: String,
    deps: RecipeCardsDeps,
) {
    val type = MaterialTheme.atlasTypography
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    Text(
        text = stringResource(R.string.recipe_heading),
        style = type.label,
        color = atlas.accent,
    )
    Spacer(Modifier.height(space.space2))
    Column(verticalArrangement = Arrangement.spacedBy(space.space2)) {
        StarterRecipes.all.forEach { recipe ->
            StarterRecipeCard(
                packageName = packageName,
                recipe = recipe,
                availability = StarterRecipes.availability(recipe, deps.environment),
                onRecipe = deps.onRecipe,
                onRepair = deps.onRepair,
            )
        }
    }
}

@Composable
private fun StarterRecipeCard(
    packageName: String,
    recipe: StarterRecipe,
    availability: RecipeAvailability,
    onRecipe: (StarterRecipe) -> Unit,
    onRepair: (RecipeRepair) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val unavailable = availability as? RecipeAvailability.Unavailable
    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
            .clickable {
                if (unavailable == null) onRecipe(recipe) else onRepair(unavailable.repair)
            }
            .padding(horizontal = space.space4, vertical = space.space3)
            .testTag("$packageName:id/recipe_${recipe.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(recipe.icon, style = type.mono, color = atlas.accent)
            Spacer(Modifier.width(space.space3))
            Column {
                Text(stringResource(recipe.titleRes), style = type.body, color = atlas.ink)
                Text(
                    stringResource(recipe.subtitleRes),
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        if (unavailable != null) {
            Spacer(Modifier.height(space.space2))
            Text(
                stringResource(unavailableTextRes(unavailable.missing)),
                style = type.bodySmall,
                color = atlas.inkSoft,
            )
            TextButton(
                onClick = { onRepair(unavailable.repair) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("$packageName:id/recipe_repair_${recipe.id}"),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(stringResource(repairTextRes(unavailable.repair)), style = type.bodySmall)
            }
        }
    }
}

private fun unavailableTextRes(missing: RecipeRequirement): Int =
    when (missing) {
        RecipeRequirement.MODEL -> R.string.recipe_unavailable_no_model
        RecipeRequirement.VISION -> R.string.recipe_unavailable_no_vision
        RecipeRequirement.VAULT -> R.string.recipe_unavailable_no_vault
    }

private fun repairTextRes(repair: RecipeRepair): Int =
    when (repair) {
        RecipeRepair.OPEN_SETTINGS -> R.string.recipe_repair_open_settings
        RecipeRepair.CHOOSE_VAULT -> R.string.recipe_repair_choose_vault
    }

/** Everything the cards need from the host, bundled to keep call sites lean. */
data class RecipeCardsDeps(
    val environment: RecipeEnvironment = RecipeEnvironment(false, false, false),
    val onRecipe: (StarterRecipe) -> Unit = {},
    val onRepair: (RecipeRepair) -> Unit = {},
)

