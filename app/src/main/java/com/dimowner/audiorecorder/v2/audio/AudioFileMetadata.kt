package com.dimowner.audiorecorder.v2.audio

/** AudioDecoder metadata, independent of navigation, database flags and Parcelable UI models.
 * Original decoder and metadata implementation by Dmytro Ponomarenko. */
data class AudioFileMetadata(val name: String, val format: String, val duration: Long,
    val size: Long, val location: String, val created: Long, val sampleRate: Int,
    val channelCount: Int, val bitrate: Int)
