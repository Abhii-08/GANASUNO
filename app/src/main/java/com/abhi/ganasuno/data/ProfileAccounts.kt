package com.abhi.ganasuno.data

import android.app.Activity
import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import com.abhi.ganasuno.R
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal class ProfileAccounts(context: Context, val auth: FirebaseAuth) {
    private val credentials = CredentialManager.create(context.applicationContext)

    private val profileOperation = Mutex()
    private val profiles by lazy { profileCollection(auth) }

    val user: FirebaseUser?
        get() = auth.currentUser?.takeUnless { it.isAnonymous }

    suspend fun signIn(email: String, password: String): FirebaseUser {
        return requireNotNull(auth.signInWithEmailAndPassword(email, password).await().user)
    }

    suspend fun signInWithGoogle(activity: Activity): FirebaseUser {
        val credential = googleCredential(activity)
        return requireNotNull(auth.signInWithCredential(credential).await().user)
    }

    suspend fun register(email: String, password: String): FirebaseUser {
        return requireNotNull(auth.createUserWithEmailAndPassword(email, password).await().user)
    }

    suspend fun updateUsername(account: FirebaseUser, username: String) {
        checkActive(account)
        if (account.displayName != username) {
            val update = UserProfileChangeRequest.Builder().setDisplayName(username).build()
            account.updateProfile(update).await()
        }
        checkActive(account)
    }

    suspend fun saveProfile(account: FirebaseUser) = profileOperation.withLock {
        repeat(2) { attempt ->
            try {
                checkActive(account)
                val profile = profiles.document(account.uid)
                // Transactions use the server and do not enqueue offline writes.
                val confirmed = withTimeoutOrNull(10_000L) {
                    profile.firestore.runTransaction { transaction ->
                        checkActive(account)
                        val existing = transaction.get(profile)
                        checkActive(account)
                        val active = requireNotNull(user)
                        val fields = mutableMapOf<String, Any>(
                            "displayName" to active.displayName.orEmpty(),
                            "photoURL" to active.photoUrl?.toString().orEmpty(),
                        )
                        val missingCreatedAt = existing.getTimestamp("createdAt") == null
                        if (missingCreatedAt || existing.getTimestamp("updatedAt") == null ||
                            fields.any { (key, value) -> existing.getString(key) != value }
                        ) {
                            if (missingCreatedAt) fields["createdAt"] = FieldValue.serverTimestamp()
                            fields["updatedAt"] = FieldValue.serverTimestamp()
                            transaction.set(profile, fields, SetOptions.merge())
                        }
                        Unit
                    }.await()
                    true
                }
                if (confirmed != true) {
                    throw AccountMessage("Cloud profile sync could not be confirmed. Check your connection and try again.")
                }
                checkActive(account)
                return@withLock
            } catch (error: FirebaseFirestoreException) {
                when (error.code) {
                    FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                        throw AccountMessage("Cloud profile access was denied. Check your account verification and try again.", error)
                    FirebaseFirestoreException.Code.UNAVAILABLE,
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
                    FirebaseFirestoreException.Code.ABORTED -> {
                        if (attempt == 1) throw AccountMessage("Cloud profile sync is temporarily unavailable. Try again.", error)
                        delay(500L)
                    }
                    else -> throw error
                }
            }
        }
    }

    fun cloudRoot(account: FirebaseUser) = profiles.document(account.uid).also { checkActive(account) }

    fun musicPreferences(account: FirebaseUser) = cloudRoot(account).collection("settings").document("musicPreferences")

    suspend fun sendVerification(account: FirebaseUser) {
        checkActive(account)
        account.sendEmailVerification().await()
    }

    suspend fun refreshVerification(account: FirebaseUser): Boolean {
        checkActive(account)
        account.reload().await()
        checkActive(account)
        val verified = user?.isEmailVerified == true
        // Refresh the claims used by Firestore rules after the browser verifies the email.
        if (verified) account.getIdToken(true).await()
        return verified
    }

    suspend fun sendPasswordReset(email: String) {
        try {
            auth.sendPasswordResetEmail(email).await()
        } catch (error: FirebaseAuthInvalidUserException) {
            // Keep the same response for existing, missing and disabled accounts.
            if (error.errorCode !in setOf("ERROR_USER_NOT_FOUND", "ERROR_USER_DISABLED")) throw error
        }
    }

    suspend fun signOut(account: FirebaseUser): Boolean {
        checkActive(account)
        auth.signOut()
        return clearCredentialState()
    }

    suspend fun delete(account: FirebaseUser, activity: Activity, password: String?): Boolean = profileOperation.withLock {
        checkActive(account)
        val credential = if (password == null) googleCredential(activity) else {
            EmailAuthProvider.getCredential(requireNotNull(account.email), password)
        }
        checkActive(account)
        account.reauthenticate(credential).await()
        checkActive(account)

        // Keep authentication available until the owned collections have been drained.
        try {
            CloudLibrarySync.deleteAccountData(this, account)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AccountMessage("Cloud profile cleanup could not be confirmed. Your sign-in account was kept. Check your connection and try again.", error)
        }

        try {
            checkActive(account)
            account.delete().await()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw AccountMessage("The cloud profile was removed, but sign-in account deletion could not be confirmed. Try again if the account is still available.", error)
        }
        clearCredentialState()
    }

    private fun checkActive(account: FirebaseUser) {
        if (user?.uid != account.uid) throw AccountMessage("The active account changed. Open Profile and try again.")
    }

    private suspend fun googleCredential(activity: Activity): AuthCredential {
        val option = GetSignInWithGoogleOption.Builder(activity.getString(R.string.default_web_client_id)).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = credentials.getCredential(activity, request).credential
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw AccountMessage("Google did not return a sign-in credential. Try signing in again.")
        }
        val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
        return GoogleAuthProvider.getCredential(token, null)
    }

    private suspend fun clearCredentialState(): Boolean = try {
        credentials.clearCredentialState(ClearCredentialStateRequest())
        true
    } catch (_: ClearCredentialException) {
        false
    }

    private companion object {
        val collections = mutableMapOf<FirebaseApp, CollectionReference>()

        @Synchronized
        fun profileCollection(auth: FirebaseAuth) = collections.getOrPut(auth.app) {
            val firestore = FirebaseFirestore.getInstance(auth.app)
            firestore.firestoreSettings = FirebaseFirestoreSettings.Builder(firestore.firestoreSettings)
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
            firestore.collection("users")
        }
    }
}

internal class AccountMessage(message: String, cause: Throwable? = null) : Exception(message, cause)
