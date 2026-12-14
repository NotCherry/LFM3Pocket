package com.notcherry.lfm3pocket

/** Opens one supported Android settings page without changing system settings itself. */
class SettingsPageController(launcher: Launcher?) {
    enum class Page(
        @JvmField val wireName: String,
        @JvmField val label: String,
    ) {
        WIFI("wifi", "Wi-Fi"),
        BLUETOOTH("bluetooth", "Bluetooth"),
        SOUND("sound", "sound"),
        DISPLAY("display", "display"),
        APPLICATION("application", "application"),
        ;

        companion object {
            @JvmStatic
            fun fromWireName(value: String?): Page? =
                entries.firstOrNull { it.wireName == value }
        }
    }

    fun interface Launcher {
        fun open(page: Page?)
    }

    class NoSettingsPageException : RuntimeException() {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private val launcher: Launcher = requireNotNull(launcher) { "Missing settings launcher" }

    @Suppress("TooGenericExceptionCaught")
    fun open(requestedPage: String?): AndroidActionExecutor.ActionResult {
        val page = Page.fromWireName(requestedPage)
            ?: return result(false, "UNSUPPORTED_SETTINGS_PAGE", "That Android settings page is not supported.")
        return try {
            launcher.open(page)
            result(
                true,
                "SETTINGS_OPENED",
                "Opened the ${page.label} settings page. Review and apply any changes yourself.",
            )
        } catch (_: NoSettingsPageException) {
            result(
                false,
                "SETTINGS_PAGE_UNAVAILABLE",
                "Android has no handler for the ${page.label} settings page.",
            )
        } catch (_: SecurityException) {
            result(
                false,
                "SETTINGS_OPEN_DENIED",
                "Android denied opening the ${page.label} settings page.",
            )
        } catch (_: RuntimeException) {
            result(
                false,
                "SETTINGS_OPEN_FAILED",
                "Android could not open the ${page.label} settings page.",
            )
        }
    }

    companion object {
        private fun result(
            success: Boolean,
            status: String,
            message: String,
        ): AndroidActionExecutor.ActionResult = AndroidActionExecutor.ActionResult(success, status, message)
    }
}
