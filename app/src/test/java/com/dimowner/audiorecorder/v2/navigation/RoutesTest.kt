package com.dimowner.audiorecorder.v2.navigation

import android.app.Application
import android.net.Uri
import com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RoutesTest {
    @Test fun opaquePathAndUnicodeAreEncodedOnceWithoutInjectingQueryArguments() {
        val path = "content://provider/a%2Fb/ёж & position=999?#end"
        val route = Routes.editor(PlayerEditorSession(21, path, 5000, 1234))
        val uri = Uri.parse("golos://screen/$route")
        assertEquals(path, uri.getQueryParameter("path"))
        assertEquals("1234", uri.getQueryParameter("position"))
        assertEquals("21", uri.getQueryParameter("recordId"))
        assertNull(uri.fragment)
    }
    @Test fun infoStoresOnlyIdentityAndLostIdsAreDistinct() {
        assertEquals("RECORD_INFO_SCREEN/21", Routes.info(21))
        assertEquals("LOST_RECORDS_SCREEN/9,2", Routes.lost(listOf(9, 2, 9)))
        assertThrows(IllegalArgumentException::class.java) { Routes.info(-1) }
        assertThrows(IllegalArgumentException::class.java) { Routes.lost(emptyList()) }
    }
}
