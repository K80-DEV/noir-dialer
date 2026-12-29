package dev.k80.noir.dialer.ui

import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

/** The picture or silent video behind a ringing call. Darker at the top and bottom, where text and buttons are. */
@Composable
fun RingBackground(file: File) = Box(Modifier.fillMaxSize()) {
    if (file.extension == "video") AndroidView({ context -> TextureView(context).apply { surfaceTextureListener = Film(file, this) } }, Modifier.fillMaxSize())
    else {
        val picture by loaded<androidx.compose.ui.graphics.ImageBitmap?>(null, file.path, file.lastModified()) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    // A camera picture would take 200 MB of memory at full size.
                    decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 2400))
                }.asImageBitmap()
            }.getOrNull()
        }
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0xCC000000), 0.4f to Color(0x33000000), 0.65f to Color(0x33000000), 1f to Color(0xCC000000))))
}

private class Film(private val file: File, private val view: TextureView) : TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val made = MediaPlayer()
        player = made
        runCatching {
            made.setDataSource(file.path)
            made.setSurface(Surface(texture))
            made.isLooping = true
            made.setVolume(0f, 0f)
            made.setOnVideoSizeChangedListener { _, w, h -> fill(w, h) }
            made.setOnPreparedListener { it.start() }
            made.setOnErrorListener { _, _, _ -> true }
            made.prepareAsync()
        }
    }

    /** Fills the whole screen without stretching. */
    private fun fill(w: Int, h: Int) {
        if (w == 0 || h == 0 || view.width == 0) return
        val scale = maxOf(view.width / w.toFloat(), view.height / h.toFloat())
        view.setTransform(Matrix().apply { setScale(w * scale / view.width, h * scale / view.height, view.width / 2f, view.height / 2f) })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { player?.let { fill(it.videoWidth, it.videoHeight) } }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { player?.release(); player = null; return true }
}
