package com.nikosm.filemanager.ui

/**
 * Bridge between the video player and the activity's onUserLeaveHint: when the user presses Home
 * (or switches apps) while a video is playing, the player asks the activity to shrink into a
 * Picture-in-Picture window instead of just stopping the picture. The player registers [enter]
 * while a video is playing and clears it when it leaves.
 */
object VideoPip {
    /** Set by the player: returns true when it entered PiP. */
    @Volatile
    var enter: (() -> Boolean)? = null

    fun tryEnter(): Boolean = runCatching { enter?.invoke() == true }.getOrDefault(false)
}
