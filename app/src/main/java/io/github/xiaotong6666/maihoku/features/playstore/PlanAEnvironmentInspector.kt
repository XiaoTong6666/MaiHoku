package io.github.xiaotong6666.maihoku.features.playstore

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import io.github.xiaotong6666.maihoku.features.billing.PlayBillingCompatibility

/** Android environment checks for Plan A. */
internal object PlanAEnvironmentInspector {
    const val GOOGLE_ONE = "com.google.android.apps.subscriptions.red"
    const val PLAY_STORE = "com.android.vending"

    fun packageVisible(context: Context, packageName: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
        true
    }.getOrDefault(false)

    fun report(context: Context): String {
        val conn = context.getSystemService(ConnectivityManager::class.java)
        val network = conn.activeNetwork
        val caps = network?.let { conn.getNetworkCapabilities(it) }
        val networkReady = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val playVisible = packageVisible(context, PLAY_STORE)
        val oneVisible = packageVisible(context, GOOGLE_ONE)
        return buildString {
            appendLine("Plan A Android-native environment check (read only)")
            appendLine("Android API: ${Build.VERSION.SDK_INT}; ABI: ${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}")
            appendLine("Play Store: ${if (playVisible) PlayBillingCompatibility.playStoreVersion(context) else "not visible / not installed"}")
            appendLine("Google One: ${if (oneVisible) "installed and visible" else "not visible / not installed"}")
            appendLine("Validated Internet network: $networkReady")
            appendLine("Network VPN transport: ${caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true}")
            appendLine("No root, Frida, ADB, proxy modifications, or process termination required.")
            appendLine("Xposed hook loading and Play-account eligibility cannot be proven from this page.")
            append("Open Google One to check its injected menu; use the Billing capability probe to test the current Play service.")
        }
    }
}
