package com.g1ya777.mmeslay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/** Keeps recording and transcribing alive while the screen is off or another app is open. */
class RecorderService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as App
        if (intent?.action == STOP) {
            app.job?.stop()
            return START_NOT_STICKY
        }
        val job = app.job
        if (job == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val fromFile = job.session.fromFile
        try {
            foreground(notification(fromFile), fromFile)
        } catch (e: RuntimeException) { // Android refuses when the app is no longer visible
            Log.e("RecorderService", "Could not start", e)
            app.job = null
            job.session.message = R.string.error_microphone
            job.session.phase = if (job.session.text.isBlank()) Phase.IDLE else Phase.DONE
            app.changed()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mmeslay:job").apply { acquire(12 * 60 * 60 * 1000L) }
        job.start {
            if (wake.isHeld) wake.release()
            // A new job may have started in the meantime; stopSelf(startId) then does nothing.
            if (app.job == null) stopForeground(true)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun foreground(n: Notification, fromFile: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, if (fromFile) TYPE_DATA_SYNC else TYPE_MICROPHONE)
        else startForeground(ID, n)
    }

    private fun notification(fromFile: Boolean): Notification {
        val builder = Notification.Builder(this)
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(CHANNEL, getString(R.string.channel), 2) // IMPORTANCE_LOW
            manager.createNotificationChannel(channel)
            builder.setChannelId(CHANNEL)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        builder.setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(if (fromFile) R.string.notify_file else R.string.notify_recording))
            .setContentText(getString(R.string.notify_open))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .setOngoing(true)
        if (!fromFile) {
            val stop = PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(STOP), flags)
            @Suppress("DEPRECATION")
            builder.addAction(R.drawable.ic_stop, getString(R.string.stop), stop)
        }
        return builder.build()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "recording"
        private const val STOP = "stop"
        private const val TYPE_DATA_SYNC = 1
        private const val TYPE_MICROPHONE = 128

        /** Starts a new recording, continues a stopped one, or transcribes [uri]. */
        fun start(app: App, session: Session, uri: Uri? = null, fileName: String? = null) {
            if (app.job != null) return
            if (uri != null) {
                session.clear()
                session.fromFile = true
                session.fileName = fileName
                session.phase = Phase.FINISHING
            } else {
                session.phase = Phase.RECORDING
            }
            app.job = Job(app, session, uri)
            val intent = Intent(app, RecorderService::class.java)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
            app.changed()
        }
    }
}
