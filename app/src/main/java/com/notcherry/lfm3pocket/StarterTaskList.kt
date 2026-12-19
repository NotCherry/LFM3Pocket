package com.notcherry.lfm3pocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Starter jobs as a numbered typographic list (docs/design-standards.md):
 * no icons, no chips, no cards. Numbering is the only ornament and it
 * stays muted — gold is reserved for the one primary action and the
 * active navigation mark. A missing requirement is stated in the row
 * itself, and tapping the row runs the concrete repair step instead of
 * failing silently. Used by Tasks (all jobs, no composer on that
 * screen), Home (first three), and the empty chat state (all jobs).
 */

@Composable
fun StarterTaskList(
    recipes: List<StarterRecipe>,
    environment: RecipeEnvironment,
    packageName: String,
    onRecipe: (StarterRecipe) -> Unit,
    onRepair: (RecipeRepair) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    Column(Modifier.fillMaxWidth()) {
        recipes.forEachIndexed { index, recipe ->
            if (index == 0) {
                HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
            }
            val availability = StarterRecipes.availability(recipe, environment)
            StarterTaskRow(
                number = index + 1,
                recipe = recipe,
                availability = availability,
                packageName = packageName,
                onClick = {
                    val unavailable = availability as? RecipeAvailability.Unavailable
                    if (unavailable == null) onRecipe(recipe) else onRepair(unavailable.repair)
                },
            )
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
    }
}

@Composable
private fun StarterTaskRow(
    number: Int,
    recipe: StarterRecipe,
    availability: RecipeAvailability,
    packageName: String,
    onClick: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val unavailable = availability as? RecipeAvailability.Unavailable
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button) { onClick() }
            .padding(vertical = space.space4)
            .testTag("$packageName:id/recipe_${recipe.id}"),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = number.toString().padStart(2, '0'),
            style = type.label,
            color = atlas.inkMuted,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .width(40.dp)
                .padding(top = space.space1),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(recipe.titleRes),
                style = type.body,
                color = atlas.ink,
            )
            Text(
                text = stringResource(recipe.subtitleRes),
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier.padding(top = space.space1),
            )
            if (unavailable != null) {
                Text(
                    text = stringResource(unavailableTextRes(unavailable.missing)) +
                        " · " + stringResource(repairTextRes(unavailable.repair)),
                    style = type.bodySmall,
                    color = atlas.inkSoft,
                    modifier = Modifier.padding(top = space.space2),
                )
            }
        }
        Spacer(Modifier.width(space.space3))
        Text(
            text = "›",
            style = type.body,
            color = atlas.inkMuted,
        )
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

/** Everything the list needs from the host, bundled to keep call sites lean. */
data class RecipeListDeps(
    val environment: RecipeEnvironment = RecipeEnvironment(false, false, false),
    val onRecipe: (StarterRecipe) -> Unit = {},
    val onRepair: (RecipeRepair) -> Unit = {},
)
