package uk.jj.grabpro

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val started = System.currentTimeMillis()
        Prefs.init(this)
        AppLock.init(this)             // the app lock and vault key; locked straight away if the lock is on
        Places.init(this)              // shortcuts and history
        DownloadStore.init(this)       // saved queue and history; interrupted downloads go back in the queue
        Downloads.init(this)
        AdBlock.init(this)             // blocking lists: the built-in copy now, a fresher one from GitHub once a day
        YouTubeAds.init(this)          // advert rules: the built-in copy now, a newer one once a day
        Subs.init(this)                // followed channels and playlists
        Shelves.init(this)             // the library's collections
        uk.jj.grabpro.edit.EditWork.init(this)
        Subs.schedule(this)            // only scheduled while there is a subscription
        thread(isDaemon = true) { uk.jj.grabpro.edit.EditWork.cleanUp(this) }
        // Home-screen widgets follow the download list, at most every second and a half.
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            DownloadStore.tasks.sample(1500).collect { QuickWays.refresh(this@App, force = true) }
        }
        applyTheme(this)

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads in progress", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))

        // Wi-Fi back, charger in or VPN back: carry on with whatever was waiting.
        Net.init(this, onChange = {
            if (DownloadStore.tasks.value.any { it.status == Status.QUEUED }) Downloads.kick(this)
        }, onVpnLost = {
            if (Prefs.vpnPause.value && DownloadStore.tasks.value.any { it.status == Status.RUNNING }) {
                Downloads.park()
                Downloads.post(
                    Downloads.NOTIF_ID + 2,
                    NotificationCompat.Builder(this, CHANNEL_DONE).setSmallIcon(R.drawable.ic_vpn)
                        .setContentTitle("Downloads paused: VPN dropped")
                        .setContentText("They carry on by themselves when your VPN is back.")
                        .setAutoCancel(true).build(),
                )
            }
        })

        Downloads.watchRules(this)     // Wi-Fi only, charging only and the rest are kept to while downloads run

        // Unpack the download engine off the main thread, then run the once-a-day update check.
        Yt.start(this) {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
            try { Aria2c.getInstance().init(this) } catch (e: Throwable) { Log.w(TAG, "aria2c: ${e.message}") }
        }

        // Cookie hand-off files are deleted straight after use; clear any left behind by a crash.
        thread(isDaemon = true) {
            cacheDir.listFiles { f: File -> f.name.startsWith("ck-") }?.forEach { it.delete() }
            VaultActions.cleanUp(this, started)
        }
    }

    companion object {
        const val TAG = "GrabPro"
        const val CHANNEL = "downloads"
        const val CHANNEL_DONE = "finished"

        /**
         * Applies the light/dark setting to the whole app, including the web pages in the browser.
         * (Android 12 and later; on older phones only Grab Pro's own screens follow the setting.)
         */
        fun applyTheme(ctx: Context) {
            if (Build.VERSION.SDK_INT < 31) return
            try {
                ctx.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(
                    when (Prefs.theme.value) {
                        Prefs.THEME_DARK -> UiModeManager.MODE_NIGHT_YES
                        Prefs.THEME_LIGHT -> UiModeManager.MODE_NIGHT_NO
                        else -> UiModeManager.MODE_NIGHT_AUTO
                    }
                )
            } catch (e: Exception) {
                Log.w(TAG, "theme: ${e.message}")
            }
        }
    }
}
