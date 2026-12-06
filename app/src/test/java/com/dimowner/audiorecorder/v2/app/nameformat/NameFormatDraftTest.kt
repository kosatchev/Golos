package com.dimowner.audiorecorder.v2.app.nameformat

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.AppConstants
import com.dimowner.audiorecorder.v2.app.settings.makeNameFormats
import com.dimowner.audiorecorder.v2.data.PrefsV2Impl
import com.dimowner.audiorecorder.v2.data.model.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class NameFormatDraftTest {
    private lateinit var app: Application
    private lateinit var prefs: PrefsV2Impl
    private val custom = listOf(NameFormatToken(NameFormatTokenType.Text, "Interview"),
        NameFormatToken(NameFormatTokenType.Divider, "_"), NameFormatToken(NameFormatTokenType.Counter))
    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(AppConstants.PREF_NAME, 0).edit().clear().commit()
        prefs = PrefsV2Impl(app)
        prefs.settingNamingFormat = NameFormat.Record
    }
    private fun editor(saved: SavedStateHandle = SavedStateHandle()) =
        NameFormatConstructorViewModel(prefs, saved).apply { onAction(NameFormatConstructorAction.InitScreen) }

    @Test fun previewUsesTheSelectedAudioExtensionAndKeepsTheStoredTemplateUnchanged() {
        prefs.customNameFormat = custom
        prefs.settingNamingFormat = NameFormat.Custom
        for ((format, extension) in listOf(RecordingFormat.M4a to ".m4a", RecordingFormat.Wav to ".wav",
            RecordingFormat.ThreeGp to ".3gp")) {
            prefs.settingRecordingFormat = format
            assertEquals(custom.formatRecordName(counter = prefs.recordCounter) + extension, editor().state.value.preview)
            assertEquals(custom, prefs.customNameFormat)
        }
    }

    @Test fun switchingBuiltInFormatsRetainsTheCustomSlotAfterReopeningPreferences() {
        prefs.customNameFormat = custom
        prefs.settingNamingFormat = NameFormat.Custom
        for (preset in NameFormat.entries.filter { it != NameFormat.Custom }) {
            prefs.settingNamingFormat = preset
            assertEquals(custom, PrefsV2Impl(app).customNameFormat)
        }
        prefs.settingNamingFormat = NameFormat.Custom
        val reopened = PrefsV2Impl(app)
        assertEquals(NameFormat.Custom, reopened.settingNamingFormat)
        assertEquals(custom, reopened.customNameFormat)
        assertEquals(NameFormat.Custom, makeNameFormats(reopened.customNameFormat).first().nameFormat)
        assertEquals(custom, editor().state.value.tokens)
    }

    @Test fun savingAPresetInTheConstructorReplacesAndSelectsTheCustomSlot() {
        prefs.customNameFormat = custom
        val vm = editor()
        vm.onAction(NameFormatConstructorAction.ApplyPreset(NameFormat.DateIso8601))
        vm.onAction(NameFormatConstructorAction.Save)
        val reopened = PrefsV2Impl(app)
        assertEquals(NameFormat.Custom, reopened.settingNamingFormat)
        assertEquals(NameFormat.DateIso8601.presetTokens(), reopened.customNameFormat)
        assertEquals(NameFormat.Custom, makeNameFormats(reopened.customNameFormat).first().nameFormat)
    }

    @Test fun repeatedInitialisationKeepsUnsavedTokensAndTheirOrder() {
        val vm = editor()
        vm.onAction(NameFormatConstructorAction.AddToken(NameFormatToken(NameFormatTokenType.Text, "Meeting")))
        vm.onAction(NameFormatConstructorAction.MoveToken(3, 0))
        val draft = vm.state.value
        vm.onAction(NameFormatConstructorAction.InitScreen)
        assertEquals(draft, vm.state.value)
        assertEquals(NameFormat.Record, prefs.settingNamingFormat)
    }

    @Suppress("DEPRECATION")
    @Test fun parcelledSavedStateRestoresAnUnsavedDraftInANewViewModel() {
        val saved = SavedStateHandle()
        val vm = editor(saved)
        vm.onAction(NameFormatConstructorAction.AddToken(NameFormatToken(NameFormatTokenType.Text, "Meeting")))
        val bundle = Bundle()
        saved.keys().forEach { key -> bundle.putParcelableArrayList(key, saved.get<ArrayList<NameFormatToken>>(key)) }
        val parcel = Parcel.obtain()
        val restored = try {
            parcel.writeBundle(bundle); parcel.setDataPosition(0)
            requireNotNull(parcel.readBundle(NameFormatToken::class.java.classLoader))
        } finally { parcel.recycle() }
        val reopened = editor(SavedStateHandle(restored.keySet().associateWith { restored.getParcelableArrayList<NameFormatToken>(it) }))
        assertEquals(vm.state.value, reopened.state.value)
        assertEquals(NameFormat.Record, prefs.settingNamingFormat)
    }

    @Test fun anExplicitlyClearedDraftStaysEmptyAfterRecreation() {
        val saved = SavedStateHandle()
        val vm = editor(saved)
        vm.onAction(NameFormatConstructorAction.ClearTokens)
        val reopened = editor(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertTrue(reopened.state.value.tokens.isEmpty())
        assertEquals("", reopened.state.value.preview)
    }

    @Test fun savingANewCustomFormatReplacesThePreviousCustomTokens() {
        prefs.customNameFormat = custom
        prefs.settingNamingFormat = NameFormat.Custom
        val vm = editor()
        vm.onAction(NameFormatConstructorAction.ClearTokens)
        val token = NameFormatToken(NameFormatTokenType.Text, "New format")
        vm.onAction(NameFormatConstructorAction.AddToken(token))
        vm.onAction(NameFormatConstructorAction.Save)
        assertEquals(NameFormat.Custom, prefs.settingNamingFormat)
        assertEquals(listOf(token), PrefsV2Impl(app).customNameFormat)
    }

    @Test fun aFreshConstructorReadsTheCurrentPresetRatherThanAnotherEntriesDraft() {
        val vm = editor()
        vm.onAction(NameFormatConstructorAction.ClearTokens)
        prefs.settingNamingFormat = NameFormat.DateIso8601
        val reopened = editor()
        assertEquals(NameFormat.DateIso8601.presetTokens(), reopened.state.value.tokens)
    }
}
