package uk.jj.grabpro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Calendar

/**
 * What the phone's connection and power are doing right now, for the download rules:
 * Wi-Fi (or a cable) for Wi-Fi only, charging for charging only, VPN for the VPN warning and auto-pause,
 * and whether Android's Private DNS (encrypted DNS) is in use, which Settings reports.
 */
object Net {
    val wifi = MutableStateFlow(true)
    val vpn = MutableStateFlow(false)
    val charging = MutableStateFlow(true)
    val privateDns = MutableStateFlow(false)
    /** Bumped every minute while downloads wait for their time window, so waiting ones are re-checked. */
    val clock = MutableStateFlow(0L)

    /** Why downloads may not run right now, or null if they may. Shown on the Downloads screen. */
    fun blockedReason(): String? = when {
        Prefs.wifiOnly.value && !wifi.value -> "Waiting for Wi-Fi"
        Prefs.chargingOnly.value && !charging.value -> "Waiting for the charger"
        Prefs.vpnPause.value && !vpn.value -> "Paused: no VPN"
        Prefs.windowOn.value && !inWindow(Prefs.windowStart.value, Prefs.windowEnd.value) ->
            "Waiting until %02d:00".format(Prefs.windowStart.value)
        else -> null
    }

    /** May downloads run right now under the user's rules? */
    val downloadsAllowed: Boolean get() = blockedReason() == null

    /** Is the hour of day inside [start, end)? A window that runs past midnight (22 to 6) works too. */
    fun inWindow(start: Int, end: Int, hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): Boolean = when {
        start == end -> true
        start < end -> hour in start until end
        else -> hour >= start || hour < end
    }

    private fun isWifi(caps: NetworkCapabilities?): Boolean =
        caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

    private fun isVpn(caps: NetworkCapabilities?): Boolean = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    /**
     * @param onChange called when something that can let waiting downloads start has changed
     *                 (Wi-Fi back, charger in, VPN back).
     * @param onVpnLost called when the VPN drops.
     */
    fun init(ctx: Context, onChange: () -> Unit, onVpnLost: () -> Unit) {
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val first = cm.getNetworkCapabilities(cm.activeNetwork)
            wifi.value = isWifi(first)
            vpn.value = isVpn(first)
            privateDns.value = cm.getLinkProperties(cm.activeNetwork)?.isPrivateDnsActive == true
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val wasWifi = wifi.value
                    val wasVpn = vpn.value
                    wifi.value = isWifi(caps)
                    vpn.value = isVpn(caps)
                    if (wasVpn && !vpn.value) onVpnLost()
                    if ((wifi.value && !wasWifi) || (vpn.value && !wasVpn)) onChange()
                }

                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                    privateDns.value = lp.isPrivateDnsActive
                }

                override fun onLost(network: Network) {
                    val wasVpn = vpn.value
                    wifi.value = false
                    vpn.value = false
                    if (wasVpn) onVpnLost()
                }
            })
        } catch (e: Exception) {
            Log.w(App.TAG, "network watch failed: ${e.message}")
        }

        try {
            val sticky = ctx.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val was = charging.value
                    charging.value = i.action == Intent.ACTION_POWER_CONNECTED
                    if (charging.value && !was) onChange()
                }
            }, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) })
            if (sticky == null) {
                val bm = ctx.getSystemService(BatteryManager::class.java)
                charging.value = bm?.isCharging ?: true
            }
        } catch (e: Exception) {
            Log.w(App.TAG, "charger watch failed: ${e.message}")
        }
    }
}
