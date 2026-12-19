package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class AlbumVideoTest {
    @Test fun logicalReadsNeverReachTheJpegOrOtherSegments() {
        val file = File.createTempFile("album", ".jpeg")
        try {
            file.writeBytes(ByteArray(24) { it.toByte() })
            AlbumVideo(file, Clip(6, 11, "-1")).use { video ->
                val buffer = ByteArray(20)
                assertEquals(11L, video.remaining(0, -1))
                assertEquals(4L, video.remaining(7, Long.MAX_VALUE))
                assertEquals(2L, video.remaining(3, 2))
                assertEquals(3, video.read(8, buffer, 3, 20))
                assertArrayEquals(byteArrayOf(14, 15, 16), buffer.sliceArray(3..5))
                assertEquals(11, video.read(0, buffer, 0, buffer.size))
                assertArrayEquals(ByteArray(11) { (6 + it).toByte() }, buffer.copyOf(11))
                assertEquals(-1, video.read(11, buffer, 0, 1))
                assertThrows(IOException::class.java) { video.remaining(-1, 4) }
                assertThrows(IOException::class.java) { video.remaining(12, -1) }
                assertThrows(IOException::class.java) { video.remaining(5, -5) }
            }
            for (clip in listOf(Clip(-1, 12, ""), Clip(0, 0, ""), Clip(Long.MAX_VALUE, 1, ""), Clip(3, 22, ""))) {
                assertThrows(IllegalStateException::class.java) { AlbumVideo(file, clip) }
            }
        } finally {
            file.delete()
        }
    }
}
