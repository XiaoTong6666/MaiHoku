package io.github.xiaotong6666.maihoku.features.playstore

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility
import java.util.Locale

/** Inspect the local Play environment. */
internal object PlayEnvironmentInspector {
    fun read(context: Context): String {
        val conn = context.getSystemService(ConnectivityManager::class.java)
        val caps = conn.getNetworkCapabilities(conn.activeNetwork)
        val transports = buildList {
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("Wi-Fi")
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("Cellular")
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("Ethernet")
        }
        val proxy = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.HTTP_PROXY) }
            .getOrNull().orEmpty()
        val sim = runCatching { context.getSystemService(TelephonyManager::class.java)?.simCountryIso }
            .getOrNull().orEmpty()
        val networkCountry = runCatching { context.getSystemService(TelephonyManager::class.java)?.networkCountryIso }
            .getOrNull().orEmpty()
        return buildString {
            appendLine("Android: " + Build.VERSION.SDK_INT)
            appendLine("Play Store: " + PlayBillingCompatibility.playStoreVersion(context))
            appendLine("Locale: " + Locale.getDefault().toLanguageTag())
            appendLine("SIM country: " + sim.ifBlank { "unknown" })
            appendLine("Network country: " + networkCountry.ifBlank { "unknown" })
            appendLine("Transports: " + transports.joinToString().ifBlank { "unavailable" })
            appendLine("Global HTTP proxy: " + proxy.ifBlank { "none" })
            appendLine()
            append("Local signals are not the Play account country. No VPN/proxy or Play account settings were modified.")
        }
    }
}
