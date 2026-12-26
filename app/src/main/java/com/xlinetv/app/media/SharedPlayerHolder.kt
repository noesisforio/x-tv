package com.xlinetv.app.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.xlinetv.app.data.ProxyHttpClient
import com.xlinetv.app.data.XApiClient

/**
 * Single reused ExoPlayer instance for old Android 5.0 TVs.
 * Prevents multiple MediaCodec decoder allocations (which crash low-RAM boxes)
 * and routes all HLS/MP4 video traffic through ProxyHttpClient.
 */
object SharedPlayerHolder {

    @Volatile
    private var player: ExoPlayer? = null
    private var lastClientHash: Int = 0

    @OptIn(UnstableApi::class)
    @Synchronized
    fun acquire(context: Context, httpClient: ProxyHttpClient): ExoPlayer {
        val currentHash = System.identityHashCode(httpClient.client())
        val existing = player
        if (existing != null && lastClientHash == currentHash) {
            return existing
        }
        existing?.release()

        // Tight buffer settings to keep memory low on 1GB TVs
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 4_000,
                /* maxBufferMs = */ 15_000,
                /* bufferForPlaybackMs = */ 1_200,
                /* bufferForPlaybackAfterRebufferMs = */ 2_500
            )
            .setTargetBufferBytes(8 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val dsFactory = OkHttpDataSource.Factory(httpClient.client())
            .setUserAgent(XApiClient.DESKTOP_UA)
            .setDefaultRequestProperties(
                mapOf("Referer" to "https://x.com/")
            )

        val created = ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .build().apply {
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            }

        player = created
        lastClientHash = currentHash
        return created
    }

    @Synchronized
    fun stopAndDetach() {
        player?.apply {
            playWhenReady = false
            stop()
            clearMediaItems()
        }
    }

    @Synchronized
    fun release() {
        player?.release()
        player = null
        lastClientHash = 0
    }
}
