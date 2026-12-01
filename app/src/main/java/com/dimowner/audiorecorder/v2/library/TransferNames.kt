package com.dimowner.audiorecorder.v2.library

import java.io.File
import java.util.UUID

/** Persist the complete reservation before createDocument so retries cannot adopt a user name. */
internal object TransferNames {
    private val reservation = Regex(".* \\([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\)\\.[^.]+")
    fun reserved(name: String) = reservation.matches(name)
    fun create(name: String): String {
        val file = File(name)
        var stem = file.nameWithoutExtension
        while (stem.toByteArray(Charsets.UTF_8).size > 120) stem = stem.dropLast(1)
        return "$stem (${UUID.randomUUID()}).${file.extension}"
    }
}
