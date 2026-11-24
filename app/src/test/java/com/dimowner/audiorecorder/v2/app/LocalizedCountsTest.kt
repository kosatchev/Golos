package com.dimowner.audiorecorder.v2.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.data.extensions.formatTransferResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LocalizedCountsTest {
    private fun context(language: String): Context {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val configuration = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return app.createConfigurationContext(configuration)
    }

    @Test fun durationUsesRussianPluralForTwentyOneYearsWithoutDuplicatingNumber() {
        val text = formatDuration(context("ru").resources, 21L * 365 * 24 * 60 * 60 * 1000)
        assertTrue(text.startsWith("21год"))
        assertFalse(text.contains("2121"))
    }

    @Test fun transferSummaryInflectsSuccessAndFailureCountsIndependently() {
        val text = context("en").formatTransferResult(copied = 1, failed = 2)
        assertTrue(text, text.contains("1 record"))
        assertFalse(text, text.contains("1 records"))
        assertTrue(text, text.contains("2 records"))
    }
}
