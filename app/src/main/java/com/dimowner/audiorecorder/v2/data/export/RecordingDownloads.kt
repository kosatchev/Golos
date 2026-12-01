/*
 * Copyright 2021 Dmytro Ponomarenko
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

package com.dimowner.audiorecorder.v2.data.export

import com.dimowner.audiorecorder.util.FileUtil
import com.dimowner.audiorecorder.util.OnCopyListener
import com.dimowner.audiorecorder.util.OnCopyListListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

import com.dimowner.audiorecorder.v2.data.extensions.formatTransferResult
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.audio.AudioDecoder
import com.dimowner.audiorecorder.v2.transcription.ExportTarget
import com.dimowner.audiorecorder.v2.transcription.copyRecordingFiles
import timber.log.Timber
import java.io.*
import java.util.concurrent.CancellationException

private const val MAX_EXPORT_ATTEMPTS = 32

/**
 * Copies list of files into Download directory.
 * @author Dimowner
 */
class RecordingDownloads @Inject constructor(@ApplicationContext private val context: Context) {
    fun download(files: List<File>, sidecars: Map<File, File>, listener: OnCopyListListener): ExportReport =
        downloadFilesWithSidecars(context, files, sidecars, listener)
}

private fun downloadFilesWithSidecars(context: Context, list: List<File>, sidecars: Map<File, File>, listener: OnCopyListListener?): ExportReport {
	var copied = 0
	var copiedPercent = 0
	var failed = 0
	var totalSize = 0f
	for (f in list) {
		totalSize += f.length() + (sidecars[f]?.length() ?: 0L)
	}
	totalSize /= 100

	for (f in list) {
		if (listener?.isCancel == true) break
		val size = (f.length() + (sidecars[f]?.length() ?: 0L))/100f
		listener?.onStartCopy(f.name)
		val copyListener = object : OnCopyListener {
			override fun isCancel(): Boolean = listener?.isCancel ?: false

			override fun onCopyProgress(percent: Int) {
				val globalProgress = copiedPercent + (percent * size) / totalSize
				listener?.onCopyProgress(globalProgress.toInt())
			}

			override fun onCanceled() {
				listener?.onCanceled()
			}

			override fun onCopyFinish(message: String) {
				copied++
				copiedPercent += ((size * 100) / totalSize).toInt()
				if (copied + failed == list.size) {
					if (list.size == 1) {
						listener?.onCopyFinish(message)
					} else if (copied == list.size) {
						listener?.onCopyFinish(context.resources.getQuantityString(R.plurals.downloading_success_count, copied, copied))
					} else if (failed == list.size) {
						listener?.onCopyFinish(context.resources.getQuantityString(R.plurals.downloading_failed_count, failed, failed))
					} else if (copied > 0 && failed > 0) {
						listener?.onCopyFinish(context.formatTransferResult(copied, failed))
					} else {
						listener?.onCopyFinish(message)
					}
				}
			}

			override fun onError(message: String) {
				failed++
				if (copied + failed == list.size) {
					if (list.size == 1) {
						listener?.onError(message)
					} else if (copied > 0 && failed > 0) {
						listener?.onCopyFinish(context.formatTransferResult(copied, failed))
					} else if (failed == list.size) {
						listener?.onCopyFinish(context.resources.getQuantityString(R.plurals.downloading_failed_count, failed, failed))
					}
				}
			}
		}
		if (sidecars[f] != null) {
            com.dimowner.audiorecorder.v2.transcription.downloadRecordingPair(context, f, sidecars.getValue(f), copyListener)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			downloadFile(context, f, copyListener)
		} else {
			downloadFile28(context, f, copyListener)
		}
	}
    return ExportReport(copied, failed, listener?.isCancel == true)
}

/**
 * Copies file into Download directory.
 * @author Dimowner
 */
@RequiresApi(29)
fun downloadFile(context: Context, sourceFile: File, listener: OnCopyListener?) {
    val sourceName = sourceFile.name
    try {
        if (listener?.isCancel == true) throw CancellationException()
        if (!sourceFile.isFile) throw IOException("Export source unavailable")
        if (isUriFileAlreadyExists(context, sourceName)) {
            listener?.onError(context.getString(R.string.downloading_failed_file_already_exists, sourceName))
            return
        }
        val resolver = context.contentResolver
        val uri = insertDownloadEntry(resolver, sourceName, AudioDecoder.readRecordMime(sourceFile))
            ?: throw IOException("Cannot reserve export file")
        val target = object : ExportTarget {
            override fun output() = resolver.openOutputStream(uri, "wt") ?: throw IOException("Export write refused")
            override fun publish() {
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            }
            override fun delete() { resolver.delete(uri, null, null) }
        }
        copyRecordingFiles(listOf(sourceFile), listOf(target), listener)
        listener?.onCopyFinish(context.getString(R.string.downloading_success, sourceName))
    } catch (_: CancellationException) {
        listener?.onCanceled()
    } catch (failure: Exception) {
        Timber.e(failure, "Audio export failed")
        listener?.onError(context.getString(R.string.downloading_failed, sourceName))
    }
}

private fun downloadFile28(context: Context, sourceFile: File, listener: OnCopyListener?) {
    try {
        if (listener?.isCancel == true) throw CancellationException()
        if (!sourceFile.isFile) throw IOException("Export source unavailable")
        val target = reserveLegacyDownload(sourceFile)
        copyRecordingFiles(listOf(sourceFile), listOf(target), listener)
        listener?.onCopyFinish(context.getString(R.string.downloading_success, sourceFile.name))
    } catch (_: CancellationException) {
        listener?.onCanceled()
    } catch (failure: Exception) {
        Timber.e(failure, "Legacy audio export failed")
        listener?.onError(context.getString(R.string.downloading_failed, sourceFile.name))
    }
}

@Suppress("DEPRECATION")
private fun reserveLegacyDownload(source: File): ExportTarget {
    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Downloads unavailable")
    for (attempt in 0..MAX_EXPORT_ATTEMPTS) {
        val name = if (attempt == 0) source.name else "${source.nameWithoutExtension} ($attempt).${source.extension}"
        val file = File(directory, name)
        // A failed exclusive create proves no ownership, including a concurrent name collision.
        if (!file.createNewFile()) continue
        return object : ExportTarget {
            override fun output() = file.outputStream()
            override fun publish() { FileOutputStream(file, true).use { it.fd.sync() } }
            override fun delete() { check(!file.exists() || file.delete()) }
        }
    }
    throw IOException("Cannot reserve export file")
}
/**
 * Inserts a new entry into the Downloads collection.
 *
 * MediaStore makes the display name unique by looking at the file system, but the uniqueness of
 * the underlying `_data` column is enforced by the database. When a stale row points to a path
 * that no longer exists on disk (file removed outside of MediaStore, app reinstalled, etc.)
 * MediaStore keeps the requested name and the insert fails with a UNIQUE constraint violation.
 * In that case retry with an explicitly uniquified name.
 *
 * @return Uri of the created entry or null if it was not possible to create it.
 */
@RequiresApi(29)
private fun insertDownloadEntry(resolver: ContentResolver, name: String, mime: String?): Uri? {
	val nameNoExt = FileUtil.removeFileExtension(name)
	val extension = name.removePrefix(nameNoExt)
	for (attempt in 0..MAX_EXPORT_ATTEMPTS) {
		val displayName = if (attempt == 0) name else "$nameNoExt ($attempt)$extension"
		val contentValues = ContentValues()
		contentValues.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
		contentValues.put(MediaStore.MediaColumns.MIME_TYPE, mime)
		contentValues.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
		contentValues.put(MediaStore.MediaColumns.IS_PENDING, 1)
		try {
			return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
		} catch (e: SQLiteConstraintException) {
			Timber.w(e, "Failed to insert %s into Downloads, retrying with a unique name", displayName)
		} catch (e: IllegalArgumentException) {
			Timber.e(e)
			return null
		} catch (e: IllegalStateException) {
			Timber.e(e)
			return null
		}
	}
	return null
}

@RequiresApi(29)
private fun isUriFileAlreadyExists(context: Context, name: String): Boolean {
	val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
	val selection = MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " +
			MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.IS_PENDING + " = 0"
	val selectionArgs = arrayOf(name, "%" + Environment.DIRECTORY_DOWNLOADS + "%")
	val cursor = context.contentResolver.query(
		MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs, null, null
	)
	cursor.use {
		if (it != null && it.moveToFirst()) {
			do {
				if (name.equals(it.getString(0), ignoreCase = true)) {
					return true
				}
			} while (it.moveToNext())
		}
	}
	return false
}


