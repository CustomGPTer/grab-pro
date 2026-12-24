package uk.jj.grabpro

import android.app.Notification
import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Android 14+: a user-initiated data transfer job. It is how Android expects big downloads the user asked for
 * to run in the background, and unlike a foreground service it isn't stopped after six hours a day.
 * The work itself is done by [Downloads].
 */
@RequiresApi(34)
class DownloadJob : JobService(), Downloads.Host {
    private var params: JobParameters? = null

    override fun onStartJob(p: JobParameters): Boolean {
        params = p
        setNotification(p, Downloads.NOTIF_ID, Downloads.progressNotification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        Downloads.attach(this)
        return true
    }

    override fun progress(n: Notification) {
        val p = params ?: return
        try { setNotification(p, Downloads.NOTIF_ID, n, JOB_END_NOTIFICATION_POLICY_REMOVE) } catch (_: Exception) { Downloads.post(Downloads.NOTIF_ID, n) }
    }

    override fun finished() {
        if (Downloads.host === this) Downloads.host = null
        params?.let { jobFinished(it, false) }
        params = null
    }

    /** Android stopped the job (the user stopped it from the notification shade, or the system needed to). */
    override fun onStopJob(p: JobParameters): Boolean {
        params = null
        // What was running waits in the queue: Android runs this job again when it can (the connection is back, say).
        Downloads.detach(this)
        // Ask to be run again unless the user stopped it themselves.
        return Build.VERSION.SDK_INT < 34 || p.stopReason != JobParameters.STOP_REASON_USER
    }
}
