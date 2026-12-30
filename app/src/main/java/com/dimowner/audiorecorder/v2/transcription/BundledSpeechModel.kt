package com.dimowner.audiorecorder.v2.transcription

import android.content.res.AssetManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal data class SpeechAsset(val name: String, val size: Long, val sha256: String)

/** Checksum before atomic publication. A cancelled/failed install retains every existing file. */
internal class BundledSpeechModel(private val directory: File,
    private val asset: SpeechAsset) {
    constructor(directory: File, model: RecognitionModel) :
        this(directory, SpeechAsset(model.file, model.size, model.sha256))

    private var verified: File? = null

    fun install(assets: AssetManager, check: () -> Unit): File =
        install({ assets.open("models/${asset.name}") }, check)

    @Synchronized fun install(open: () -> InputStream, check: () -> Unit): File {
        check()
        verified?.takeIf { it.length() == asset.size }?.let { return it }
        val file = File(directory, asset.name)
        fun valid(path: File): Boolean {
            if (!path.isFile || path.length() != asset.size) return false
            val digest = MessageDigest.getInstance("SHA-256")
            path.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) { check(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) } == asset.sha256
        }
        if (!valid(file)) {
            directory.mkdirs()
            val temp = File(directory, "${asset.name}.installing")
            try {
                open().use { input -> temp.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) { check(); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) }
                    output.fd.sync()
                } }
                if (!valid(temp)) throw IOException("Bundled speech model checksum mismatch")
                check()
                if (!temp.renameTo(file)) throw IOException("Cannot install bundled speech model")
            } finally { temp.delete() }
        }
        verified = file
        return file
    }
}
