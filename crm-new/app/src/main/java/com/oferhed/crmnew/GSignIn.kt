package com.oferhed.crmnew

import android.app.Activity
import android.os.CancellationSignal
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.util.concurrent.Executors

/** "כניסה עם גוגל": the phone's own account picker, giving a Google ID token for hamoked-users. */
object GSignIn {
    fun get(a: Activity, done: (idToken: String?, error: String) -> Unit) {
        val req = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(Fs.WEB_CLIENT).build()).build()
        try {
            CredentialManager.create(a).getCredentialAsync(a, req, CancellationSignal(), Executors.newSingleThreadExecutor(),
                object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                    override fun onResult(result: GetCredentialResponse) {
                        val c = result.credential
                        if (c is CustomCredential && c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                            val id = try { GoogleIdTokenCredential.createFrom(c.data).idToken } catch (e: Exception) { null }
                            a.runOnUiThread { done(id, if (id == null) "הכניסה לא הצליחה" else "") }
                        } else a.runOnUiThread { done(null, "הכניסה לא הצליחה") }
                    }
                    override fun onError(e: GetCredentialException) {
                        a.runOnUiThread { done(null, if (e.javaClass.simpleName.contains("Cancel")) "" else "הכניסה לא הצליחה: " + (e.message ?: e.type).take(120)) }
                    }
                })
        } catch (e: Exception) { done(null, "הכניסה לא הצליחה: " + (e.message ?: "").take(120)) }
    }
}
