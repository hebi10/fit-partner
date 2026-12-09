package com.haebi.fitpartner.onboarding

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FirebaseAuthEmulatorTest {
    @Test fun registersAndSignsInToSameEmulatorIdentity()=runBlocking {
        val auth=PlatformAuth.create(InstrumentationRegistry.getInstrumentation().targetContext)
        val email="fp-${UUID.randomUUID()}@example.invalid"
        val password="SyntheticTestOnly-1234"
        try {
            val created=withTimeout(30000){auth.authenticate(email,password,true)}
            assertTrue(created.isNotBlank())
            auth.signOut()
            val signedIn=withTimeout(30000){auth.authenticate(email,password,false)}
            assertEquals(created,signedIn)
            auth.signOut()
            val result=runCatching{withTimeout(30000){auth.authenticate(email,"Incorrect-test-123",false)}}
            assertTrue(result.isFailure)
        } finally { auth.signOut() }
        Unit
    }
}
