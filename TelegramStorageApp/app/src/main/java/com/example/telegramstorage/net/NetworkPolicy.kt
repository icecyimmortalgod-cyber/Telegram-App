package com.example.telegramstorage.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * "Upload on Wi-Fi only" rule. ON by default.
 *
 * Browsing, previews and downloads still work on mobile data; only UPLOADS
 * (manual and auto backup) are held back until Wi-Fi is available.
 */
object NetworkPolicy {
    private const val PREFS = "network_policy"
    private const val KEY_WIFI_ONLY = "wifi_only"

    fun isWifiOnly(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIFI_ONLY, value).apply()
    }

    /** True when the active network is Wi-Fi / Ethernet and is not metered (not a phone hotspot). */
    fun isOnUnmeteredWifi(ctx: Context): Boolean {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return isWifiCaps(caps)
    }

    /** True when connected to Wi-Fi / Ethernet that Android treats as metered (a phone hotspot, or marked metered by the user). */
    fun isOnMeteredWifi(ctx: Context): Boolean {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        val wifiLike = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return wifiLike && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Whether an upload may start right now under the user's Wi-Fi and charging settings. */
    fun canUpload(ctx: Context): Boolean =
        (!isWifiOnly(ctx) || isOnUnmeteredWifi(ctx)) && com.example.telegramstorage.release.UploadPolicy.canUpload(ctx)

    private fun isWifiCaps(caps: NetworkCapabilities): Boolean {
        val wifiLike = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return wifiLike &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** True when the active network has been checked to really reach the internet. */
    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** What the phone is connected to right now, for telling TDLib. */
    fun currentKind(ctx: Context): Kind {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Kind.NONE
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return Kind.NONE) ?: return Kind.NONE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Kind.WIFI
            else -> Kind.MOBILE
        }
    }

    enum class Kind { NONE, WIFI, MOBILE }

    /** Emits each time any network with internet becomes available (Wi-Fi back, mobile data back, a switch). */
    fun networkAvailableFlow(ctx: Context): Flow<Unit> = callbackFlow {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }
        }
        cm.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            callback,
        )
        awaitClose { cm.unregisterNetworkCallback(callback) }
    }

    /** Emits true/false whenever "on usable Wi-Fi" changes. Uses the callback's fresh capabilities (P7-33). */
    fun wifiFlow(ctx: Context): Flow<Boolean> = callbackFlow {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                if (network == cm.activeNetwork && caps != null) {
                    trySend(isWifiCaps(caps))
                } else {
                    trySend(isOnUnmeteredWifi(ctx))
                }
            }

            override fun onLost(network: Network) {
                if (network == cm.activeNetwork) {
                    trySend(false)
                } else {
                    trySend(isOnUnmeteredWifi(ctx))
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (network == cm.activeNetwork) {
                    trySend(isWifiCaps(caps))
                } else {
                    trySend(isOnUnmeteredWifi(ctx))
                }
            }
        }
        trySend(isOnUnmeteredWifi(ctx))
        cm.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            callback,
        )
        awaitClose { cm.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()
}
