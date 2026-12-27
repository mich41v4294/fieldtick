package app.fieldtick.model.crash

/** What to do about crash records the user has not been told about yet. */
object CrashPrompt {
    /**
     * Show the "share a bug report?" prompt only when there is something unseen, the user has not turned it off, and
     * it has not already been shown in this process (the prompt appears once per launch).
     */
    fun shouldShow(unseenCount: Int, dontAskAgain: Boolean, shownThisProcess: Boolean): Boolean =
        unseenCount > 0 && !dontAskAgain && !shownThisProcess
}
