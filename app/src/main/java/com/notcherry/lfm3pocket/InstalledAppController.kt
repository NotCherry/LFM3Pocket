package com.notcherry.lfm3pocket

import java.util.regex.Pattern

/** Resolves an explicitly named, visible launcher target before requesting its launch. */
class InstalledAppController(launcher: Launcher?) {
    interface Launcher {
        fun findLaunchActivities(packageName: String?): List<LaunchTarget?>?
        fun launch(target: LaunchTarget?)
    }

    class LaunchTarget(
        @JvmField val packageName: String?,
        @JvmField val className: String?,
        @JvmField val label: String?,
    )

    class NoLaunchActivityException : RuntimeException() {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private val launcher: Launcher = launcher ?: throw IllegalArgumentException("Missing installed-app launcher")

    fun open(packageName: String?): AndroidActionExecutor.ActionResult {
        if (packageName == null || packageName.length > 255 || !PACKAGE.matcher(packageName).matches()) {
            return result(false, "INVALID_ARGUMENTS", "Expected one installed app package identifier.")
        }
        return when (val query = queryLaunchActivities(packageName)) {
            is QueryResult.Failure -> query.result
            is QueryResult.Success -> launchMatchedTarget(packageName, query.matches)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun queryLaunchActivities(packageName: String): QueryResult =
        try {
            QueryResult.Success(launcher.findLaunchActivities(packageName))
        } catch (_: SecurityException) {
            QueryResult.Failure(
                result(false, "APP_QUERY_DENIED", "Android denied access to this installed-app launch target."),
            )
        } catch (_: RuntimeException) {
            QueryResult.Failure(
                result(false, "APP_QUERY_FAILED", "Android could not inspect this installed-app launch target."),
            )
        }

    private sealed interface QueryResult {
        class Success(val matches: List<LaunchTarget?>?) : QueryResult
        class Failure(val result: AndroidActionExecutor.ActionResult) : QueryResult
    }

    @Suppress("TooGenericExceptionCaught")
    private fun launchMatchedTarget(
        packageName: String,
        matches: List<LaunchTarget?>?,
    ): AndroidActionExecutor.ActionResult {
        val target = resolveSingleTarget(packageName, matches)
            ?: return invalidMatchResult(packageName, matches)
        return try {
            launcher.launch(target)
            val label = safeLabel(target.label)
            val display = if (label.isEmpty()) packageName else "$label ($packageName)"
            result(true, "APP_OPENED", "Launch request sent for $display.")
        } catch (_: NoLaunchActivityException) {
            result(false, "APP_NOT_FOUND", "The selected app no longer has a launchable activity.")
        } catch (_: SecurityException) {
            result(false, "APP_LAUNCH_DENIED", "Android denied the request to open $packageName.")
        } catch (_: RuntimeException) {
            result(false, "APP_LAUNCH_FAILED", "Android could not open $packageName.")
        }
    }

    private fun resolveSingleTarget(packageName: String, matches: List<LaunchTarget?>?): LaunchTarget? {
        if (matches == null || matches.size != 1) return null
        val target = matches[0]
        val valid = target != null && packageName == target.packageName && !target.className.isNullOrEmpty()
        return if (valid) target else null
    }

    private fun invalidMatchResult(
        packageName: String,
        matches: List<LaunchTarget?>?,
    ): AndroidActionExecutor.ActionResult =
        if (matches != null && matches.size > 1) {
            result(
                false,
                "APP_AMBIGUOUS",
                "More than one launch activity matches package $packageName. No app was opened.",
            )
        } else {
            result(false, "APP_NOT_FOUND", "No visible launchable app matches package $packageName.")
        }

    companion object {
        private val PACKAGE: Pattern = Pattern.compile("(?:[A-Za-z][A-Za-z0-9_]*\\.)+[A-Za-z][A-Za-z0-9_]*")

        private fun safeLabel(label: String?): String {
            if (label.isNullOrEmpty()) return ""
            val safe = StringBuilder(minOf(label.length, 100))
            var i = 0
            while (i < label.length && safe.length < 100) {
                val c = label[i]
                safe.append(if (Character.isISOControl(c)) ' ' else c)
                i++
            }
            return safe.toString().trim { it <= ' ' }
        }

        private fun result(success: Boolean, status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(success, status, message)
    }
}
