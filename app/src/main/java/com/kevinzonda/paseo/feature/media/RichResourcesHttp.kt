package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.ui
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/**
 * Never inherit host credentials, cookies, redirects, system HTTP proxies or any disk cache. Filter
 * the addresses actually used by OkHttp, not a preflight.
 */
internal fun richPublicAddress(address: InetAddress): Boolean {
    if (
        address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress
    )
        return false
    val b = address.address.map { it.toInt() and 255 }
    if (b.size == 16) return b[0] in 32..63 && !(b[0] == 32 && b[1] == 2)
    return b.size == 4 &&
        b[0] in 1..223 &&
        !(b[0] == 100 && b[1] in 64..127) &&
        !(b[0] == 198 && b[1] in 18..19) &&
        !(b[0] == 192 && b[1] == 0 && b[2] == 0)
}

private val publicClient by lazy {
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(35, TimeUnit.SECONDS)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = Dns.SYSTEM.lookup(hostname)
                    if (addresses.isEmpty() || !addresses.all(::richPublicAddress))
                        throw UnknownHostException(ui("禁止访问本地或专用地址"))
                    return addresses
                }
            }
        )
        .build()
}

internal class PublicResourceUnavailable(code: Int) : IOException(ui("公网资源不可用（HTTP ") + code + "）")

internal suspend fun loadPublicRich(path: String, limit: Int): RichData =
    suspendCancellableCoroutine { continuation ->
        val url = path.toHttpUrl()
        // Some HTTP stacks resolve numeric literals directly, bypassing custom DNS.
        if (url.host.contains(':') || url.host.all { it.isDigit() || it == '.' }) {
            val address = runCatching { InetAddress.getByName(url.host) }.getOrNull()
            if (address == null || !richPublicAddress(address)) {
                continuation.resumeWithException(IOException(ui("禁止加载本地或专用地址")))
                return@suspendCancellableCoroutine
            }
        }
        val call = publicClient.newCall(Request.Builder().url(url).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(IOException(ui("无法连接公网资源，请检查网络和地址")))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(
                        runCatching {
                            response.use {
                                if (!it.isSuccessful)
                                    throw PublicResourceUnavailable(it.code)
                                val body = it.body ?: throw IOException(ui("未收到文件"))
                                if (body.contentLength() > limit) throw tooLarge(limit)
                                val source = body.source()
                                val buffer = Buffer()
                                while (source.read(buffer, 8192L) != -1L) {
                                    if (buffer.size > limit) throw tooLarge(limit)
                                }
                                val mime =
                                    body.contentType()?.toString()?.substringBefore(';')
                                        ?: "application/octet-stream"
                                RichData(
                                    buffer.readByteArray(),
                                    mime,
                                    url.pathSegments.last().substringAfterLast('/'),
                                )
                            }
                        }
                    )
                }
            }
        )
    }
