# Release Notes — PrismTunnel

All notable changes to **PrismTunnel** (`app.prismtunnel.vpn`, Android 16 / API 36) are documented here.

---

## v1.2.0 (`versionCode 3`) — 2026-11-29
### Added
- **Configurable Max HTTP 204 Latency Filter:** Choose a maximum latency cutoff (`≤500ms`, `≤1s`, `≤1.5s`, `≤2.5s`, or `No limit`) in **Sources & Auto**; nodes slower than the cutoff are automatically excluded during `Sync Free` and background auto-fetch.
- **Background Auto-Fetch with Custom Interval:** Powered by Android `WorkManager` (`ServerSyncWorker`), supporting preset intervals (`15m`, `30m`, `1h`, `3h`, `6h`, `12h`, `24h`) or any custom interval in minutes (`≥15m`), running only when connected to a network.
- **Improved Fast Filter Chip:** Widened the quick filter chip from `<200ms` to **`Fast <500ms`** to reflect full end-to-end HTTP 204 round-trip latency.

---

## v1.1.0 (`versionCode 2`) — 2026-11-29
### Added
- **Multi-Endpoint Cloudflare WARP Pool (`+ WARP Free`):** Registers once and concurrently HTTP 204-tests 8 Cloudflare WARP Anycast IP/port endpoints (`2408`, `500`, `4500`, `1701`, `854`), adding up to the 4 fastest verified `TRUSTED FREE` nodes for automatic redundancy.
- **WireGuard `.conf` Import (`Add Server → WG .conf`):** Pick a `.conf` file or paste directly to import **Proton VPN Free**, **Mullvad**, **IVPN**, or self-hosted WireGuard servers as `PERSONAL` high-trust nodes.
- **Expanded Verified Free Pool (`Sync Free`):** 4 live Shadowsocks feeds (`Barry-Far`, `V2RayAggregator`, `SoliSpirit`, `MatinGhanbari`), testing 80 candidates/source with 24 concurrent HTTP 204 workers and keeping up to 25 fastest usable nodes per source.
- **Server Filter Chips & Version Header:** Filter by `All`, `Trusted / Personal`, `Fast`, or `Community`, with the app version displayed in the header.

### Fixed
- Replaced broken HTTP 404 default subscription URLs and added automatic database migration for existing installs.
- Added **in-tunnel Cloudflare WARP registration** so tapping `+ WARP Free` while connected to any working server routes registration through the encrypted VPN tunnel, bypassing ISP SNI resets on `api.cloudflareclient.com`.

---

## v1.0.0 (`versionCode 1`) — 2026-11-29
### Initial Release
- **Android 16 (API 36) Native Client:** Jetpack Compose + Material 3 edge-to-edge UI, `FOREGROUND_SERVICE_SPECIAL_USE`, and 16 KB ELF page-size aligned native libraries (`arm64-v8a` & `x86_64`).
- **Go Multi-Protocol Userspace Engine (`outlineengine.aar`):** Built on `gvisor.dev/gvisor` (`tun2socks`), `golang.getoutline.org/sdk` (Outline/Shadowsocks TCP + UDP + prefix obfuscation), and `golang.zx2c4.com/wireguard` (WireGuard / Cloudflare WARP).
- **Live Split Tunneling (Zero-Reconnect):** Per-UID dynamic routing (`All Apps`, `Bypass Selected`, `Only Selected`) via `ConnectivityManager.getConnectionOwnerUid` + `VpnService.protect` without tearing down the VPN.
- **Traffic Usage Analytics:** Real-time per-server (**Daily + Total**) and per-app (**Daily + Total**) TX/RX accounting persisted in Room DB.
- **Server Metadata & Real End-to-End HTTP 204 Health Check:** Country + flag, resolved IP:Port, connected server ISP/ASN, real HTTP 204 verification, and **Verify & Prune** for dead community relays.
- **Live DNS Ad & Tracker Blocker:** In-tunnel port-53 DNS sinkhole with bundled blocklist, custom domain rules, blocked counter, and instant toggle without reconnecting.
- **Isolated Incus VM Build Pipeline:** Reproducible `setup-android-sandbox.sh` and `build-in-sandbox.sh` scripts.
