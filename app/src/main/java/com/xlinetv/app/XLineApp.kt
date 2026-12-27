package com.xlinetv.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.bumptech.glide.Glide
import com.xlinetv.app.data.HistoryStore
import com.xlinetv.app.data.PrefsStore
import com.xlinetv.app.data.ProxyHttpClient
import com.xlinetv.app.data.TweetTranslator
import com.xlinetv.app.data.XApiClient
import com.xlinetv.app.data.XAuthClient
import com.xlinetv.app.media.ProxyGlideRegistrar
import com.xlinetv.app.media.SharedPlayerHolder

class XLineApp : Application() {

    lateinit var prefs: PrefsStore
        private set
    lateinit var httpClient: ProxyHttpClient
        private set
    lateinit var api: XApiClient
        private set
    lateinit var auth: XAuthClient
        private set
    lateinit var translator: TweetTranslator
        private set
    lateinit var history: HistoryStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsStore(this)
        httpClient = ProxyHttpClient(prefs)
        api = XApiClient(prefs, httpClient)
        auth = XAuthClient(prefs, httpClient)
        translator = TweetTranslator(httpClient)
        history = HistoryStore(this)
        ProxyGlideRegistrar.register(this, httpClient)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            Glide.get(this).clearMemory()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            SharedPlayerHolder.release()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Glide.get(this).clearMemory()
        SharedPlayerHolder.release()
    }

    companion object {
        @Volatile
        lateinit var instance: XLineApp
            private set
    }
}
