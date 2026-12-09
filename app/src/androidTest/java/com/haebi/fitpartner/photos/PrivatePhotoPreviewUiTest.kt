package com.haebi.fitpartner.photos

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
            fun tap(tag:String){compose.onNodeWithTag(tag).performScrollTo().performClick()}
            compose.waitUntil(15000){compose.onAllNodes(hasTestTag("photo_add") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            tap("photo_add");count(1)
            compose.waitUntil(15000){compose.onAllNodes(hasTestTag("photo_add") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            tap("photo_add");count(2)
            val records=PrivatePhotoStore(context,namespace).list(PhotoAccess("fixture-photo-preview",true,true))
            records.forEach{tap("photo_select_"+it.id)}
            compose.waitUntil(15000){compose.onAllNodesWithText("선택한 두 사진 비교").fetchSemanticsNodes().isNotEmpty()}
            tap("photo_delete_"+records.first().id)
            compose.onNodeWithTag("photo_confirm_delete").performClick()
            count(1)
        }finally{File(context.noBackupFilesDir,namespace).deleteRecursively()}
    }
}
