package com.xlinetv.app.media

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.request.RequestOptions
import com.xlinetv.app.data.ProxyHttpClient
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * Registers a zero-annotation-processor OkHttp Glide loader that dynamically respects
 * live proxy changes and enforces RGB_565 to halve bitmap RAM on 1GB Android 5.0 TVs.
 */
object ProxyGlideRegistrar {

    val lowMemOptions: RequestOptions = RequestOptions()
        .format(DecodeFormat.PREFER_RGB_565)
        .disallowHardwareConfig()

    fun register(context: Context, httpClient: ProxyHttpClient) {
        Glide.get(context).registry.replace(
            GlideUrl::class.java,
            InputStream::class.java,
            DynamicOkHttpFactory(httpClient)
        )
    }

    private class DynamicOkHttpFactory(
        private val httpClient: ProxyHttpClient
    ) : ModelLoaderFactory<GlideUrl, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> =
            DynamicOkHttpLoader(httpClient)

        override fun teardown() = Unit
    }

    private class DynamicOkHttpLoader(
        private val httpClient: ProxyHttpClient
    ) : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(
            model: GlideUrl,
            width: Int,
            height: Int,
            options: Options
        ): ModelLoader.LoadData<InputStream> =
            ModelLoader.LoadData(model, DynamicOkHttpFetcher(httpClient, model))

        override fun handles(model: GlideUrl): Boolean = true
    }

    private class DynamicOkHttpFetcher(
        private val httpClient: ProxyHttpClient,
        private val url: GlideUrl
    ) : DataFetcher<InputStream> {

        @Volatile
        private var call: Call? = null
        private var stream: InputStream? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            val builder = Request.Builder().url(url.toStringUrl())
            url.headers.forEach { (k, v) -> builder.addHeader(k, v) }
            val activeCall = httpClient.client().newCall(builder.build())
            call = activeCall
            activeCall.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    callback.onLoadFailed(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = response.body
                    if (!response.isSuccessful || body == null) {
                        response.close()
                        callback.onLoadFailed(IOException("HTTP ${response.code}"))
                        return
                    }
                    stream = body.byteStream()
                    callback.onDataReady(stream)
                }
            })
        }

        override fun cleanup() {
            try {
                stream?.close()
            } catch (_: Exception) {
            }
            stream = null
        }

        override fun cancel() {
            call?.cancel()
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE
    }
}
