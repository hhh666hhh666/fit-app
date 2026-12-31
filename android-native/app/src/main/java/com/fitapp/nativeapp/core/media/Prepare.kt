package com.fitapp.nativeapp

import android.content.Context
import android.graphics.*
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.EOFException
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import okio.buffer
import okio.source

internal fun originalMode(options:Obj,bytes:Long,canKeep:Boolean):String? = when {
    options.str("photoQuality")=="lossless" -> "lossless"
    canKeep && options.optBoolean("smallPhotoOriginal",true) &&
        bytes<=options.optDouble("smallPhotoMb",2.0)*1048576 -> "small"
    else -> null
}

// 队列仍可并发传输两张图片，只在占用整张位图的解码和压缩阶段互斥。
private val jpegMemory = Mutex()

private suspend fun Dimensions.jpeg(source: File, out: File, edge: Int, quality: Int) = jpegMemory.withLock {
    val max = maxOf(width, height)
    var sample = 1
    while (max / sample / 2 >= edge) sample *= 2
    val direct = !flipped && rotation == 0 && max <= edge
    val pixels = ((width.toLong() + sample - 1) / sample) * ((height.toLong() + sample - 1) / sample)
    // 原尺寸正向图复用同一张 ARGB 位图，最多占一半堆预算。旋转、镜像或缩放仍按原预算预留副本。
    val heap = Runtime.getRuntime().maxMemory()
    val budget = if (direct) heap / 8 else heap / 12
    require(pixels <= budget) { "图片分辨率过高，请选小图或无损上传" }
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        // 新放行的大图按每像素 4 字节估算，不解码为半精度浮点宽色域位图。
        if (pixels > heap / 12) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }
    val decoded = BitmapFactory.decodeFile(source.path, options) ?: error("图片解码失败")
    try {
        currentCoroutineContext().ensureActive()
        val image = if (direct) decoded else {
            val factor = minOf(edge.toFloat() / max, 1f) * sample
            val matrix = Matrix().apply {
                if (flipped) postScale(-1f, 1f)
                postRotate(rotation.toFloat())
                postScale(factor, factor)
            }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        }
        try {
            out.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, quality, it)) }
        } finally {
            if (image !== decoded) image.recycle()
        }
    } finally {
        decoded.recycle()
    }
}

private fun animatedWebp(source:File):Boolean = source.inputStream().use { input ->
    val header=ByteArray(21)
    if(input.read(header)!=header.size) return@use true
    String(header,12,4,Charsets.US_ASCII)=="VP8X" && (header[20].toInt() and 2)!=0
}

// BitmapFactory 只解首帧。按块跳过调色板、扩展和压缩数据，避免把内容中的 0x2C 当成新帧。
private fun singleFrameGif(source:File):Boolean = try {
    source.source().buffer().use { input ->
        fun byte() = input.readByte().toInt() and 0xff
        fun colorTable(flags:Int) {
            if((flags and 0x80)!=0) input.skip(6L shl (flags and 7))
        }
        if(input.readUtf8(6) !in listOf("GIF87a","GIF89a")) return@use false
        input.skip(4) // 画布宽高
        val flags=byte()
        input.skip(2)
        colorTable(flags)
        var seen=false
        while(!input.exhausted()) {
            val block=byte()
            when(block) {
                0x3b -> return@use seen && input.exhausted()
                0x21 -> input.skip(1) // 扩展标签
                0x2c -> {
                    if(seen) return@use false
                    seen=true
                    input.skip(8) // 帧位置和宽高
                    colorTable(byte())
                    if(byte() !in 2..8) return@use false
                }
                else -> return@use false
            }
            var size=byte()
            if(block==0x2c && size==0) return@use false
            while(size>0) {
                input.skip(size.toLong())
                size=byte()
            }
        }
        false
    }
} catch(_:EOFException) { false }

private fun metadata(source:File,name:String,quality:String):Obj {
    val info=json("quality" to quality,"fileName" to name.take(255),"originalBytes" to source.length())
    runCatching {
        val exif=ExifInterface(source)
        fun field(key:String,vararg tags:String) {
            val value=tags.mapNotNull { exif.getAttribute(it) }.joinToString(" ")
            if(value.isNotEmpty()) info.put(key,value.take(if(key=="takenAt")40 else 128))
        }
        field("takenAt","DateTimeOriginal")
        field("camera","Make","Model")
        field("lens","LensModel")
        field("exposure","ExposureTime","FNumber","PhotographicSensitivity")
    }
    return info
}

internal suspend fun prepare(context:Context,task:Upload,options:Obj?,dir:File,progress:(Int)->Unit):MultipartBody {
    val resolver=context.contentResolver
    val source=File(dir,"source")
    val jpeg=File(dir,"still.jpg")
    val packed=File(dir,"motion.jpg")
    requireNotNull(resolver.openInputStream(task.uri)) { "图片不可用，请重新选择" }.use { input ->
        source.outputStream().use { output ->
            val buf=ByteArray(32768)
            while(true) {
                currentCoroutineContext().ensureActive()
                val n=input.read(buf)
                if(n<0) break
                output.write(buf,0,n)
                require(output.channel.position()<=128L*1048576) { "原件太大，无法处理" }
            }
        }
    }
    val dim=dimensions { source.inputStream() }
    var mime=dim.mime
    var file=source
    val body=MultipartBody.Builder().setType(MultipartBody.FORM)
    if(task.ai) {
        dim.jpeg(source,jpeg,1600,85)
        file=jpeg
    } else if(options!=null) {
        val quality=options.str("photoQuality","high")
        val name=runCatching {
            resolver.query(task.uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                if(it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty()
        val info=metadata(source,name,quality)
        val canKeep=mime in setOf("image/jpeg","image/png","image/webp")
        val mode=originalMode(options,source.length(),canKeep)
        if(mode!=null) {
            info.put("action",mode)
            if(mode=="small") info.put("thresholdMb",options.optDouble("smallPhotoMb",2.0))
        } else {
            require(mime!="image/gif" || singleFrameGif(source)) {
                "不支持上传 GIF 动图或不完整的 GIF，请选择静态图片"
            }
            val edge=if(quality=="low") 1600 else Int.MAX_VALUE
            val q=when(quality) { "low" -> 70; "medium" -> 80; else -> 90 }
            val motion=runCatching { inspectMotion(source) }
            val clip=motion.getOrNull()
            val candidate=when {
                motion.isFailure || (mime=="image/webp" && animatedWebp(source)) -> null
                clip!=null -> runCatching {
                    clip.validateVideo(source)
                    dim.jpeg(source,jpeg,edge,q)
                    clip.pack(source,jpeg,packed)
                    dimensions { packed.inputStream() }
                    packed
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                else -> { dim.jpeg(source,jpeg,edge,q); jpeg }
            }
            when {
                candidate==null -> info.put("action","motionFallback")
                canKeep && candidate.length()>=source.length() && (clip!=null || maxOf(dim.width,dim.height)<=edge) ->
                    info.put("action","noSaving")
                else -> {
                    file=candidate
                    info.put("action","jpeg").put("originalWidth",dim.width).put("originalHeight",dim.height).put("jpegQuality",q)
                }
            }
        }
        body.addFormDataPart("info","info.json",info.asBody())
    } else require(mime=="image/jpeg" || mime=="image/png") { "请选择 JPEG 或 PNG" }
    if(file!=source) mime="image/jpeg"
    require(mime in listOf("image/jpeg","image/png","image/webp")) { "原件格式不支持，请选择 JPEG、PNG 或 WebP" }
    require(file.length() in 1..50L*1048576) { "上传文件为空或超过 50 MB" }
    task.fields.forEach { (key,value) -> body.addFormDataPart(key,value) }
    val bytes=file.length()
    val media=mime.toMediaType()
    return body.addFormDataPart("file","photo."+mime.substringAfter('/'),object:RequestBody() {
        override fun contentType()=media
        override fun contentLength()=bytes
        override fun isOneShot()=true
        override fun writeTo(sink:BufferedSink) {
            file.source().use { src ->
                var written=0L
                var previous=-1
                while(written<bytes) {
                    val n=minOf(bytes-written,32768L)
                    sink.write(src,n)
                    written+=n
                    val p=(written*100/bytes).toInt()
                    if(p!=previous) { previous=p;progress(p) }
                }
            }
        }
    }).build()
}
