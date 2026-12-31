package com.fitapp.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import okhttp3.MultipartBody
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun writeLargeJpeg(source: File) {
    val width = 5472
    val height = 3648
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
    try {
        // 纯色图重编码可能不省空间而回传原件。只在一角加固定噪声，避免分配整图像素数组。
        val random = Random(42)
        val patch = IntArray(256 * 256) { random.nextInt() or Color.BLACK }
        bitmap.setPixels(patch, 0, 256, 0, 0, 256, 256)
        source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
    } finally { bitmap.recycle() }
}

class PreparePayloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val temp = TemporaryFolder(context.cacheDir)

    private fun payload(
        source: File, options: Obj?, ai: Boolean = false, progress: (Int) -> Unit = {}
    ): MultipartBody {
        val path = if (ai) "/food-recognition/meal" else if (options != null) "/diary/photos" else "/avatar"
        val task = Upload(path, Uri.fromFile(source), "test", mapOf("note" to "午餐"), "", ai, "test", {}, {})
        return runBlocking { prepare(context, task, options, temp.newFolder(), progress) }
    }

    private fun MultipartBody.part(name: String) =
        parts.single { it.headers?.get("Content-Disposition")?.contains("name=\"$name\"") == true }

    private fun MultipartBody.Part.bytes() = Buffer().also { body.writeTo(it) }.readByteArray()

    private fun MultipartBody.image(mime: String, width: Int, height: Int): ByteArray {
        val file = part("file")
        assertEquals(mime, file.body.contentType().toString())
        val filename = "photo.${mime.substringAfter('/')}"
        assertTrue(file.headers?.get("Content-Disposition")?.contains("filename=\"$filename\"") == true)
        assertTrue(file.body.isOneShot())
        val bytes = file.bytes()
        assertEquals(bytes.size.toLong(), file.body.contentLength())
        assertEquals(mime, dimensions { bytes.inputStream() }.mime)
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(width, image.width)
            assertEquals(height, image.height)
        } finally { image.recycle() }
        return bytes
    }

    // 固定噪声让 PNG 超出默认小图阈值，避免压缩档走保留原件分支。
    private fun noisyPng(): File {
        val file = temp.newFile()
        val bitmap = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888)
        try {
            val random = Random(42)
            val pixels = IntArray(bitmap.width)
            repeat(bitmap.height) { y ->
                for (x in pixels.indices) pixels[x] = random.nextInt() or Color.BLACK
                bitmap.setPixels(pixels, 0, pixels.size, 0, y, pixels.size, 1)
            }
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        assertTrue(file.length() > 2L * 1048576)
        return file
    }

    @Test fun photoTiersAndRecognitionBuildDecodableMultipartFiles() {
        val source = noisyPng()
        for ((tier, quality) in listOf("lossless" to null, "high" to 90, "medium" to 80, "low" to 70)) {
            val progress = mutableListOf<Int>()
            val body = payload(source, json("photoQuality" to tier)) { progress += it }
            assertEquals(MultipartBody.FORM, body.type)
            assertEquals(3, body.parts.size)
            assertEquals("午餐", body.part("note").bytes().toString(Charsets.UTF_8))
            val metadata = body.part("info")
            assertEquals("json", metadata.body.contentType()?.subtype)
            val info = Obj(metadata.bytes().toString(Charsets.UTF_8))
            assertEquals(tier, info.getString("quality"))
            assertEquals(source.length(), info.getLong("originalBytes"))
            if (quality == null) {
                assertEquals("lossless", info.getString("action"))
                assertFalse(info.has("jpegQuality"))
                assertArrayEquals(source.readBytes(), body.image("image/png", 2000, 1000))
            } else {
                assertEquals("jpeg", info.getString("action"))
                assertEquals(quality, info.getInt("jpegQuality"))
                assertEquals(2000, info.getInt("originalWidth"))
                assertEquals(1000, info.getInt("originalHeight"))
                val width = if (tier == "low") 1600 else 2000
                assertTrue(body.image("image/jpeg", width, width / 2).size < source.length())
            }
            assertEquals(100, progress.last())
            assertTrue(progress.zipWithNext().all { (a, b) -> a in 0 until b && b <= 100 })
        }
        val ai = payload(source, options = null, ai = true)
        assertEquals(2, ai.parts.size)
        assertEquals("午餐", ai.part("note").bytes().toString(Charsets.UTF_8))
        ai.image("image/jpeg", 1600, 800)
    }

    @Test fun highAndMediumReencodeTwentyMegapixelJpegAtFullResolutionWithoutGps() {
        val width = 5472
        val height = 3648
        val source = temp.newFile()
        writeLargeJpeg(source)
        ExifInterface(source).apply {
            setLatLong(0.0, 0.0)
            saveAttributes()
        }
        assertNotNull(ExifInterface(source).latLong)

        for ((tier, quality) in listOf("high" to 90, "medium" to 80)) {
            val body = payload(source, json("photoQuality" to tier, "smallPhotoOriginal" to false))
            val info = Obj(body.part("info").bytes().toString(Charsets.UTF_8))
            // 合成原件只有定位标签，上传说明也不应带出坐标。
            assertEquals(
                setOf("quality", "fileName", "originalBytes", "action", "originalWidth", "originalHeight", "jpegQuality"),
                info.keys().asSequence().toSet()
            )
            assertEquals(tier, info.getString("quality"))
            assertEquals("jpeg", info.getString("action"))
            assertEquals(quality, info.getInt("jpegQuality"))
            assertEquals(width, info.getInt("originalWidth"))
            assertEquals(height, info.getInt("originalHeight"))
            val bytes = body.part("file").bytes()
            assertTrue(bytes.size < source.length())
            // 只读上传文件的尺寸，避免测试再次解码整张大图。
            val output = dimensions { bytes.inputStream() }
            assertEquals("image/jpeg", output.mime)
            assertEquals(width, output.width)
            assertEquals(height, output.height)
            val exif = bytes.inputStream().use { ExifInterface(it) }
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))
        }
    }

    // 2×2 GIF89a。注释中的逗号和分号与图像块和结束符同值。两帧分别为红色和蓝色。
    @Test fun onlySingleFrameGifCanBeConvertedForPhotos() {
        val still = temp.newFile().apply { writeBytes(syntheticGif(animated = false)) }
        val animation = temp.newFile().apply { writeBytes(syntheticGif(animated = true)) }
        assertEquals("image/gif", dimensions { animation.inputStream() }.mime)
        for (tier in listOf("high", "medium", "low")) {
            val options = json("photoQuality" to tier, "smallPhotoOriginal" to (tier == "high"))
            payload(still, options).image("image/jpeg", 2, 2)
            val error = assertThrows(IllegalArgumentException::class.java) { payload(animation, options) }
            assertTrue(error.message.orEmpty().contains("GIF 动图"))
        }
        for (file in listOf(still, animation)) {
            assertThrows(IllegalArgumentException::class.java) { payload(file, json("photoQuality" to "lossless")) }
            assertThrows(IllegalArgumentException::class.java) { payload(file, options = null) }
        }
        payload(animation, options = null, ai = true).image("image/jpeg", 2, 2)
    }

    @Test fun damagedFilesCannotBePreparedForPhotos() {
        val still = syntheticGif(animated = false)
        val incomplete = listOf(
            byteArrayOf(), "GIF89a".toByteArray(), still.copyOf(still.size - 1),
            still.copyOf(still.size - 4), syntheticGif(animated = true).copyOf(still.size + 3)
        )
        for (bytes in incomplete) {
            val file = temp.newFile().apply { writeBytes(bytes) }
            assertThrows(IllegalArgumentException::class.java) { payload(file, json("photoQuality" to "high")) }
        }
    }
}

internal fun syntheticGif(animated: Boolean) = Buffer().apply {
    writeUtf8("GIF89a")
    write("02000200f20000ff0000fe0000fd0000fc00000000ff0000fe0000fd0000fc".decodeHex())
    write("21fe022c3b00".decodeHex())
    val frame = "21f904040a0000002c0000000002000200000303".decodeHex()
    write(frame).write("08219300".decodeHex())
    if (animated) write(frame).write("48659700".decodeHex())
    writeByte(0x3b)
}.readByteArray()
