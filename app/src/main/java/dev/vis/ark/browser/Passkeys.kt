package dev.vis.ark.browser

import android.app.PendingIntent
import android.util.Log
import androidx.annotation.Keep
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.vis.ark.t
import org.mozilla.gecko.util.WebAuthnUtils
import org.mozilla.geckoview.GeckoResult
import java.util.concurrent.TimeUnit

/**
 * GeckoView asks Android's Credential Manager for passkeys first (Bitwarden, 1Password and so on answer there),
 * then Google Play services. Google only answers browsers on its own approved list, and Ark isn't on it. GeckoView
 * before 163 doesn't listen for that refusal when signing in, so the page waited for minutes ("Verifying it's
 * you…"). The build points GeckoView's two calls here instead (see PasskeyPatch in app/build.gradle.kts).
 */
@Keep
object Passkeys {
    private const val TIMEOUT_S = 10L

    /** Signing in with a passkey or security key: [result] is what the page waits for. */
    @JvmStatic
    fun onSignIntent(task: Task<PendingIntent>, listener: OnSuccessListener<PendingIntent>, result: GeckoResult<*>): Task<PendingIntent> =
        Tasks.withTimeout(task, TIMEOUT_S, TimeUnit.SECONDS)
            .addOnSuccessListener(listener)
            .addOnFailureListener { e ->
                // What a site also gets when someone closes the sheet: it offers its other ways to sign in.
                result.completeExceptionally(WebAuthnUtils.Exception("NOT_ALLOWED_ERR"))
                explain(e)
            }

    /** Creating one: GeckoView tells the page itself, only the reason is missing. */
    @JvmStatic
    fun onRegisterIntent(task: Task<PendingIntent>, listener: OnSuccessListener<PendingIntent>, result: GeckoResult<*>): Task<PendingIntent> =
        task.addOnSuccessListener(listener).addOnFailureListener { explain(it) }

    /** Play services turned the browser itself away (it isn't on Google's list), rather than this one request. */
    fun refused(e: Throwable) = e.message?.contains("RESTRICTED_PROFILE") == true

    private fun explain(e: Throwable) {
        Log.w("ArkPasskeys", "Play services gave no passkey sheet", e)
        Browser.host?.snack(
            if (refused(e)) "Google doesn't let Ark use its passkeys or security keys. Choose another way to sign in.".t
            else "No passkey or security key could be used on this phone. Choose another way to sign in.".t,
        )
    }
}
