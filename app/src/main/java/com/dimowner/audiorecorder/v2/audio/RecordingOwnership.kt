package com.dimowner.audiorecorder.v2.audio

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Recording ownership spans startup, pauses and finalization between duration-limited parts. */
@Singleton
class RecordingOwnership @Inject constructor() {
    private val owners = mutableSetOf<Any>()
    private val mutable = MutableStateFlow(false)
    val active = mutable.asStateFlow()

    @Synchronized internal fun begin(owner: Any) { owners += owner; mutable.value = true }
    @Synchronized internal fun end(owner: Any) { owners -= owner; mutable.value = owners.isNotEmpty() }
}
