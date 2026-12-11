package com.walkman.offline.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken

/** Internal callers use a UID-authenticated MediaController, never a public start-service action. */
object PlaybackCommandDispatcher {
    fun dispatch(context: Context, action: String) {
        val app=context.applicationContext
        val future=MediaController.Builder(app,SessionToken(app,ComponentName(app,WalkmanPlaybackService::class.java))).buildAsync()
        future.addListener({
            try {
                val controller=future.get()
                val result=controller.sendCustomCommand(SessionCommand(WalkmanPlaybackService.CMD_TRANSPORT,Bundle.EMPTY),Bundle().apply { putString("action",action) })
                result.addListener({ MediaController.releaseFuture(future) },ContextCompat.getMainExecutor(app))
            } catch (_: Exception) { MediaController.releaseFuture(future) }
        },ContextCompat.getMainExecutor(app))
    }
}
