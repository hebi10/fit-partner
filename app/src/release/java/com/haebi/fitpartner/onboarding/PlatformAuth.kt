package com.haebi.fitpartner.onboarding

import android.content.Context
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.android.gms.tasks.Task
import com.haebi.fitpartner.BuildConfig
import com.haebi.fitpartner.runtime.RuntimeCredentials
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Release Firebase + Play Integrity only. No emulator fallback, mock UID or hard-coded key. */
object PlatformAuth {
    private const val NAME="fp-runtime-auth"
    fun create(context:Context):AuthGateway=object:AuthGateway {
        override val production=true
        override val available get()=BuildConfig.FP_RUNTIME_ENABLED
        override val termsUrl get()=BuildConfig.FP_TERMS_URL.takeIf{available&&it.isNotBlank()}
        override val privacyUrl get()=BuildConfig.FP_PRIVACY_URL.takeIf{available&&it.isNotBlank()}
        private val app:FirebaseApp by lazy {
            check(available)
            synchronized(PlatformAuth){
                FirebaseApp.getApps(context.applicationContext).firstOrNull{it.name==NAME}
                    ?:requireNotNull(FirebaseApp.initializeApp(context.applicationContext,FirebaseOptions.Builder()
                        .setProjectId(BuildConfig.FP_FIREBASE_PROJECT_ID)
                        .setApplicationId(BuildConfig.FP_FIREBASE_APPLICATION_ID)
                        .setApiKey(BuildConfig.FP_FIREBASE_CLIENT_KEY).build(),NAME))
            }
        }
        private val checked by lazy {
            FirebaseAppCheck.getInstance(app).also{it.installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance())}
        }
        private val auth by lazy { checked;FirebaseAuth.getInstance(app) }
        private suspend fun <T> await(task:Task<T>):T=suspendCancellableCoroutine{c->
            task.addOnCompleteListener{r->
                if(c.isActive){
                    if(r.isSuccessful)c.resume(r.result)
                    else if(r.exception is FirebaseNetworkException)c.resumeWithException(com.haebi.fitpartner.runtime.RuntimeNetworkUnavailable())
                    else c.resumeWithException(IllegalStateException("Authentication service unavailable"))
                }
            }
        }
        private fun Task<com.google.firebase.auth.AuthResult>.resultOrNullUid():String? =
            if(isSuccessful)result?.user?.uid else null
        override suspend fun authenticate(email:String,password:String,register:Boolean):String {
            check(available)
            require(email.length in 3..254 && password.length in 8..128)
            val task=if(register)auth.createUserWithEmailAndPassword(email,password) else auth.signInWithEmailAndPassword(email,password)
            val result=try{await(task)}catch(e:kotlinx.coroutines.CancellationException){
                task.addOnCompleteListener { done->
                    val uid=done.resultOrNullUid()
                    if(uid!=null&&auth.currentUser?.uid==uid)auth.signOut()
                }
                throw e
            }
            val uid=requireNotNull(result.user?.uid)
            check(uid.isNotBlank() && auth.currentUser?.uid==uid)
            return uid
        }
        override suspend fun reauthenticate(expectedUid:String,password:String){
            require(password.length in 8..128)
            val user=if(available)auth.currentUser else null
            check(user?.uid==expectedUid)
            val current=requireNotNull(user)
            val email=requireNotNull(current.email)
            await(current.reauthenticate(EmailAuthProvider.getCredential(email,password)))
            check(auth.currentUser?.uid==expectedUid)
            requireNotNull(await(current.getIdToken(true)).token)
            check(auth.currentUser?.uid==expectedUid)
        }
        override fun currentUid():String?=if(available)auth.currentUser?.uid else null
        override suspend fun runtimeCredentials(expectedUid:String):RuntimeCredentials?{
            val user=if(available)auth.currentUser else null
            if(user?.uid!=expectedUid)return null
            val id=await(user.getIdToken(false)).token ?:return null
            val appToken=await(checked.getAppCheckToken(false)).token
            if(auth.currentUser?.uid!=expectedUid)return null
            return RuntimeCredentials(expectedUid,id,appToken)
        }
        override fun signOut(){if(available)auth.signOut()}
    }
}
