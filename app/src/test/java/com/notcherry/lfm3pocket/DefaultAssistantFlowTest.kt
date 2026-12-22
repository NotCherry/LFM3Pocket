package com.notcherry.lfm3pocket

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Regression gate for "Set as default assistant does nothing at all".
 *
 * ROLE_ASSISTANT is `requestable="false"` in PermissionController, so a
 * role-request intent finishes instantly without UI. The settings flow must
 * open the system picker screens instead, closest first.
 */
class DefaultAssistantFlowTest {
    @Test
    fun settingsActionsOpenSystemPickerClosestFirst() {
        assertEquals(
            listOf(
                Settings.ACTION_VOICE_INPUT_SETTINGS,
                Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                Settings.ACTION_SETTINGS,
            ),
            DefaultAssistantFlow.settingsActions(),
        )
    }

    @Test
    fun settingsActionsNeverRequestTheRoleDirectly() {
        // android.app.role.action.REQUEST_ROLE is what
        // RoleManager.createRequestRoleIntent fires; for ROLE_ASSISTANT it
        // is a silent no-op and must never come back.
        assertFalse(
            DefaultAssistantFlow.settingsActions()
                .any { it.contains("REQUEST_ROLE", ignoreCase = true) },
        )
    }
}
