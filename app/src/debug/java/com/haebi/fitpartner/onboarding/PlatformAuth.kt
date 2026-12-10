package com.haebi.fitpartner.onboarding

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Firebase Auth SDK, test-project emulator only. No production configuration or real credentials. */
object PlatformAuth {
    private const val APP_NAME = "fp-local-auth"
    fun create(context: Context): AuthGateway = object : AuthGateway {
        override val available = true
        private val auth: FirebaseAuth by lazy {
            val app = FirebaseApp.getApps(context.applicationContext).firstOrNull { it.name == APP_NAME }
                ?: requireNotNull(FirebaseApp.initializeApp(
                    context.applicationContext,
                    FirebaseOptions.Builder().setProjectId("demo-fit-partner-fp05")
                        .setApplicationId("1:123456789:android:abcdef1234567890")
                        .setApiKey("demo-emulator-key").build(),
                    APP_NAME
                ))
            synchronized(PlatformAuth) {
                FirebaseAuth.getInstance(app).also {
                    if (!configured) {
                        it.useEmulator("10.0.2.2", 9099)
                        it.signOut()
                        configured = true
                    }
                }
            }
        }
        override suspend fun authenticate(email: String, password: String, register: Boolean): String {
            require(email.endsWith("@example.invalid") && password.length in 8..128) {
                "Synthetic emulator account required"
            }
            val task = if (register) auth.createUserWithEmailAndPassword(email, password)
                else auth.signInWithEmailAndPassword(email, password)
            return suspendCancellableCoroutine { continuation ->
                task.addOnCompleteListener { result ->
                    if (!continuation.isActive) {
                        auth.signOut()
                    } else if (result.isSuccessful) {
                        val uid = result.result?.user?.uid
                        if (uid.isNullOrBlank()) continuation.resumeWithException(IllegalStateException("Missing UID"))
                        else continuation.resume(uid)
                    } else {
                        continuation.resumeWithException(IllegalStateException("Authentication failed"))
                    }
                }
            }
        }
        override suspend fun demoIdentityToken(): String? {
            val user=auth.currentUser?:return null
            if(user.email?.endsWith("@example.invalid")!=true)return null
            return suspendCancellableCoroutine { continuation ->
                user.getIdToken(false).addOnCompleteListener { task->
                    if(continuation.isActive){
                        if(task.isSuccessful&&auth.currentUser?.uid==user.uid)continuation.resume(task.result?.token)
                        else continuation.resume(null)
                    }
                }
            }
        }
        override fun currentUid():String? = if(configured)auth.currentUser?.uid else null
        override fun signOut() { if (configured) auth.signOut() }
    }
    private var configured = false
}
