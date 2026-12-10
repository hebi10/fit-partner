package com.haebi.fitpartner.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.onboarding.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Real Android SDK ID token and loopback HTTP to isolated Firebase emulators; fixture App Check only.
 * This test source is never included in release APK or the normal production transport.
 */
@RunWith(AndroidJUnit4::class)
class RuntimeHttpEmulatorTest{
    @Test fun androidAuthProfileHttpAndFirestoreRoundTrip()=runBlocking {
        val auth=PlatformAuth.create(InstrumentationRegistry.getInstrumentation().targetContext)
        val email="runtime-"+UUID.randomUUID()+"@example.invalid"
        val password="SyntheticTestOnly-1234"
        val transport=object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                check(auth.currentUid()==uid)
                val token=requireNotNull(auth.demoIdentityToken())
                return withContext(Dispatchers.IO){
                    val c=URL("http://10.0.2.2:8788"+route.path).openConnection() as HttpURLConnection
                    try{
                        c.requestMethod=route.method;c.connectTimeout=5000;c.readTimeout=15000;c.instanceFollowRedirects=false
                        c.setRequestProperty("Authorization","Bearer "+token);c.setRequestProperty("X-Firebase-AppCheck","fixture-app-check")
                        if(body!=null){c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.outputStream.use{it.write(body.toString().toByteArray())}}
                        if(c.responseCode!=200)throw RuntimeRequestException(c.responseCode)
                        JSONObject(c.inputStream.bufferedReader().use{it.readText()})
                    }finally{c.disconnect()}
                }
            }
        }
        val remote=RuntimeProfileClient(transport)
        val draft=OnboardingDraft(ConsentDraft(true,true,true,false,false),BasicProfileDraft(goal=Goal.FITNESS),TrainingProfileDraft(Experience.BEGINNER,3,emptySet(),true,emptySet(),true))
        try{
            val uid=withTimeout(30000){auth.authenticate(email,password,true)}
            assertEquals(RemoteProfile(0,null),remote.get(uid))
            assertFalse(remote.status(uid).registered)
            assertEquals(1L,remote.save(uid,0,draft))
            assertEquals(RemoteProfile(1,draft),remote.get(uid))
            val status=remote.status(uid)
            assertTrue(status.registered);assertEquals(1L,status.profileRevision);assertEquals("consent_required",status.serviceState)
            assertFalse(status.features.contains("billingRefresh"))
            auth.signOut()
            val again=withTimeout(30000){auth.authenticate(email,password,false)}
            assertEquals(uid,again);assertEquals(draft,remote.get(again).draft)
            auth.signOut()
            val another=withTimeout(30000){auth.authenticate("runtime-"+UUID.randomUUID()+"@example.invalid",password,true)}
            assertEquals(RemoteProfile(0,null),remote.get(another))
            assertFalse(runCatching{remote.get(uid)}.isSuccess)
        }finally{auth.signOut()}
        Unit
    }
}
