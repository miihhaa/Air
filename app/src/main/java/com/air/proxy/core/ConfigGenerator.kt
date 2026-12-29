package com.air.proxy.core

import com.air.proxy.data.*
import kotlinx.serialization.json.*

object ConfigGenerator {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun generate(state: AirState): String {
        val profile = state.profiles.firstOrNull { it.id == state.activeProfileId }
            ?: state.profiles.firstOrNull()
            ?: error("请先添加并选择一个节点")

        if (profile.type == "full_json") {
            return profile.outboundJson
        }

        val s = state.settings
        val parsedOutbound = json.parseToJsonElement(profile.outboundJson).jsonObject.toMutableMap()
        parsedOutbound["tag"] = JsonPrimitive("proxy")

        val remoteRuleSets = mutableListOf<JsonObject>()
        val routeRules = mutableListOf<JsonObject>()

        // Always sniff and hijack DNS first in sing-box 1.12+
        routeRules += buildJsonObject { put("action", "sniff") }
        routeRules += buildJsonObject {
            put("protocol", "dns")
            put("action", "hijack-dns")
        }

        state.rules.filter { it.enabled }.forEachIndexed { idx, rule ->
            val items = rule.value.split(",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (items.isEmpty()) return@forEachIndexed

            val ruleObj = buildJsonObject {
                when (rule.matchType) {
                    RuleMatchType.DOMAIN_SUFFIX -> putJsonArray("domain_suffix") { items.forEach { add(it) } }
                    RuleMatchType.DOMAIN_KEYWORD -> putJsonArray("domain_keyword") { items.forEach { add(it) } }
                    RuleMatchType.IP_CIDR -> putJsonArray("ip_cidr") { items.forEach { add(it) } }
                    RuleMatchType.PACKAGE_NAME -> putJsonArray("package_name") { items.forEach { add(it) } }
                    RuleMatchType.RULE_SET -> {
                        val tags = mutableListOf<String>()
                        items.forEachIndexed { subIdx, url ->
                            val tag = "rs_${idx}_$subIdx"
                            tags += tag
                            remoteRuleSets += buildJsonObject {
                                put("tag", tag)
                                put("type", "remote")
                                put("format", "binary")
                                put("url", url)
                                put("download_detour", "proxy")
                            }
                        }
                        putJsonArray("rule_set") { tags.forEach { add(it) } }
                    }
                }
                when (rule.action) {
                    RuleAction.PROXY -> {
                        put("action", "route")
                        put("outbound", "proxy")
                    }
                    RuleAction.DIRECT -> {
                        put("action", "route")
                        put("outbound", "direct")
                    }
                    RuleAction.BLOCK -> {
                        put("action", "reject")
                    }
                }
            }
            routeRules += ruleObj
        }

        val root = buildJsonObject {
            putJsonObject("log") {
                put("level", "info")
                put("timestamp", false)
            }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    addJsonObject {
                        put("tag", "dns-remote")
                        put("type", "https")
                        put("server", s.remoteDns.removePrefix("https://").substringBefore("/"))
                        put("detour", "proxy")
                    }
                    addJsonObject {
                        put("tag", "dns-direct")
                        put("type", "udp")
                        put("server", s.directDns)
                    }
                }
                put("final", "dns-remote")
                put("strategy", if (s.ipv6) "prefer_ipv4" else "ipv4_only")
            }
            putJsonArray("inbounds") {
                addJsonObject {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("stack", s.tunStack)
                    put("mtu", s.mtu)
                    put("endpoint_independent_nat", true)
                    if (s.enableGso && s.tunStack != "gvisor") {
                        put("gso", true)
                    }
                    putJsonArray("address") {
                        add("172.19.0.1/30")
                        if (s.ipv6) add("fdfe:dcba:9876::1/126")
                    }
                    put("auto_route", false)
                }
            }
            putJsonArray("outbounds") {
                add(JsonObject(parsedOutbound))
                addJsonObject {
                    put("type", "direct")
                    put("tag", "direct")
                }
            }
            putJsonObject("route") {
                put("auto_detect_interface", true)
                put("default_domain_resolver", "dns-direct")
                put("final", "proxy")
                putJsonArray("rules") { routeRules.forEach { add(it) } }
                if (remoteRuleSets.isNotEmpty()) {
                    putJsonArray("rule_set") { remoteRuleSets.forEach { add(it) } }
                }
            }
        }
        return json.encodeToString(root)
    }
}
