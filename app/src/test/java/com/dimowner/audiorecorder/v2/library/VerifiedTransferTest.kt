package com.dimowner.audiorecorder.v2.library

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest

class VerifiedTransferTest {
    @Test fun retainedSourceIsPlayableWhenDestinationOrCleanupFails() {
        val entry = LibraryEntry(1, "root", "folder", "", sourcePath = "/private/source.m4a",
            documentUri = "content://documents/audio", state = LibraryEntry.READY, error = "Unavailable")
        val snapshot = LibrarySnapshot(entries = mapOf(1L to entry))
        assertEquals(entry.sourcePath, snapshot.playbackLocation(entry.documentUri))
        assertEquals("/other.wav", snapshot.playbackLocation("/other.wav"))
    }

    @Test fun successfulCleanupUsesExternalDocumentWithoutAnAppCopy() {
        val entry = LibraryEntry(1, "root", "folder", "", documentUri = "content://documents/audio",
            state = LibraryEntry.READY)
        val snapshot = LibrarySnapshot(entries = mapOf(1L to entry))
        assertEquals(entry.documentUri, snapshot.playbackLocation(entry.documentUri))
    }

    private class Port : TransferPort {
        val files = mutableMapOf("source" to "audio data".toByteArray())
        var entry = LibraryEntry(1, "root", "folder", "Meetings", sourcePath = "source", targetName = "reserved.m4a")
        var location = "source"
        var copies = 0
        var creations = 0
        var failSaveAfterCreate = false
        var failCommit = false
        var failDelete = false
        var corruptCopy = false
        var changeSource = false
        override fun save(entry: LibraryEntry) {
            if (failSaveAfterCreate && entry.documentUri.isNotEmpty()) throw IOException("Stopped before URI persistence")
            this.entry = entry
        }
        override fun digest(path: String): String = MessageDigest.getInstance("SHA-256")
            .digest(files[path] ?: throw IOException("Unavailable"))
            .joinToString("") { "%02x".format(it) }
        override fun obtainTarget(entry: LibraryEntry): String {
            if ("document" !in files) { files["document"] = byteArrayOf(); creations++ }
            return "document"
        }
        override fun copy(source: String, target: String) {
            copies++
            files[target] = if (corruptCopy) "incomplete".toByteArray() else files.getValue(source).copyOf()
            if (changeSource) files[source] = "edited source".toByteArray()
        }
        override fun commit(entry: LibraryEntry) {
            if (failCommit) throw IOException("Database commit failed")
            location = entry.documentUri
            this.entry = entry
        }
        override fun sourceExists(path: String) = path in files
        override fun deleteSource(path: String): Boolean = if (failDelete) false else files.remove(path) != null
    }

    @Test fun successfulTransferVerifiesCommitsThenRemovesSource() {
        val port = Port()
        VerifiedTransfer(port).run(port.entry)
        assertEquals("document", port.location)
        assertFalse("source" in port.files)
        assertEquals(LibraryEntry.READY, port.entry.state)
        assertEquals("", port.entry.sourcePath)
    }

    @Test fun corruptCopyNeverChangesLocationOrDeletesSource() {
        val port = Port().apply { corruptCopy = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertEquals("source", port.location)
        assertTrue("source" in port.files)
    }

    @Test fun sourceEditedDuringCopyIsRetained() {
        val port = Port().apply { changeSource = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertEquals("source", port.location)
        assertTrue("source" in port.files)
    }

    @Test fun databaseFailureLeavesBothCopiesAndRetryReusesVerifiedDocument() {
        val port = Port().apply { failCommit = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertEquals("source", port.location)
        assertTrue("source" in port.files)
        port.failCommit = false
        VerifiedTransfer(port).run(port.entry)
        assertEquals(1, port.creations)
        assertEquals(1, port.copies)
        assertFalse("source" in port.files)
    }

    @Test fun interruptedPartialCopyIsOverwrittenOnRetryWithoutCreatingAnotherDocument() {
        val port = Port().apply { corruptCopy = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        port.corruptCopy = false
        VerifiedTransfer(port).run(port.entry)
        assertEquals(1, port.creations)
        assertEquals(2, port.copies)
        assertEquals("document", port.location)
    }

    @Test fun crashBetweenCreationAndUriPersistenceRecoversReservedDocument() {
        val port = Port().apply { failSaveAfterCreate = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertEquals("", port.entry.documentUri)
        port.failSaveAfterCreate = false
        VerifiedTransfer(port).run(port.entry)
        assertEquals(1, port.creations)
        assertEquals("document", port.location)
    }

    @Test fun cleanupFailureResumesAfterCommitWithoutCopyingAgain() {
        val port = Port().apply { failDelete = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertEquals("document", port.location)
        assertEquals(LibraryEntry.READY, port.entry.state)
        assertEquals("source", port.entry.sourcePath)
        port.failDelete = false
        VerifiedTransfer(port).run(port.entry)
        assertEquals(1, port.copies)
        assertEquals("", port.entry.sourcePath)
    }

    @Test fun changedDestinationAfterCommitDoesNotRemoveRetainedSource() {
        val port = Port().apply { failDelete = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        port.files["document"] = "externally edited".toByteArray()
        port.failDelete = false
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertTrue("source" in port.files)
    }

    @Test fun crashAfterRemovingSourceOnlyFinishesJournalCleanup() {
        val port = Port().apply { failDelete = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        port.files.remove("source")
        VerifiedTransfer(port).run(port.entry)
        assertEquals("", port.entry.sourcePath)
        assertEquals(1, port.copies)
    }

    @Test fun missingDestinationAfterCommitRetainsSource() {
        val port = Port().apply { failDelete = true }
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        port.files.remove("document")
        port.failDelete = false
        assertThrows(IOException::class.java) { VerifiedTransfer(port).run(port.entry) }
        assertTrue("source" in port.files)
    }
}
