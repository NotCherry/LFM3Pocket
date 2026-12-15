package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Android adapter limited to apps with visible MAIN/LAUNCHER activities. */
class AndroidInstalledAppLauncher(context: Context?) : InstalledAppController.Launcher {
    private val context: Context?
    private val packageManager: PackageManager?

    init {
        var resolvedContext = context
        var resolvedPackageManager: PackageManager? = null
        if (context != null) {
            @Suppress("TooGenericExceptionCaught")
            try {
                val applicationContext = context.applicationContext
                resolvedContext = applicationContext ?: context
                resolvedPackageManager = resolvedContext.packageManager
            } catch (_: RuntimeException) {
                // Keep dependency-factory contract tests and unattached previews fail-closed.
            }
        }
        this.context = resolvedContext
        this.packageManager = resolvedPackageManager
    }

    override fun findLaunchActivities(packageName: String?): List<InstalledAppController.LaunchTarget> {
        val pm = checkNotNull(packageManager) { "Android package manager is unavailable" }
        val query = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(packageName)
        val resolved = pm.queryIntentActivities(query, 0)
        val targets = ArrayList<InstalledAppController.LaunchTarget>()
        if (resolved == null) return targets
        for (info in resolved) {
            val activityInfo = info.activityInfo
            val activityName = activityInfo?.name
            if (activityInfo != null && packageName == activityInfo.packageName && !activityName.isNullOrEmpty()) {
                val loadedLabel = info.loadLabel(pm)
                targets.add(
                    InstalledAppController.LaunchTarget(
                        activityInfo.packageName,
                        activityName,
                        loadedLabel?.toString() ?: "",
                    ),
                )
            }
        }
        return targets
    }

    override fun launch(target: InstalledAppController.LaunchTarget?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        val launchTarget = requireNotNull(target) { "Launch target is unavailable" }
        val pkg = requireNotNull(launchTarget.packageName) { "Launch target package is unavailable" }
        val cls = requireNotNull(launchTarget.className) { "Launch target class is unavailable" }
        try {
            currentContext.startActivity(createIntent(pkg, cls))
        } catch (_: ActivityNotFoundException) {
            throw InstalledAppController.NoLaunchActivityException()
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(packageName: String, className: String): Intent =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(packageName, className))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
