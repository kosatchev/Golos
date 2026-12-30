package com.dimowner.audiorecorder.v2.transcription

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SpeechEngineModule {
    @Binds @Singleton abstract fun engine(implementation: GgufSpeechEngine): SpeechEngine
}
