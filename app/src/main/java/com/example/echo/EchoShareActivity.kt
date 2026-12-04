package com.example.echo

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.connections.ConnectionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
internal const val ECHO_IMPORT_ACTION = "com.example.wavtape.action.ECHO_IMPORT"

internal fun googleEchoIntent() = Intent("$GOOGLE_APP.MUSIC_SEARCH").setPackage(GOOGLE_APP)

internal fun Context.canLaunchGoogleEcho(): Boolean = googleEchoIntent().resolveActivity(packageManager) != null

internal fun Context.setEchoShareTarget(enabled: Boolean) {
    val target = ComponentName(this, EchoShareActivity::class.java)
    val value = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    if (packageManager.getComponentEnabledSetting(target) != value) {
        packageManager.setComponentEnabledSetting(target, value, PackageManager.DONT_KILL_APP)
    }
}

internal fun echoSharedText(intent: Intent): String? {
    if (intent.action != Intent.ACTION_SEND && intent.action != ECHO_IMPORT_ACTION) return null
    if (intent.type != "text/plain") return null
    return (try { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) } catch (_: RuntimeException) { null })
        ?.takeIf { it.length in 1..ECHO_IMPORT_LIMIT }?.toString()
}

/** Accept a share only while an eligible Echo session is waiting for an external result. */
class EchoShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                val text = echoSharedText(intent)
                if (text != null && parseEchoImport(text) != null) {
                    val store = ConnectionStore.get(this@EchoShareActivity)
                    store.load()
                    val account = store.state.value.assistant
                    if (account.available && EchoStorage(this@EchoShareActivity).waitingForShare(account.revision)) {
                        startActivity(Intent(this@EchoShareActivity, MainActivity::class.java).setAction(ECHO_IMPORT_ACTION)
                            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        setResult(Activity.RESULT_OK)
                    } else setEchoShareTarget(false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Missing grants or inaccessible local state must not open Echo.
            } finally {
                finish()
            }
        }
    }
}
