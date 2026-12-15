package com.notcherry.lfm3pocket

/** Dispatches only concrete actions implemented in this build; all other allowlisted tools fail closed. */
internal class AndroidToolsExecutor @JvmOverloads constructor(
    flashlight: AndroidActionExecutor?,
    volume: AndroidActionExecutor?,
    timer: AndroidActionExecutor?,
    alarm: AndroidActionExecutor?,
    application: AndroidActionExecutor?,
    settings: AndroidActionExecutor?,
    text: AndroidActionExecutor?,
    builtins: AndroidActionExecutor? = DISABLED,
    notifications: AndroidActionExecutor? = DISABLED,
    reminder: AndroidActionExecutor? = DISABLED,
    message: AndroidActionExecutor? = DISABLED,
    calendar: AndroidActionExecutor? = DISABLED,
    workspace: AndroidActionExecutor? = DISABLED,
    contacts: AndroidActionExecutor? = DISABLED,
) : AndroidActionExecutor {
    private val flashlight: AndroidActionExecutor
    private val volume: AndroidActionExecutor
    private val timer: AndroidActionExecutor
    private val alarm: AndroidActionExecutor
    private val application: AndroidActionExecutor
    private val settings: AndroidActionExecutor
    private val text: AndroidActionExecutor
    private val builtins: AndroidActionExecutor
    private val notifications: AndroidActionExecutor
    private val reminder: AndroidActionExecutor
    private val message: AndroidActionExecutor
    private val calendar: AndroidActionExecutor
    private val workspace: AndroidActionExecutor
    private val contacts: AndroidActionExecutor

    init {
        this.flashlight = flashlight ?: throw IllegalArgumentException("Missing action executor")
        this.volume = volume ?: throw IllegalArgumentException("Missing action executor")
        this.timer = timer ?: throw IllegalArgumentException("Missing action executor")
        this.alarm = alarm ?: throw IllegalArgumentException("Missing action executor")
        this.application = application ?: throw IllegalArgumentException("Missing action executor")
        this.settings = settings ?: throw IllegalArgumentException("Missing action executor")
        this.text = text ?: throw IllegalArgumentException("Missing action executor")
        this.builtins = builtins ?: throw IllegalArgumentException("Missing action executor")
        this.notifications = notifications ?: throw IllegalArgumentException("Missing action executor")
        this.reminder = reminder ?: throw IllegalArgumentException("Missing action executor")
        this.message = message ?: throw IllegalArgumentException("Missing action executor")
        this.calendar = calendar ?: throw IllegalArgumentException("Missing action executor")
        this.workspace = workspace ?: throw IllegalArgumentException("Missing action executor")
        this.contacts = contacts ?: throw IllegalArgumentException("Missing action executor")
    }

    override fun execute(
        approvedToolName: String?,
        arguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult = when (approvedToolName) {
        "toggle_flashlight" -> flashlight.execute(approvedToolName, arguments)
        "set_volume" -> volume.execute(approvedToolName, arguments)
        "set_timer" -> timer.execute(approvedToolName, arguments)
        "set_reminder" -> reminder.execute(approvedToolName, arguments)
        "set_alarm", "show_alarms" -> alarm.execute(approvedToolName, arguments)
        "open_application" -> application.execute(approvedToolName, arguments)
        "open_settings" -> settings.execute(approvedToolName, arguments)
        "copy_text", "share_text" -> text.execute(approvedToolName, arguments)
        "draft_message", "send_message" -> message.execute(approvedToolName, arguments)
        "current_time", "calculator", "unit_convert", "weather", "web_search" ->
            builtins.execute(approvedToolName, arguments)
        "list_notifications" -> notifications.execute(approvedToolName, arguments)
        "list_events", "create_event", "update_event", "delete_event" ->
            calendar.execute(approvedToolName, arguments)
        "fs_list", "fs_search", "fs_read", "note_create", "fs_write", "fs_append",
        "fs_edit", "fs_delete" -> workspace.execute(approvedToolName, arguments)
        "lookup_contact" -> contacts.execute(approvedToolName, arguments)
        else -> AndroidActionExecutor.ActionResult(
            false,
            "UNKNOWN_TOOL",
            "This Android action is not enabled.",
        )
    }

    companion object {
        private val DISABLED = AndroidActionExecutor { _, _ ->
            AndroidActionExecutor.ActionResult(
                false,
                "UNKNOWN_TOOL",
                "This Android action is not enabled.",
            )
        }
    }
}
