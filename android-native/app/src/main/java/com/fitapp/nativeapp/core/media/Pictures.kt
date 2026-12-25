package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.*
import java.io.File
import kotlinx.coroutines.*
import kotlin.math.roundToInt

internal fun versionedAvatarPath(path:String,version:String):String {
    if(version.isEmpty()) return path
    val separator=if('?' in path) '&' else '?'
    return "$path${separator}v=$version"
}

@Composable
internal fun RemoteImage(app:FitApp,path:String,modifier:Modifier,fit:Boolean=false) {
    var retry by remember { mutableIntStateOf(0) }
    val version=if(path.startsWith("/account/avatars")) app.pref("avatarVersion") else ""
    val target=versionedAvatarPath(path,version)
    var error by remember(target,app.epoch,retry) { mutableStateOf(false) }
    val file by produceState<File?>(null,target,app.epoch,retry) {
        value=null
        try { value=app.picture(target) }
        catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    Box(modifier,contentAlignment=Alignment.Center) {
        when {
            error -> Chip("重试") { retry++ }
            file!=null -> AsyncImage(model=file,contentDescription="照片",imageLoader=app.images,
                contentScale=if(fit) ContentScale.Fit else ContentScale.Crop,
                modifier=Modifier.fillMaxSize(),onError={error=true})
            else -> CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
        }
    }
}

internal fun FitApp.loader()=mediaImageLoader(context)

internal fun mediaImageLoader(context:Context)=ImageLoader.Builder(context).components {
    if(Build.VERSION.SDK_INT>=28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
}.build()

@Composable fun Photo(app:FitApp,path:String,modifier:Modifier=Modifier)=RemoteImage(app,path,modifier)

@Composable fun rememberPickImage(app:FitApp,multiple:Boolean=false,crop:Boolean=false,
                                 onPicked:(List<Uri>)->Unit):()->Unit {
    var chooser by rememberSaveable { mutableStateOf(false) }
    var camera by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pending by rememberSaveable { mutableStateOf<Uri?>(null) }
    val selected by rememberUpdatedState(onPicked)
    fun accept(list:List<Uri>) {
        if(list.isEmpty()) return selected(emptyList())
        if(crop) pending=list.first() else selected(list)
    }
    val many=rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { accept(it) }
    val single=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { accept(listOfNotNull(it)) }
    val capture=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri=camera
        camera=null
        if(ok) accept(listOfNotNull(uri))
        else {
            if(uri!=null) runCatching { app.context.contentResolver.delete(uri,null,null) }
            selected(emptyList())
        }
    }
    if(chooser) Sheet("添加照片",{chooser=false;selected(emptyList())}) {
        Label(if(multiple || crop) "原图可能含定位，实况照片可能含声音。请确认后选择。" else "识别只发送处理后的静态图片。",size=13,color=Muted)
        Action("从相册选择",Modifier.fillMaxWidth()) {
            chooser=false
            runCatching { if(multiple) many.launch("image/*") else single.launch("image/*") }
                .onFailure { app.toast("无法打开相册") }
        }
        Chip("拍照",modifier=Modifier.fillMaxWidth()) {
            chooser=false
            runCatching {
                val folder=File(app.context.cacheDir,"camera").apply { mkdirs() }
                val file=File.createTempFile("photo",".jpg",folder)
                val uri=FileProvider.getUriForFile(app.context,app.context.packageName+".pictures",file)
                camera=uri
                capture.launch(uri)
            }.onFailure { app.toast("无法打开相机") }
        }
    }
    pending?.let { uri ->
        CropSquare(app,{uri},{pending=null}) { area ->
            app.crops[uri.toString()]=area
            pending=null
            selected(listOf(uri))
        }
    }
    return { chooser=true }
}

@Composable fun CropRemote(app:FitApp,path:String,onDismiss:()->Unit,onCrop:(Obj)->Unit) =
    CropSquare(app,{ Uri.fromFile(app.picture(path)) },onDismiss,onCrop)

internal data class Dimensions(val width:Int,val height:Int,val mime:String,val rotation:Int,val flipped:Boolean)

internal fun dimensions(open:()->java.io.InputStream):Dimensions {
    val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    open().use { BitmapFactory.decodeStream(it,null,opt) }
    require(opt.outWidth>0 && opt.outHeight>0) { "图片无法解码，请重新选图" }
    val exif=runCatching { open().use { ExifInterface(it) } }.getOrNull()
    val angle=exif?.rotationDegrees ?: 0
    val swap=angle%180!=0
    return Dimensions(if(swap) opt.outHeight else opt.outWidth,if(swap) opt.outWidth else opt.outHeight,
        opt.outMimeType.orEmpty(),angle,exif?.isFlipped==true)
}

internal fun cropBox(w:Int,h:Int,zoom:Float,x:Float,y:Float):Obj {
    val side=(minOf(w,h)/zoom).roundToInt().coerceIn(1,minOf(w,h))
    return json("x" to ((w-side)*x.coerceIn(0f,1f)).roundToInt(),
        "y" to ((h-side)*y.coerceIn(0f,1f)).roundToInt(),"size" to side)
}

@Composable private fun CropSquare(app:FitApp,source:suspend ()->Uri,onDismiss:()->Unit,onCrop:(Obj)->Unit) {
    var data by remember { mutableStateOf<Pair<Uri,Dimensions>?>(null) }
    LaunchedEffect(Unit) {
        try {
            val uri=source()
            val info=withContext(Dispatchers.IO) {
                dimensions { requireNotNull(app.context.contentResolver.openInputStream(uri)) }
            }
            require(info.mime in listOf("image/jpeg","image/png")) { "请选择 JPEG 或 PNG" }
            data=uri to info
        } catch(e:CancellationException){throw e}
        catch(e:Exception){ app.toast(if(e is IllegalArgumentException) e.message.orEmpty() else "无法读取图片");onDismiss() }
    }
    Sheet("裁剪图片",onDismiss) {
        val (uri,info)=data ?: return@Sheet CircularProgressIndicator()
        var zoom by rememberSaveable { mutableFloatStateOf(1f) }
        var x by rememberSaveable { mutableFloatStateOf(.5f) }
        var y by rememberSaveable { mutableFloatStateOf(.5f) }
        val min=minOf(info.width,info.height).toFloat()
        val w=info.width/min
        val h=info.height/min
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds().background(Viewer)
            .pointerInput(uri) {
                detectTransformGestures { _,pan,scale,_ ->
                    zoom=(zoom*scale).coerceIn(1f,6f)
                    if(w*zoom>1) x=(x-pan.x/size.width/(w*zoom-1)).coerceIn(0f,1f)
                    if(h*zoom>1) y=(y-pan.y/size.height/(h*zoom-1)).coerceIn(0f,1f)
                }
            }) {
            AsyncImage(uri,"裁剪预览",Modifier.fillMaxSize().graphicsLayer {
                scaleX=zoom;scaleY=zoom
                translationX=(.5f-x)*(w*zoom-1)*size.width
                translationY=(.5f-y)*(h*zoom-1)*size.height
            },contentScale=ContentScale.Crop)
        }
        Label("拖动位置，双指或滑动下方调节大小",size=13,color=Muted)
        Slider(zoom,{zoom=it},valueRange=1f..6f)
        Action("使用图片",Modifier.fillMaxWidth()) { onCrop(cropBox(info.width,info.height,zoom,x,y)) }
    }
}
