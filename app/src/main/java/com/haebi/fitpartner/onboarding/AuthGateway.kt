package com.haebi.fitpartner.onboarding

interface AuthGateway {
    val available: Boolean
    suspend fun authenticate(email: String, password: String, register: Boolean): String
    suspend fun demoIdentityToken(): String? = null
    fun signOut()
}
