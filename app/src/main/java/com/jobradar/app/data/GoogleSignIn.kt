package com.jobradar.app.data

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/**
 * AndroidX Credential Manager bridge for "Continue with Google".
 *
 * The returned Google ID token is exchanged for backend access/refresh tokens
 * by [AuthClient.google]; no token is stored or logged here.
 */
object GoogleSignIn {

    /**
     * Show the Credential Manager sheet and return a Google ID token, or null
     * when the build has no server client id or the user dismissed the sheet.
     */
    suspend fun idToken(context: Context, serverClientId: String): String? {
        if (serverClientId.isBlank()) return null
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(serverClientId)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        val response = CredentialManager.create(context).getCredential(context, request)
        val credential = response.credential
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            return try {
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            } catch (_: GoogleIdTokenParsingException) {
                null
            }
        }
        return null
    }
}
