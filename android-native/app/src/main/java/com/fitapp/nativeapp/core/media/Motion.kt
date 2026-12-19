package com.fitapp.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.*

internal data class Clip(val start:Long, val length:Long, val timestamp:String)
private const val XMP = "http://ns.adobe.com/xap/1.0/\u0000"

// null means a still. Any ambiguous JPEG must go through the original-file fallback.
internal fun inspectMotion(file:File):Clip? = RandomAccessFile(file,"r").use { input ->
    if (input.readUnsignedShort()!=0xffd8) return null
    var xml=""
    while (true) {
        require(input.filePointer<262144 && input.read()==255)
        var marker=input.readUnsignedByte()
        while(marker==255) marker=input.readUnsignedByte()
        if(marker==218 || marker==217) break
        if(marker==1 || marker in 208..215) continue
        val size=input.readUnsignedShort()-2
        require(marker!=0 && size>=0 && input.filePointer+size<=262144)
        if(marker==225) {
            val payload=ByteArray(size).also(input::readFully).toString(Charsets.ISO_8859_1)
            if(payload.startsWith(XMP) && ("MotionPhoto" in payload || "MicroVideo" in payload)) {
                require(xml.isEmpty())
                xml=payload
            }
        } else input.seek(input.filePointer+size)
    }
    if(xml.isEmpty()) {
        input.seek(input.length()-2)
        require(input.readUnsignedShort()==0xffd9)
        return null
    }
    fun String.attr(name:String)=Regex("""(?:\s|:)$name\s*=\s*["']([^"']*)["']""").find(this)?.groupValues?.get(1)
    val items=Regex("""<[\w.-]+:Item\b[^>]*>""").findAll(xml).map { it.value }.toList()
    require(xml.attr("MotionPhoto")=="1" && xml.attr("MotionPhotoVersion")=="1")
    require(items.size==2 && items[0].attr("Semantic")=="Primary" && items[1].attr("Semantic")=="MotionPhoto")
    require(items[1].attr("Mime")=="video/mp4" && items.all { (it.attr("Padding") ?: "0")=="0" })
    val ts=xml.attr("MotionPhotoPresentationTimestampUs") ?: "-1"
    require(ts.matches(Regex("""-1|\d{1,16}""")))
    val length=items[1].attr("Length")!!.also { require(it.matches(Regex("""\d{1,9}"""))) }.toLong()
    val offset=input.length()-length
    require(length>=24 && offset>=input.filePointer+2)
    input.seek(offset-2)
    require(input.readUnsignedShort()==0xffd9)
    var moov=false
    var data=false
    while(input.filePointer<input.length()) {
        val pos=input.filePointer
        val n=input.readInt().toLong() and 0xffffffffL
        val type=input.readInt()
        val size=when(n) { 1L -> input.readLong(); 0L -> input.length()-pos; else -> n }
        require(size>=(if(n==1L) 16 else 8) && size<=input.length()-pos)
        if(pos==offset) require(type==0x66747970)
        if(type==0x6d6f6f76) moov=true
        if(type==0x6d646174) data=true
        input.seek(pos+size)
    }
    require(moov && data)
    Clip(offset,length,ts)
}

internal fun Clip.validateVideo(file:File) {
    val reader=MediaExtractor()
    try {
        FileInputStream(file).use { reader.setDataSource(it.fd,start,length) }
        require((0 until reader.trackCount).any {
            reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
        })
    } finally { reader.release() }
}

internal fun Clip.pack(source:File,jpeg:File,output:File) {
    val header=(XMP+"""<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/"
        xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="$timestamp">
        <Container:Directory><rdf:Seq><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li>
        <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" Item:Padding="0"/></rdf:li>
        </rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>""").toByteArray()
    DataOutputStream(output.outputStream().buffered()).use { out ->
        out.writeShort(0xffd8)
        out.writeShort(0xffe1)
        out.writeShort(header.size+2)
        out.write(header)
        jpeg.inputStream().use { require(it.skip(2)==2L); it.copyTo(out) }
        source.inputStream().use { it.channel.position(start); require(it.copyTo(out)==length) }
    }
    val packed=checkNotNull(inspectMotion(output))
    check(packed.length==length && packed.timestamp==timestamp)
    RandomAccessFile(output,"r").use { a ->
        RandomAccessFile(source,"r").use { b ->
            a.seek(packed.start)
            b.seek(start)
            val x=ByteArray(32768)
            val y=ByteArray(x.size)
            while(a.filePointer<a.length()) {
                val n=minOf(x.size.toLong(),a.length()-a.filePointer).toInt()
                a.readFully(x,0,n)
                b.readFully(y,0,n)
                check(x.contentEquals(y))
            }
        }
    }
}
