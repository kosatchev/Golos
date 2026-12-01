/*
 * Copyright 2026 Dmytro Ponomarenko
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
package com.dimowner.audiorecorder.v2.audio

import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.v2.data.RecordsDataSource
import com.dimowner.audiorecorder.v2.data.model.Record
import com.dimowner.audiorecorder.v2.data.model.recordedAudioMetadata
import com.dimowner.audiorecorder.v2.library.LibraryRepository
import java.io.File

/** Container/tag I/O belongs to finalization, not UI state or service notification handling. */
internal class RecordingFinalizer(private val records: RecordsDataSource, private val library: LibraryRepository) {
    suspend fun finish(id: Long, author: String, amplitudes: IntArray): Record? = library.processing(id).use {
        val record = records.getRecord(id) ?: return null
        val output = File(record.path)
        output.writeTags(record.name, author)
        val audio = AudioDecoder.readRecordInfo(output).recordedAudioMetadata()
        if (audio.duration <= 0 || !records.finishRecording(id, record.path, audio, amplitudes)) return null
        records.getRecord(id)
    }
}
