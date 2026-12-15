package com.notcherry.lfm3pocket

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.util.function.Consumer

/**
 * Queries device calendars via [CalendarContract] and shows the write-target picker
 * dialog outside [MainActivity] (#322).
 */
internal class CalendarPickerHelper(private val deps: Deps) {
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val requestReadCalendarPermission: Runnable,
        @JvmField val setChatStatus: Consumer<CharSequence>,
        @JvmField val refreshCalendarPickerStatus: Runnable,
    )

    fun pickCalendarTarget() {
        if (!hasCalendarPermissions()) {
            deps.requestReadCalendarPermission.run()
            return
        }
        showCalendarPickerDialog()
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted && hasCalendarPermissions()) {
            showCalendarPickerDialog()
        } else {
            deps.setChatStatus.accept(deps.activity.getString(R.string.calendar_permission_needed))
        }
        deps.refreshCalendarPickerStatus.run()
    }

    private fun hasCalendarPermissions(): Boolean =
        deps.activity.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED &&
            deps.activity.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    private fun showCalendarPickerDialog() {
        if (deps.activity.checkSelfPermission(Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            deps.setChatStatus.accept(deps.activity.getString(R.string.calendar_permission_needed))
            return
        }
        val ids = ArrayList<String>()
        val labels = ArrayList<String>()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE,
        )
        val writableSelection = CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= ? AND " +
            CalendarContract.Calendars.VISIBLE + " = 1"
        val writableArgs = arrayOf(
            CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString(),
        )
        try {
            deps.activity.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                writableSelection,
                writableArgs,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC",
            )?.use { cursor ->
                collectCalendars(cursor, ids, labels)
            }
        } catch (e: SecurityException) {
            deps.setChatStatus.accept(deps.activity.getString(R.string.calendar_permission_needed))
            deps.refreshCalendarPickerStatus.run()
            return
        } catch (ignored: Exception) {
            // Fall through to empty-state handling.
        }
        if (ids.isEmpty()) {
            deps.setChatStatus.accept(deps.activity.getString(R.string.calendar_no_writable_calendars))
            return
        }
        val items: Array<CharSequence> = labels.toTypedArray()
        StillwaterUi.showDialog(
            AlertDialog.Builder(deps.activity)
                .setTitle(R.string.calendar_pick_title)
                .setItems(items) { _, which ->
                    if (which < 0 || which >= ids.size) return@setItems
                    RuntimePreferences(deps.activity)
                        .setCalendarWriteTarget(ids[which], labels[which])
                    deps.refreshCalendarPickerStatus.run()
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    companion object {
        private fun collectCalendars(
            cursor: android.database.Cursor?,
            ids: ArrayList<String>,
            labels: ArrayList<String>,
        ) {
            if (cursor == null) return
            val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
            val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
            val accountIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getString(idIdx) else null
                if (id == null || id.trim { it <= ' ' }.isEmpty()) continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val account = if (accountIdx >= 0) cursor.getString(accountIdx) else null
                var label = if (name == null || name.trim { it <= ' ' }.isEmpty()) {
                    id
                } else {
                    name.trim { it <= ' ' }
                }
                if (account != null && account.trim { it <= ' ' }.isNotEmpty() && account != name) {
                    label = label + " (" + account.trim { it <= ' ' } + ")"
                }
                ids.add(id.trim { it <= ' ' })
                labels.add(label)
            }
        }
    }
}
