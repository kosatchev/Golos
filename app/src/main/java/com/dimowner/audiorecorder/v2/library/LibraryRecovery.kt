/*
 * Copyright 2024 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.dimowner.audiorecorder.v2.library

import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.v2.audio.BrokenRecordRestorer
import com.dimowner.audiorecorder.v2.data.model.recordedAudioMetadata
import com.dimowner.audiorecorder.v2.data.model.convertToRecordingFormat
import com.dimowner.audiorecorder.v2.data.room.RecordDao
import com.dimowner.audiorecorder.v2.data.room.Converters
import java.io.File

/** Caller holds the library mutation lock during physical recovery and metadata publication. */
internal class LibraryRecovery(private val records: RecordDao, private val restorer: BrokenRecordRestorer) {
    fun restore(id: Long, amplitudes: IntArray?): Boolean {
        val record = records.getRecordById(id) ?: return false
        if (record.duration != 0L || isDocumentPath(record.path)) return false
        val file = File(record.path)
        if (!file.isFile || file.length() == 0L) return false
        if (restorer.restoreFile(record.path, record.sampleRate, record.channelCount) is BrokenRecordRestorer.RestoreResult.Failed) return false
        val audio = AudioDecoder.readRecordInfo(file).recordedAudioMetadata()
        if (audio.duration <= 0) return false
        val bitrate = when {
            audio.format.convertToRecordingFormat()?.hasBitrate != true -> 0
            audio.bitrate > 0 -> audio.bitrate
            else -> record.bitrate
        }
        return records.finishRecording(id, record.path, audio.duration, audio.format, audio.size,
            audio.sampleRate.takeIf { it > 0 } ?: record.sampleRate,
            audio.channelCount.takeIf { it > 0 } ?: record.channelCount, bitrate,
            Converters().fromIntArray(amplitudes ?: record.amps)) == 1
    }
}
