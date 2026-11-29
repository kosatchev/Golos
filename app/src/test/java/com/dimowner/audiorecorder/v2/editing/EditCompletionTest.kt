package com.dimowner.audiorecorder.v2.editing

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.*
import org.junit.Test

class EditCompletionTest {
    @Test fun aCommittedResultSurvivesRecreationAndCanOnlyBeConsumedOnce() {
        val saved = SavedStateHandle()
        EditCompletion(saved).started(3)
        val recreated = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val completion = EditCompletion(recreated)
        assertFalse(completion.take(AudioEditState(busy = true, revision = 4)))
        assertTrue(completion.take(AudioEditState(revision = 4)))
        assertFalse(completion.take(AudioEditState(revision = 4)))
    }
    @Test fun unrelatedResultsNeverPopAnEditorAndFailureClearsItsPendingResult() {
        val completion = EditCompletion(SavedStateHandle())
        assertFalse(completion.take(AudioEditState(revision = 4)))
        completion.started(4)
        assertFalse(completion.take(AudioEditState(revision = 4, error = "failed")))
        assertFalse(completion.take(AudioEditState(revision = 5)))
    }
}
