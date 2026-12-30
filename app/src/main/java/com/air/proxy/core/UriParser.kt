package com.air.proxy.core

import android.net.Uri
import android.util.Base64
import com.air.proxy.data.ProxyProfile
import kotlinx.serialization.json.*
import java.net.URLDecoder

object UriParser {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val skipOutboundTypes = setOf("direct", "block", "dns", "selector", "urltest")

    /**
     * Parses a single link, multi-line links, Base64-encoded subscription payload, or sing-box JSON.
     */
    fun parseMany(rawInput: String, subscriptionId: String? = null): Result<List<ProxyProfile>> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "输入内容为空" }

        // 1. JSON (either full sing-box config or single outbound object)
        if (trimmed.startsWith("{")) {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            if (obj.containsKey("outbounds")) {
                val outbounds = obj["outbounds"]?.jsonArray.orEmpty()
                val extracted = outbounds.mapNotNull { el ->
                    val o = el.jsonObject
                    val type = o["type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    if (type in skipOutboundTypes) return@mapNotNull null
                    val tag = o["tag"]?.jsonPrimitive?.contentOrNull ?: type
                    val server = o["server"]?.jsonPrimitive?.contentOrNull ?: "custom"
                    val port = o["server_port"]?.jsonPrimitive?.contentOrNull ?: ""
                    ProxyProfile(
                        name = tag,
                        type = type,
                        serverSummary = if (port.isNotEmpty()) "$server:$port" else server,
                        outboundJson = json.encodeToString(o),
                        subscriptionId = subscriptionId
                    )
                }
                if (extracted.isNotEmpty()) return@runCatching extracted
                return@runCatching listOf(
                    ProxyProfile(
                        name = "自定义完整配置",
                        type = "full_json",
                        serverSummary = "Custom sing-box JSON",
                        outboundJson = trimmed,
                        subscriptionId = subscriptionId
                    )
                )
            } else {
                val single = parseSingleOutboundJson(obj, subscriptionId)
                return@runCatching listOf(single)
            }
        }

        // 2. Try direct lines first; if none look like proxy URIs, try Base64 decoding
        val directLines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val candidateLines = if (directLines.any { looksLikeProxyUri(it) }) {
            directLines
        } else {
            val decoded = decodeBase64Flexible(trimmed)
            decoded.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }

        val parsed = candidateLines.mapNotNull { line ->
            parseSingleUri(line, subscriptionId).getOrNull()
        }
        require(parsed.isNotEmpty()) { "未解析到有效节点（支持 vless/vmess/trojan/hy2/tuic/anytls/ss 或 sing-box JSON）" }
        parsed
    }

    private fun looksLikeProxyUri(s: String): Boolean {
        val lower = s.lowercase()
        return lower.startsWith("vless://") ||
            lower.startsWith("vmess://") ||
            lower.startsWith("trojan://") ||
            lower.startsWith("hysteria2://") ||
            lower.startsWith("hy2://") ||
            lower.startsWith("tuic://") ||
            lower.startsWith("anytls://") ||
            lower.startsWith("ss://")
    }

    private fun parseSingleOutboundJson(obj: JsonObject, subscriptionId: String?): ProxyProfile {
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "custom"
        val server = obj["server"]?.jsonPrimitive?.contentOrNull ?: "custom"
        val port = obj["server_port"]?.jsonPrimitive?.contentOrNull ?: ""
        val tag = obj["tag"]?.jsonPrimitive?.contentOrNull ?: "$type-$server"
        return ProxyProfile(
            name = tag,
            type = type,
            serverSummary = if (port.isNotEmpty()) "$server:$port" else server,
            outboundJson = json.encodeToString(obj),
            subscriptionId = subscriptionId
        )
    }

    private fun parseSingleUri(raw: String, subscriptionId: String?): Result<ProxyProfile> = runCatching {
        when {
            raw.startsWith("vless://", true) -> parseVless(raw, subscriptionId)
            raw.startsWith("vmess://", true) -> parseVmess(raw, subscriptionId)
            raw.startsWith("trojan://", true) -> parseTrojan(raw, subscriptionId)
            raw.startsWith("hysteria2://", true) || raw.startsWith("hy2://", true) -> parseHysteria2(raw, subscriptionId)
            raw.startsWith("tuic://", true) -> parseTuic(raw, subscriptionId)
            raw.startsWith("anytls://", true) -> parseAnyTls(raw, subscriptionId)
            raw.startsWith("ss://", true) -> parseShadowsocks(raw, subscriptionId)
            else -> error("不支持的协议")
        }
    }

    private fun decodeFrag(uri: Uri, fallback: String): String {
        val f = uri.encodedFragment ?: return fallback
        return runCatching { URLDecoder.decode(f, "UTF-8") }.getOrDefault(f).ifBlank { fallback }
    }

    private fun decodeBase64Flexible(input: String): String {
        val cleaned = input.filterNot { it.isWhitespace() }
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        val flags = if (padded.contains('-') || padded.contains('_')) Base64.URL_SAFE else Base64.DEFAULT
        return String(Base64.decode(padded, flags), Charsets.UTF_8)
    }

    private fun parseVless(raw: String, subscriptionId: String?): ProxyProfile {
        val uri = Uri.parse(raw)
        val uuid = uri.userInfo ?: error("VLESS 缺少 UUID")
        val host = uri.host ?: error("VLESS 缺少服务器地址")
        val port = uri.port.takeIf { it > 0 } ?: 443
        val name = decodeFrag(uri, "VLESS-$host")
        val security = uri.getQueryParameter("security") ?: "none"
        val sni = uri.getQueryParameter("sni") ?: host
        val fp = uri.getQueryParameter("fp") ?: "chrome"
        val flow = uri.getQueryParameter("flow").orEmpty()
        val type = uri.getQueryParameter("type") ?: "tcp"
        val alpn = uri.getQueryParameter("alpn").orEmpty()
        val insecure = uri.getQueryParameter("allowInsecure") == "1" || uri.getQueryParameter("insecure") == "1"

        val out = buildJsonObject {
            put("type", "vless")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            if (flow.isNotEmpty()) put("flow", flow)
            if (security == "tls" || security == "reality") {
                putJsonObject("tls") {
                    put("enabled", true)
                    put("server_name", sni)
                    if (insecure) put("insecure", true)
                    if (alpn.isNotEmpty()) {
                        putJsonArray("alpn") { alpn.split(",").filter { it.isNotBlank() }.forEach { add(it.trim()) } }
                    }
                    putJsonObject("utls") {
                        put("enabled", true)
                        put("fingerprint", fp)
                    }
                    if (security == "reality") {
                        putJsonObject("reality") {
                            put("enabled", true)
                            put("public_key", uri.getQueryParameter("pbk") ?: "")
                            put("short_id", uri.getQueryParameter("sid") ?: "")
                        }
                    }
                }
            }
            when (type) {
                "ws" -> putJsonObject("transport") {
                    put("type", "ws")
                    put("path", uri.getQueryParameter("path") ?: "/")
                    uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }?.let { h ->
                        putJsonObject("headers") { put("Host", h) }
                    }
                }
                "grpc" -> putJsonObject("transport") {
                    put("type", "grpc")
                    put("service_name", uri.getQueryParameter("serviceName") ?: "")
                }
                "httpupgrade" -> putJsonObject("transport") {
                    put("type", "httpupgrade")
                    put("path", uri.getQueryParameter("path") ?: "/")
                    uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }?.let { h -> put("host", h) }
                }
            }
        }
        return ProxyProfile(name = name, type = "vless", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseVmess(raw: String, subscriptionId: String?): ProxyProfile {
        val payload = decodeBase64Flexible(raw.substring(8))
        val obj = json.parseToJsonElement(payload).jsonObject
        val host = obj["add"]?.jsonPrimitive?.contentOrNull ?: error("VMess 缺少地址")
        val port = obj["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 443
        val uuid = obj["id"]?.jsonPrimitive?.contentOrNull ?: error("VMess 缺少 UUID")
        val aid = obj["aid"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val scy = obj["scy"]?.jsonPrimitive?.contentOrNull?.ifBlank { "auto" } ?: "auto"
        val net = obj["net"]?.jsonPrimitive?.contentOrNull ?: "tcp"
        val tls = obj["tls"]?.jsonPrimitive?.contentOrNull ?: ""
        val sni = obj["sni"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
            ?: obj["host"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
            ?: host
        val name = obj["ps"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: "VMess-$host"

        val out = buildJsonObject {
            put("type", "vmess")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("alter_id", aid)
            put("security", scy)
            if (tls == "tls") {
                putJsonObject("tls") {
                    put("enabled", true)
                    put("server_name", sni)
                }
            }
            if (net == "ws") {
                putJsonObject("transport") {
                    put("type", "ws")
                    put("path", obj["path"]?.jsonPrimitive?.contentOrNull?.ifBlank { "/" } ?: "/")
                    obj["host"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { h ->
                        putJsonObject("headers") { put("Host", h) }
                    }
                }
            } else if (net == "grpc") {
                putJsonObject("transport") {
                    put("type", "grpc")
                    put("service_name", obj["path"]?.jsonPrimitive?.contentOrNull ?: "")
                }
            }
        }
        return ProxyProfile(name = name, type = "vmess", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseTrojan(raw: String, subscriptionId: String?): ProxyProfile {
        val uri = Uri.parse(raw)
        val pwd = uri.userInfo ?: error("Trojan 缺少密码")
        val host = uri.host ?: error("Trojan 缺少服务器地址")
        val port = uri.port.takeIf { it > 0 } ?: 443
        val name = decodeFrag(uri, "Trojan-$host")
        val sni = uri.getQueryParameter("sni") ?: uri.getQueryParameter("peer") ?: host
        val type = uri.getQueryParameter("type") ?: "tcp"
        val insecure = uri.getQueryParameter("allowInsecure") == "1" || uri.getQueryParameter("insecure") == "1"

        val out = buildJsonObject {
            put("type", "trojan")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("password", pwd)
            putJsonObject("tls") {
                put("enabled", true)
                put("server_name", sni)
                if (insecure) put("insecure", true)
            }
            if (type == "ws") {
                putJsonObject("transport") {
                    put("type", "ws")
                    put("path", uri.getQueryParameter("path") ?: "/")
                    uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }?.let { h ->
                        putJsonObject("headers") { put("Host", h) }
                    }
                }
            } else if (type == "grpc") {
                putJsonObject("transport") {
                    put("type", "grpc")
                    put("service_name", uri.getQueryParameter("serviceName") ?: "")
                }
            }
        }
        return ProxyProfile(name = name, type = "trojan", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseHysteria2(raw: String, subscriptionId: String?): ProxyProfile {
        val normalized = if (raw.startsWith("hy2://", true)) "hysteria2://" + raw.substring(6) else raw
        val uri = Uri.parse(normalized)
        val pwd = uri.userInfo ?: error("Hysteria2 缺少密码")
        val host = uri.host ?: error("Hysteria2 缺少服务器地址")
        val port = uri.port.takeIf { it > 0 } ?: 443
        val name = decodeFrag(uri, "Hy2-$host")
        val sni = uri.getQueryParameter("sni") ?: host
        val mport = uri.getQueryParameter("mport").orEmpty()
        val obfs = uri.getQueryParameter("obfs").orEmpty()
        val obfsPwd = uri.getQueryParameter("obfs-password").orEmpty()
        val insecure = uri.getQueryParameter("insecure") == "1" || uri.getQueryParameter("allowInsecure") == "1"

        val out = buildJsonObject {
            put("type", "hysteria2")
            put("tag", "proxy")
            put("server", host)
            if (mport.isNotEmpty()) {
                // sing-box 1.14 port hopping format: "20000:50000"
                putJsonArray("server_ports") {
                    mport.split(",").filter { it.isNotBlank() }.forEach { seg ->
                        add(seg.trim().replace("-", ":"))
                    }
                }
                put("hop_interval", "30s")
            } else {
                put("server_port", port)
            }
            put("password", pwd)
            if (obfs.isNotEmpty()) {
                putJsonObject("obfs") {
                    put("type", obfs)
                    if (obfsPwd.isNotEmpty()) put("password", obfsPwd)
                }
            }
            putJsonObject("tls") {
                put("enabled", true)
                put("server_name", sni)
                if (insecure) put("insecure", true)
            }
        }
        val summary = if (mport.isNotEmpty()) "$host:$mport" else "$host:$port"
        return ProxyProfile(name = name, type = "hysteria2", serverSummary = summary, outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseTuic(raw: String, subscriptionId: String?): ProxyProfile {
        val uri = Uri.parse(raw)
        val userInfo = uri.userInfo ?: error("TUIC 缺少认证信息")
        val idx = userInfo.indexOf(':')
        require(idx > 0) { "TUIC 格式应为 uuid:password" }
        val uuid = userInfo.substring(0, idx)
        val pwd = userInfo.substring(idx + 1)
        val host = uri.host ?: error("TUIC 缺少服务器地址")
        val port = uri.port.takeIf { it > 0 } ?: 443
        val name = decodeFrag(uri, "TUIC-$host")
        val sni = uri.getQueryParameter("sni") ?: host
        val cc = uri.getQueryParameter("congestion_control") ?: "bbr"
        val udpMode = uri.getQueryParameter("udp_relay_mode") ?: "native"
        val alpn = uri.getQueryParameter("alpn") ?: "h3"
        val insecure = uri.getQueryParameter("allow_insecure") == "1" || uri.getQueryParameter("insecure") == "1"

        val out = buildJsonObject {
            put("type", "tuic")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("password", pwd)
            put("congestion_control", cc)
            put("udp_relay_mode", udpMode)
            putJsonObject("tls") {
                put("enabled", true)
                put("server_name", sni)
                if (insecure) put("insecure", true)
                putJsonArray("alpn") { alpn.split(",").filter { it.isNotBlank() }.forEach { add(it.trim()) } }
            }
        }
        return ProxyProfile(name = name, type = "tuic", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseAnyTls(raw: String, subscriptionId: String?): ProxyProfile {
        val uri = Uri.parse(raw)
        val pwd = uri.userInfo ?: error("AnyTLS 缺少密码")
        val host = uri.host ?: error("AnyTLS 缺少服务器地址")
        val port = uri.port.takeIf { it > 0 } ?: 443
        val name = decodeFrag(uri, "AnyTLS-$host")
        val sni = uri.getQueryParameter("sni") ?: host
        val fp = uri.getQueryParameter("fp").orEmpty()
        val insecure = uri.getQueryParameter("insecure") == "1" || uri.getQueryParameter("allowInsecure") == "1"

        val out = buildJsonObject {
            put("type", "anytls")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("password", pwd)
            putJsonObject("tls") {
                put("enabled", true)
                put("server_name", sni)
                if (insecure) put("insecure", true)
                if (fp.isNotEmpty()) {
                    putJsonObject("utls") {
                        put("enabled", true)
                        put("fingerprint", fp)
                    }
                }
            }
        }
        return ProxyProfile(name = name, type = "anytls", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }

    private fun parseShadowsocks(raw: String, subscriptionId: String?): ProxyProfile {
        val uri = Uri.parse(raw)
        val name = decodeFrag(uri, "SS")
        val host: String
        val port: Int
        val method: String
        val password: String

        if (uri.host != null && uri.port > 0 && uri.userInfo != null) {
            host = uri.host!!
            port = uri.port
            val rawUser = uri.userInfo!!
            val decoded = if (rawUser.contains(":")) rawUser else decodeBase64Flexible(rawUser)
            val idx = decoded.indexOf(':')
            require(idx > 0) { "SS 加密信息格式错误" }
            method = decoded.substring(0, idx)
            password = decoded.substring(idx + 1)
        } else {
            // Legacy ss://BASE64(method:password@host:port)#name
            val body = raw.substring(5).substringBefore("#")
            val decoded = decodeBase64Flexible(body)
            val atIdx = decoded.lastIndexOf('@')
            require(atIdx > 0) { "SS 链接格式错误" }
            val creds = decoded.substring(0, atIdx)
            val hostPort = decoded.substring(atIdx + 1)
            val cIdx = creds.indexOf(':')
            val pIdx = hostPort.lastIndexOf(':')
            method = creds.substring(0, cIdx)
            password = creds.substring(cIdx + 1)
            host = hostPort.substring(0, pIdx)
            port = hostPort.substring(pIdx + 1).toInt()
        }

        val out = buildJsonObject {
            put("type", "shadowsocks")
            put("tag", "proxy")
            put("server", host)
            put("server_port", port)
            put("method", method)
            put("password", password)
        }
        return ProxyProfile(name = if (name == "SS") "SS-$host" else name, type = "shadowsocks", serverSummary = "$host:$port", outboundJson = json.encodeToString(out), subscriptionId = subscriptionId)
    }
}
