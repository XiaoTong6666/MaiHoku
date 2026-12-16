package io.github.xiaotong6666.maihoku.features.googleone.account

import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle
import io.github.xiaotong6666.maihoku.BuildConfig
import io.github.xiaotong6666.maihoku.hook.HookRuntime
import io.github.xiaotong6666.maihoku.MaiHokuLog as Log

/**
 * Makes MaiHoku's own Play Billing requests carry the account Google One is using.
 *
 * Google One's bundled billing code attaches an `accountName` extra to every request it sends to
 * the Play Store. The public Play Billing library bundled with MaiHoku (see the dependency in
 * app/build.gradle.kts) never sends that extra: the code path exists but is fed a constant `null`.
 * Without it the Play Store picks an account on its own (observed: the account that owns the
 * Google One app), so offers are queried for, and the purchase dialog opens for, the wrong account.
 *
 * Every request bundle built by MaiHoku's library starts with `playBillingLibraryVersion`, which
 * holds the library version. Google One's own bundles carry a different version, so that value
 * identifies bundles that belong to MaiHoku. The hook adds `accountName` to those bundles only.
 *
 * Account source, in order of priority:
 *  1. An account picked manually in the MaiHoku menu.
 *  2. The last `accountName` Google One itself put into one of its own billing requests.
 */
internal object GoogleOneAccountHint {
    private const val TAG = "GoogleOneAccount"
    private const val PREFS_NAME = "maihoku_googleone_account"
    private const val PREF_SELECTED = "selected_account"
    private const val GOOGLE_ACCOUNT_TYPE = "com.google"
    private const val KEY_LIBRARY_VERSION = "playBillingLibraryVersion"
    private const val KEY_ACCOUNT_NAME = "accountName"

    @Volatile private var observed: String? = null

    @Volatile private var selected: String? = null

    @Volatile private var missingAccountLogged = false

    /** Set while this hook writes the extra itself, so the write is not mistaken for Google One's. */
    private val injecting = ThreadLocal<Boolean>()

    /** Account picked manually in the menu, or null for automatic mode. */
    val selectedAccount: String? get() = selected

    /** Account Google One last used for its own billing requests, or null if none was seen yet. */
    val observedAccount: String? get() = observed

    /** Account that MaiHoku requests will carry, or null if none is known yet. */
    val effectiveAccount: String? get() = selected ?: observed

    fun install(runtime: HookRuntime) {
        // Bundle inherits putString from BaseBundle, so the declaring class is BaseBundle.
        val putString = Class.forName("android.os.BaseBundle")
            .getDeclaredMethod("putString", String::class.java, String::class.java)
        runtime.hooks.method(putString, "googleone.bundle.putString") {
            after {
                val key = arg(0) as? String ?: return@after
                if (key == KEY_ACCOUNT_NAME) {
                    onAccountNameWritten(arg(1) as? String)
                } else if (key == KEY_LIBRARY_VERSION && arg(1) == BuildConfig.PLAY_BILLING_LIBRARY_VERSION) {
                    val bundle = thisObject as? Bundle
                    if (bundle != null) inject(bundle)
                }
            }
        }
        Log.i(TAG, "Account hint hook installed")
    }

    /** Loads the saved manual choice. Call before the first MaiHoku billing request. */
    fun load(context: Context) {
        selected = preferences(context).getString(PREF_SELECTED, null)?.takeIf { it.isNotBlank() }
    }

    /** Saves a manual choice; null returns to automatic mode. */
    fun select(context: Context, account: String?) {
        selected = account?.takeIf { it.isNotBlank() }
        val editor = preferences(context).edit()
        val account = selected
        if (account == null) editor.remove(PREF_SELECTED) else editor.putString(PREF_SELECTED, account)
        editor.apply()
        Log.i(TAG, "Account selection changed: " + (selected?.let(::mask) ?: "auto"))
    }

    /** Google accounts visible to the host app, or null when the list could not be read. */
    fun googleAccounts(context: Context): List<String>? = try {
        AccountManager.get(context).getAccountsByType(GOOGLE_ACCOUNT_TYPE).map { it.name }.distinct().sorted()
    } catch (error: Exception) {
        Log.w(TAG, "Unable to list Google accounts", error)
        null
    }

    fun clearUnavailableSelection(context: Context, accounts: List<String>): Boolean {
        val manual = selected ?: return false
        if (manual in accounts) return false
        select(context, null)
        return true
    }

    private fun onAccountNameWritten(value: String?) {
        if (injecting.get() == true || value.isNullOrEmpty()) return
        if (value != observed) {
            observed = value
            Log.i(TAG, "Google One account observed: " + mask(value))
        }
    }

    private fun inject(bundle: Bundle) {
        if (bundle.containsKey(KEY_ACCOUNT_NAME)) return
        val account = effectiveAccount
        if (account == null) {
            if (!missingAccountLogged) {
                missingAccountLogged = true
                Log.w(TAG, "No account known yet; the Play Store will choose one")
            }
            return
        }
        injecting.set(true)
        try {
            bundle.putString(KEY_ACCOUNT_NAME, account)
        } finally {
            injecting.remove()
        }
        Log.d(TAG, "Attached account to billing request: " + mask(account))
    }

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Keeps logs free of full addresses: `kc.sipahi@gmail.com` becomes `k***@gmail.com`. */
    private fun mask(account: String): String {
        val at = account.indexOf('@')
        if (at <= 0) return "***"
        return account.first() + "***" + account.substring(at)
    }
}
