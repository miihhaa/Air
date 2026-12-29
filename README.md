# air

专为现代安卓（Android 12–17）从零重写的极简 **sing-box 1.14** 代理客户端。

- **单核心零包袱**：纯 Kotlin + Jetpack Compose + Material 3 + 官方 `sing-box v1.14.12`
- **高吞吐低内存**：默认 `mixed` 栈 + 内核 GSO + `GOMEMLIMIT` 软内存上限 + Go 侧 UID→包名缓存
- **Android 17 深度适配**：16 KB ELF 内存页对齐、原生 `excludeRoute(IpPrefix)`、`ACCESS_LOCAL_NETWORK` 运行时权限、Edge-to-Edge、零隐藏 API 反射
- **核心功能完整**：节点导入（`vless://` / `trojan://` / `hy2://` / `ss://` / sing-box JSON）、路由规则（支持 `.srs` 远程规则集）、分应用代理（黑/白名单 + Android 17 系统排除页）
