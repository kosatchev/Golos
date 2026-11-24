package com.dimowner.audiorecorder.app.browser

import android.app.Application
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.app.info.RecordInfo
import com.dimowner.audiorecorder.app.settings.SettingsMapper
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FileBrowserAdapterTest {
    @Test fun refreshingFromCurrentListRetainsRowsWithoutFullAdapterReset() {
        val adapter = FileBrowserAdapter(ApplicationProvider.getApplicationContext<Application>(), mockk<SettingsMapper>(relaxed = true))
        val row = RecordInfo("one", "wav", 1000, 32, "/one.wav", 1, 16000, 1, 128000, false)
        adapter.setData(listOf(row))
        var reset = false
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { reset = true }
        })
        adapter.setData(adapter.data)
        assertEquals(1, adapter.itemCount)
        assertSame(row, adapter.data.single())
        assertFalse(reset)
    }
}
