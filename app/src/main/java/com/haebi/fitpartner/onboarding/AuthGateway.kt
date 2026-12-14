package com.haebi.fitpartner.onboarding

interface AuthGateway {
    val available: Boolean
    val production: Boolean get() = false
    val termsUrl: String? get() = null
    val privacyUrl: String? get() = null
    fun currentUid(): String? = null
    suspend fun runtimeCredentials(expectedUid: String): com.haebi.fitpartner.runtime.RuntimeCredentials? = null
    suspend fun authenticate(email: String, password: String, register: Boolean): String
    suspend fun reauthenticate(expectedUid:String,password:String){error("Reauthentication unavailable")}
    suspend fun demoIdentityToken(): String? = null
    fun signOut()
}
