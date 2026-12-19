package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException

class AlbumExportTest {
    @Test fun exactBytesSurviveAndPartialOrExcessDataIsRejected() {
        val data = ByteArray(65539) { it.toByte() }
        val output = ByteArrayOutputStream()
        copyAlbumFile(data.inputStream(), output, data.size.toLong()) {}
        assertArrayEquals(data, output.toByteArray())
        for (wrong in listOf(65538L, 65540L, 0L)) {
            assertThrows(IllegalStateException::class.java) {
                copyAlbumFile(data.inputStream(), ByteArrayOutputStream(), wrong) {}
            }
        }
        val partial = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            copyAlbumFile(data.inputStream(), partial, data.size.toLong()) {
                if (partial.size() > 0) throw CancellationException()
            }
        }
        assertTrue(partial.size() < data.size)
    }

    @Test fun saveIsBoundToSessionKindIdAndOriginal() {
        val file = File.createTempFile("album", ".jpeg")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3))
            val request = AlbumExport(4, "/diet/photos/4", file, "image/jpeg", file.length())
            assertTrue(request.matches(4, "/diet/photos/4"))
            assertFalse(request.matches(4, "/diary/photos/4"))
            assertFalse(request.matches(4, "/diet/photos/5"))
            assertFalse(request.matches(5, "/diet/photos/4"))
            file.writeBytes(byteArrayOf(1))
            assertFalse(request.matches(4, "/diet/photos/4"))
        } finally {
            file.delete()
        }
    }
}
