package com.air.proxy.core

import com.air.proxy.data.ProxyProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object SubscriptionFetcher {
    suspend fun fetch(url: String, subscriptionId: String): Result<List<ProxyProfile>> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(url.trim()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "sing-box/1.14 (air Android)")
            }
            try {
                val code = conn.responseCode
                require(code in 200..299) { "订阅请求失败：HTTP $code" }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                UriParser.parseMany(body, subscriptionId).getOrThrow()
            } finally {
                conn.disconnect()
            }
        }
    }
}
