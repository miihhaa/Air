package com.air.proxy.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ProxyProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: String,          // vless, vmess, trojan, shadowsocks, hysteria2, tuic, anytls, full_json
    val serverSummary: String,
    val outboundJson: String,
    val subscriptionId: String? = null
)

@Serializable
data class Subscription(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val lastUpdated: Long = 0L
)

@Serializable
enum class RuleMatchType(val label: String) {
    DOMAIN_SUFFIX("域名后缀"),
    DOMAIN_KEYWORD("域名关键词"),
    IP_CIDR("IP 网段"),
    PACKAGE_NAME("应用包名"),
    RULE_SET("远程规则集 (.srs)")
}

@Serializable
enum class RuleAction(val label: String) {
    PROXY("走代理"),
    DIRECT("直连"),
    BLOCK("拦截")
}

@Serializable
data class RoutingRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val matchType: RuleMatchType,
    val value: String,
    val action: RuleAction
)

@Serializable
enum class AppProxyMode(val label: String) {
    BYPASS("绕过选中应用（黑名单）"),
    ALLOW_ONLY("仅代理选中应用（白名单）")
}

@Serializable
data class AppProxyConfig(
    val enabled: Boolean = false,
    val mode: AppProxyMode = AppProxyMode.BYPASS,
    val packages: Set<String> = emptySet()
)

@Serializable
data class AirSettings(
    val tunStack: String = "mixed",
    val enableGso: Boolean = true,
    val mtu: Int = 9000,
    val bypassLan: Boolean = true,
    val ipv6: Boolean = false,
    val remoteDns: String = "https://1.1.1.1/dns-query",
    val directDns: String = "223.5.5.5",
    val memLimitMb: Int = 96
)

@Serializable
data class AirState(
    val profiles: List<ProxyProfile> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val activeProfileId: String? = null,
    val rules: List<RoutingRule> = defaultRules(),
    val appProxy: AppProxyConfig = AppProxyConfig(),
    val settings: AirSettings = AirSettings()
) {
    companion object {
        fun defaultRules(): List<RoutingRule> = listOf(
            RoutingRule(
                name = "局域网私有 IP 直连",
                enabled = true,
                matchType = RuleMatchType.IP_CIDR,
                value = "10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16",
                action = RuleAction.DIRECT
            ),
            RoutingRule(
                name = "中国大陆常见域名直连",
                enabled = true,
                matchType = RuleMatchType.DOMAIN_SUFFIX,
                value = "cn, baidu.com, qq.com, weixin.qq.com, taobao.com, alipay.com, bilibili.com",
                action = RuleAction.DIRECT
            )
        )
    }
}
