package com.haebi.fitpartner.onboarding

import android.content.Context

/** Fail closed until a reviewed production authentication configuration is supplied. */
object PlatformAuth {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context): AuthGateway = object : AuthGateway {
        override val available = false
        override suspend fun authenticate(email: String, password: String, register: Boolean): String =
            throw IllegalStateException("Authentication not configured")
        override fun signOut() = Unit
    }
}
