package com.haebi.fitpartner.community

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeCommunityClientTest{
    @Test fun textSubmitFeedAndRoleStrictContract()=runBlocking{
        val id="a".repeat(64)
        var bad=false
        fun post()=JSONObject().put("id",id).put("caption","합성 게시물").put("revision",2)
            .put("createdAt",1000).put("hasImage",false).put("mine",false).put("cheers",0).put("cheered",false)
        val client=RuntimeCommunityClient(object:RuntimeTransport{
            override suspend fun call(uid:String,route:RuntimeRoute,body:JSONObject?):JSONObject{
                assertEquals("fixture-community",uid)
                val j=requireNotNull(body)
                return when(route){
                    RuntimeRoute.COMMUNITY_SUBMIT->{
                        assertTrue(j.isNull("photoId"));assertTrue(j.isNull("photoRevision"));assertTrue(j.getBoolean("publicConsent"))
                        JSONObject().put("id",id).put("state","pending_review").put("revision",1)
                    }
                    RuntimeRoute.COMMUNITY_FEED->{
                        assertTrue(j.isNull("cursor"))
                        val item=post();if(bad)item.put("owner","private-owner")
                        JSONObject().put("items",JSONArray().put(item)).put("cursor",JSONObject.NULL)
                    }
                    RuntimeRoute.COMMUNITY_READ->{assertFalse(j.getBoolean("includeImage"));post()}
                    RuntimeRoute.COMMUNITY_REACT->JSONObject().put("cheered",true).put("cheers",1)
                    RuntimeRoute.COMMUNITY_ROLE->JSONObject().put("moderator",false)
                    else->error("Unexpected route")
                }
            }
        })
        val created=client.submit("fixture-community","fixture-post-01","합성 게시물",null)
        assertEquals(PublicationState.PENDING,created.state)
        val item=client.feed("fixture-community").items.single()
        assertFalse(item.hasImage);assertNull(client.read("fixture-community",item).bitmap)
        assertEquals(1,client.react("fixture-community",id,true).count)
        assertFalse(client.role("fixture-community"))
        bad=true;assertFalse(runCatching{client.feed("fixture-community")}.isSuccess)
        Unit
    }
}
