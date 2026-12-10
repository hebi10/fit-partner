package com.haebi.fitpartner.photos

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.haebi.fitpartner.ui.theme.FitPartnerTheme
import java.io.File
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivatePhotoPreviewUiTest{
    @get:Rule val compose=createComposeRule()
    @Test fun addsComparesAndDeletesOnlySyntheticCopies(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val namespace="fp-demo-${UUID.randomUUID()}"
        try{
            compose.setContent{FitPartnerTheme{PrivatePhotoContent({},namespace)}}
            fun count(n:Int){compose.waitUntil(15000){compose.onAllNodesWithText("비공개 기록 ${n}장").fetchSemanticsNodes().isNotEmpty()}}
            fun ready(tag:String){compose.waitUntil(15000){compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}}
            fun tap(tag:String){ready(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()}
            fun comparison(label:String){compose.waitUntil(15000){compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}}
            tap("photo_add");count(1)
            tap("photo_add");count(2)
            ready("photo_add")
            val records=PrivatePhotoStore(context,namespace).list(PhotoAccess("fixture-photo-preview",true,true))
            org.junit.Assert.assertEquals(2,records.size)
            records.forEach{tap("photo_select_"+it.id)}
            comparison("선택한 두 사진 비교")
            tap("photo_select_"+records.first().id);comparison("사진 상세")
            tap("photo_select_"+records.first().id);comparison("선택한 두 사진 비교")
            tap("photo_delete_"+records.first().id)
            ready("photo_confirm_delete")
            compose.onNodeWithTag("photo_confirm_delete").performClick()
            count(1);ready("photo_add");comparison("사진 상세")
            compose.onNodeWithTag("photo_select_"+records.first().id).assertDoesNotExist()
            compose.onNodeWithTag("photo_select_"+records.last().id).assertIsOn()
            val remaining=PrivatePhotoStore(context,namespace).list(PhotoAccess("fixture-photo-preview",true,true))
            org.junit.Assert.assertEquals(listOf(records.last().id),remaining.map{it.id})
        }finally{File(context.noBackupFilesDir,namespace).deleteRecursively()}
    }
}
