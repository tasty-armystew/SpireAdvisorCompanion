package com.spireadvisor.companion

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder

/**
 * Bind-only service that lets a game launcher keep this app alive.
 *
 * The inference server runs as a foreground service (oom_score_adj 200), which
 * Android still reaps before the game when memory runs out. A launcher that
 * supports the BIND_HELPER contract binds here while the game is on screen,
 * which raises this whole process to roughly "visible" priority.
 *
 * It carries no API: the binder is empty and no start commands are handled, so
 * exporting it gives other apps nothing to call.
 */
class PriorityAnchorService : Service() {
    private val binder = Binder()

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        /** Contract action declared in the manifest; launchers discover the service through it. */
        const val ACTION_BIND_HELPER = "com.game.sts2launcher.modmanager.action.BIND_HELPER"
    }
}
