package com.air.proxy.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.air.proxy.core.SubscriptionFetcher
import com.air.proxy.core.UriParser
import com.air.proxy.data.*
import com.air.proxy.vpn.AirVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirApp(
    store: AirStore,
    vpnState: String,
    vpnMessage: String,
    onToggleVpn: () -> Unit
) {
    val state by store.state.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("air", fontWeight = FontWeight.Bold) }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.Bolt, null) }, label = { Text("节点") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.AltRoute, null) }, label = { Text("路由") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.Apps, null) }, label = { Text("分应用") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Icon(Icons.Default.Tune, null) }, label = { Text("设置") })
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (tab) {
                0 -> NodesTab(state, store, vpnState, vpnMessage, onToggleVpn)
                1 -> RoutingTab(state, store)
                2 -> AppProxyTab(state, store)
                3 -> SettingsTab(state, store)
            }
        }
    }
}

@Composable
private fun NodesTab(
    state: AirState,
    store: AirStore,
    vpnState: String,
    vpnMessage: String,
    onToggleVpn: () -> Unit
) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var showSubDialog by remember { mutableStateOf(false) }
    var rawInput by remember { mutableStateOf("") }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    val isConnected = vpnState == AirVpnService.STATE_CONNECTED

    fun importSubscription(name: String, url: String, existingId: String? = null) {
        scope.launch {
            syncing = true
            val sub = if (existingId != null) {
                state.subscriptions.firstOrNull { it.id == existingId }?.copy(lastUpdated = System.currentTimeMillis())
                    ?: Subscription(id = existingId, name = name, url = url, lastUpdated = System.currentTimeMillis())
            } else {
                Subscription(name = name.ifBlank { "v2ray-agent 订阅" }, url = url.trim(), lastUpdated = System.currentTimeMillis())
            }
            SubscriptionFetcher.fetch(sub.url, sub.id).onSuccess { nodes ->
                store.update { s ->
                    val keptProfiles = s.profiles.filterNot { it.subscriptionId == sub.id }
                    val updatedSubs = if (s.subscriptions.any { it.id == sub.id }) {
                        s.subscriptions.map { if (it.id == sub.id) sub else it }
                    } else {
                        s.subscriptions + sub
                    }
                    val allProfiles = keptProfiles + nodes
                    s.copy(
                        profiles = allProfiles,
                        subscriptions = updatedSubs,
                        activeProfileId = s.activeProfileId?.takeIf { id -> allProfiles.any { it.id == id } } ?: nodes.firstOrNull()?.id
                    )
                }
                Toast.makeText(ctx, "订阅更新成功：共 ${nodes.size} 个节点", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(ctx, err.message ?: "订阅拉取失败", Toast.LENGTH_LONG).show()
            }
            syncing = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isConnected) "已连接" else if (vpnState == AirVpnService.STATE_CONNECTING) "连接中…" else "未连接",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(vpnMessage.ifBlank { "sing-box 1.14 · mixed" }, style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = onToggleVpn) {
                    Text(if (isConnected) "断开" else "连接")
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        val btnPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                modifier = Modifier.weight(1f),
                contentPadding = btnPadding,
                enabled = !syncing,
                onClick = {
                    val text = clipboard.getText()?.text?.trim().orEmpty()
                    if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
                        importSubscription("剪贴板订阅", text)
                    } else {
                        UriParser.parseMany(text).onSuccess { nodes ->
                            store.update { s ->
                                s.copy(profiles = s.profiles + nodes, activeProfileId = s.activeProfileId ?: nodes.first().id)
                            }
                            Toast.makeText(ctx, "已导入 ${nodes.size} 个节点", Toast.LENGTH_SHORT).show()
                        }.onFailure {
                            Toast.makeText(ctx, it.message ?: "剪贴板格式无效", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            ) {
                Icon(Icons.Default.ContentPaste, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (syncing) "拉取中" else "剪贴板", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                contentPadding = btnPadding,
                onClick = { rawInput = ""; showAddDialog = true }
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("粘贴", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                contentPadding = btnPadding,
                onClick = { subName = ""; subUrl = ""; showSubDialog = true }
            ) {
                Icon(Icons.Default.Sync, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("订阅(${state.subscriptions.size})", maxLines = 1, softWrap = false)
            }
        }

        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.profiles, key = { it.id }) { profile ->
                val selected = profile.id == state.activeProfileId
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth().clickable {
                        store.update { it.copy(activeProfileId = profile.id) }
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = {
                            store.update { it.copy(activeProfileId = profile.id) }
                        })
                        Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(profile.name, fontWeight = FontWeight.SemiBold)
                            Text("${profile.type.uppercase()} · ${profile.serverSummary}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = {
                            store.update { s ->
                                val rest = s.profiles.filterNot { it.id == profile.id }
                                s.copy(
                                    profiles = rest,
                                    activeProfileId = if (s.activeProfileId == profile.id) rest.firstOrNull()?.id else s.activeProfileId
                                )
                            }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("导入节点 / 订阅 / JSON") },
            text = {
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = { rawInput = it },
                    label = { Text("支持 vless/vmess/trojan/hy2/tuic/anytls/ss/订阅URL/JSON") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = rawInput.trim()
                    if (t.startsWith("http://", true) || t.startsWith("https://", true)) {
                        showAddDialog = false
                        importSubscription("手动订阅", t)
                    } else {
                        UriParser.parseMany(t).onSuccess { nodes ->
                            store.update { s -> s.copy(profiles = s.profiles + nodes, activeProfileId = nodes.first().id) }
                            showAddDialog = false
                            Toast.makeText(ctx, "已导入 ${nodes.size} 个节点", Toast.LENGTH_SHORT).show()
                        }.onFailure {
                            Toast.makeText(ctx, it.message ?: "解析失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("取消") } }
        )
    }

    if (showSubDialog) {
        AlertDialog(
            onDismissRequest = { showSubDialog = false },
            title = { Text("订阅管理（适配 v2ray-agent）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = subName, onValueChange = { subName = it }, label = { Text("订阅名称（可选）") }, singleLine = true)
                    OutlinedTextField(value = subUrl, onValueChange = { subUrl = it }, label = { Text("订阅链接 https://...") }, singleLine = true)
                    if (state.subscriptions.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("已保存订阅", style = MaterialTheme.typography.labelMedium)
                        state.subscriptions.forEach { sub ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(sub.name, modifier = Modifier.weight(1f), maxLines = 1)
                                IconButton(enabled = !syncing, onClick = { importSubscription(sub.name, sub.url, sub.id) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = "更新")
                                }
                                IconButton(onClick = {
                                    store.update { s ->
                                        val restProfiles = s.profiles.filterNot { it.subscriptionId == sub.id }
                                        s.copy(
                                            subscriptions = s.subscriptions.filterNot { it.id == sub.id },
                                            profiles = restProfiles,
                                            activeProfileId = s.activeProfileId?.takeIf { id -> restProfiles.any { it.id == id } } ?: restProfiles.firstOrNull()?.id
                                        )
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "删除")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !syncing && subUrl.isNotBlank(), onClick = {
                    val u = subUrl.trim()
                    val n = subName.trim()
                    showSubDialog = false
                    importSubscription(n, u)
                }) { Text("添加并拉取") }
            },
            dismissButton = { TextButton(onClick = { showSubDialog = false }) { Text("关闭") } }
        )
    }
}

@Composable
private fun RoutingTab(state: AirState, store: AirStore) {
    var showAdd by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var matchType by remember { mutableStateOf(RuleMatchType.DOMAIN_SUFFIX) }
    var action by remember { mutableStateOf(RuleAction.DIRECT) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { name = ""; value = ""; showAdd = true }) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("新增规则")
            }
            FilledTonalButton(onClick = {
                val cnSrs = RoutingRule(
                    name = "中国大陆 IP (.srs 规则集)",
                    enabled = true,
                    matchType = RuleMatchType.RULE_SET,
                    value = "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-cn.srs",
                    action = RuleAction.DIRECT
                )
                store.update { it.copy(rules = it.rules + cnSrs) }
            }) {
                Text("+ CN IP 规则集")
            }
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.rules, key = { it.id }) { rule ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(checked = rule.enabled, onCheckedChange = { checked ->
                            store.update { s ->
                                s.copy(rules = s.rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it })
                            }
                        })
                        Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(rule.name, fontWeight = FontWeight.SemiBold)
                            Text("${rule.matchType.label} → ${rule.action.label}", style = MaterialTheme.typography.labelSmall)
                            Text(rule.value, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                        IconButton(onClick = {
                            store.update { s -> s.copy(rules = s.rules.filterNot { it.id == rule.id }) }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("新建路由规则") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("规则名称") }, singleLine = true)
                    OutlinedTextField(value = value, onValueChange = { value = it }, label = { Text("匹配值（多个用逗号分隔）") }, minLines = 2)
                    Text("匹配类型", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(RuleMatchType.DOMAIN_SUFFIX, RuleMatchType.IP_CIDR, RuleMatchType.PACKAGE_NAME).forEach { t ->
                            FilterChip(selected = matchType == t, onClick = { matchType = t }, label = { Text(t.label) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(RuleMatchType.DOMAIN_KEYWORD, RuleMatchType.RULE_SET).forEach { t ->
                            FilterChip(selected = matchType == t, onClick = { matchType = t }, label = { Text(t.label) })
                        }
                    }
                    Text("动作", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RuleAction.entries.forEach { a ->
                            FilterChip(selected = action == a, onClick = { action = a }, label = { Text(a.label) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (value.isNotBlank()) {
                        store.update {
                            it.copy(rules = it.rules + RoutingRule(
                                name = name.ifBlank { "${matchType.label}: ${value.take(20)}" },
                                matchType = matchType,
                                value = value.trim(),
                                action = action
                            ))
                        }
                        showAdd = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("取消") } }
        )
    }
}

private data class InstalledApp(val label: String, val pkg: String, val isSystem: Boolean)

@Composable
private fun AppProxyTab(state: AirState, store: AirStore) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { it.packageName != ctx.packageName }
                .map {
                    InstalledApp(
                        label = pm.getApplicationLabel(it).toString(),
                        pkg = it.packageName,
                        isSystem = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
    }

    val cfg = state.appProxy
    val filtered = remember(apps, query, showSystem, cfg.packages) {
        apps.filter {
            (showSystem || !it.isSystem || it.pkg in cfg.packages) &&
                (query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true))
        }.sortedByDescending { it.pkg in cfg.packages }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("启用分应用代理", fontWeight = FontWeight.SemiBold)
            Switch(checked = cfg.enabled, onCheckedChange = { e ->
                store.update { it.copy(appProxy = it.appProxy.copy(enabled = e)) }
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppProxyMode.entries.forEach { m ->
                FilterChip(
                    selected = cfg.mode == m,
                    onClick = { store.update { it.copy(appProxy = it.appProxy.copy(mode = m)) } },
                    label = { Text(if (m == AppProxyMode.BYPASS) "绕过模式" else "仅代理模式") }
                )
            }
            FilterChip(
                selected = showSystem,
                onClick = { showSystem = !showSystem },
                label = { Text("系统应用") }
            )
        }
        if (Build.VERSION.SDK_INT >= 37) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = {
                runCatching {
                    ctx.startActivity(Intent("android.settings.VPN_APP_EXCLUSION_SETTINGS"))
                }
            }) {
                Text("打开 Android 17 系统 VPN 排除设置")
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜索应用名或包名（已选 ${cfg.packages.size} 个）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn {
            items(filtered, key = { it.pkg }) { app ->
                val checked = app.pkg in cfg.packages
                Row(
                    modifier = Modifier.fillMaxWidth().clickable {
                        store.update { s ->
                            val next = if (checked) s.appProxy.packages - app.pkg else s.appProxy.packages + app.pkg
                            s.copy(appProxy = s.appProxy.copy(packages = next))
                        }
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = { c ->
                        store.update { s ->
                            val next = if (c) s.appProxy.packages + app.pkg else s.appProxy.packages - app.pkg
                            s.copy(appProxy = s.appProxy.copy(packages = next))
                        }
                    })
                    Column(modifier = Modifier.padding(start = 8.dp)) {
                        Text(app.label, fontWeight = FontWeight.Medium)
                        Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(state: AirState, store: AirStore) {
    val s = state.settings
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("TUN 协议栈（推荐 mixed）", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("mixed", "system", "gvisor").forEach { stack ->
                FilterChip(
                    selected = s.tunStack == stack,
                    onClick = { store.update { it.copy(settings = it.settings.copy(tunStack = stack)) } },
                    label = { Text(stack) }
                )
            }
        }
        SettingSwitch("绕过局域网（Android 原生 excludeRoute）", s.bypassLan) { v ->
            store.update { it.copy(settings = it.settings.copy(bypassLan = v)) }
        }
        SettingSwitch("启用 IPv6 隧道", s.ipv6) { v ->
            store.update { it.copy(settings = it.settings.copy(ipv6 = v)) }
        }
        Text("Go 核心软内存上限（Android 17 内存防杀）", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(64, 96, 128).forEach { mb ->
                FilterChip(
                    selected = s.memLimitMb == mb,
                    onClick = { store.update { it.copy(settings = it.settings.copy(memLimitMb = mb)) } },
                    label = { Text("${mb} MB") }
                )
            }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
