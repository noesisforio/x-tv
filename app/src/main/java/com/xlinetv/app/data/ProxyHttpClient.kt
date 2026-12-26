package com.xlinetv.app.data

import android.os.Build
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Shared OkHttpClient manager used by API calls, Glide images, and ExoPlayer video streams.
 * Supports DIRECT / HTTP / SOCKS5 proxy and enforces TLS 1.2 on Android 5.0 (API 21).
 */
class ProxyHttpClient(private val prefs: PrefsStore) {

    @Volatile
    private var cachedClient: OkHttpClient = buildClient(prefs.proxyConfig)

    fun client(): OkHttpClient = cachedClient

    @Synchronized
    fun rebuild(): OkHttpClient {
        cachedClient = buildClient(prefs.proxyConfig)
        return cachedClient
    }

    private fun buildClient(cfg: ProxyConfig): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Tight connection pool to conserve RAM on 1GB TVs
            .connectionPool(ConnectionPool(5, 90, TimeUnit.SECONDS))

        if (cfg.isActive) {
            val proxyType = when (cfg.mode) {
                ProxyMode.HTTP -> Proxy.Type.HTTP
                ProxyMode.SOCKS5 -> Proxy.Type.SOCKS
                ProxyMode.DIRECT -> Proxy.Type.DIRECT
            }
            builder.proxy(Proxy(proxyType, InetSocketAddress.createUnresolved(cfg.host, cfg.port)))
        }

        enableTls12OnLegacyAndroid(builder)
        return builder.build()
    }

    private fun enableTls12OnLegacyAndroid(builder: OkHttpClient.Builder) {
        if (Build.VERSION.SDK_INT in 21..22) {
            try {
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as KeyStore?)
                val trustManager = tmf.trustManagers.firstOrNull { it is X509TrustManager } as? X509TrustManager
                    ?: return
                val sslContext = SSLContext.getInstance("TLSv1.2")
                sslContext.init(null, arrayOf(trustManager), null)
                builder.sslSocketFactory(Tls12SocketFactory(sslContext.socketFactory), trustManager)
                val spec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_2)
                    .build()
                builder.connectionSpecs(listOf(spec, ConnectionSpec.CLEARTEXT))
            } catch (_: Exception) {
                // Fall back to default platform SSL
            }
        }
    }

    private class Tls12SocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private val protocols = arrayOf("TLSv1.2")

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            patch(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String, port: Int): Socket =
            patch(delegate.createSocket(host, port))

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            patch(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress, port: Int): Socket =
            patch(delegate.createSocket(host, port))

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            patch(delegate.createSocket(address, port, localAddress, localPort))

        private fun patch(socket: Socket): Socket {
            if (socket is SSLSocket) {
                socket.enabledProtocols = protocols
            }
            return socket
        }
    }
}
