package com.jobradar.app.ui.splash

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.jobradar.app.R
import kotlinx.coroutines.delay

private val SplashBgColor = Color(0xFF090C13)

@Composable
fun SplashScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    muteAudio: Boolean = false,
) {
    val context = LocalContext.current
    var finished by remember { mutableStateOf(false) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun finishOnce() {
        if (!finished) {
            finished = true
            onFinished()
        }
    }

    // Safety fallback in case a device fails to emit completion
    LaunchedEffect(Unit) {
        delay(3_600L)
        finishOnce()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            }
            mediaPlayer = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SplashBgColor)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = ::finishOnce, // tap anywhere to skip
            ),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = true
                    val textureView = this
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(
                            surfaceTexture: SurfaceTexture,
                            viewWidth: Int,
                            viewHeight: Int,
                        ) {
                            val surface = Surface(surfaceTexture)
                            val uri = Uri.parse(
                                "android.resource://${context.packageName}/${R.raw.splash_animation_android_9x16}"
                            )
                            val player = MediaPlayer().apply {
                                setSurface(surface)
                                setDataSource(context, uri)
                                isLooping = false
                                setOnVideoSizeChangedListener { _, videoW, videoH ->
                                    if (videoW > 0 && videoH > 0) {
                                        applyCenterCrop(
                                            textureView = textureView,
                                            viewWidth = viewWidth,
                                            viewHeight = viewHeight,
                                            videoWidth = videoW,
                                            videoHeight = videoH,
                                        )
                                    }
                                }
                                setOnPreparedListener { mp ->
                                    if (muteAudio) mp.setVolume(0f, 0f)
                                    mp.start()
                                }
                                setOnCompletionListener { finishOnce() }
                                setOnErrorListener { _, _, _ ->
                                    finishOnce()
                                    true
                                }
                                prepareAsync()
                            }
                            mediaPlayer = player
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            val mp = mediaPlayer ?: return
                            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                                applyCenterCrop(
                                    textureView = textureView,
                                    viewWidth = width,
                                    viewHeight = height,
                                    videoWidth = mp.videoWidth,
                                    videoHeight = mp.videoHeight,
                                )
                            }
                        }

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            runCatching {
                                mediaPlayer?.stop()
                                mediaPlayer?.release()
                            }
                            mediaPlayer = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                }
            },
        )
    }
}

private fun applyCenterCrop(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    videoWidth: Int,
    videoHeight: Int,
) {
    val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
    val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()

    val (scaleX, scaleY) = if (videoRatio > viewRatio) {
        (videoRatio / viewRatio) to 1f
    } else {
        1f to (viewRatio / videoRatio)
    }

    val matrix = Matrix().apply {
        setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
    }
    textureView.setTransform(matrix)
}
