package uk.jj.grabpro

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/**
 * Keeps downloads running with the screen off on phones before Android 14, or when Android refuses the
 * transfer job ([DownloadJob]). The work itself is done by [Downloads].
 */
class DownloadService : Service(), Downloads.Host {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(Downloads.NOTIF_ID, Downloads.progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {
            // Android can refuse (e.g. its daily background allowance is used up). Carry on while the app is open.
            Log.w(App.TAG, "could not enter foreground: ${e.message}")
        }
        Downloads.host = this
        Downloads.pump()
        return START_NOT_STICKY
    }

    override fun progress(n: Notification) = Downloads.post(Downloads.NOTIF_ID, n)

    override fun finished() {
        if (Downloads.host === this) Downloads.host = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15+ caps this kind of background work at 6 hours a day. Park what is running; it resumes on next open. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.park()
        Downloads.post(
            Downloads.NOTIF_ID + 1,
            android.app.Notification.Builder(this, App.CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Downloads paused")
                .setContentText("Android paused your downloads (daily background limit). Open Grab Pro to carry on.")
                .setAutoCancel(true)
                .build(),
        )
        finished()
    }

    override fun onDestroy() {
        if (Downloads.host === this) Downloads.host = null
        super.onDestroy()
    }
}
