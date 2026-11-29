# PrismTunnel

A modern, multi-protocol VPN client for **Android 16 (API 36)** powered by a Go userspace `tun2socks` engine (`gvisor.dev/gvisor` + `golang.getoutline.org/sdk` + `golang.zx2c4.com/wireguard`). Supports **Outline (Shadowsocks)** and **WireGuard (Cloudflare WARP)**.

## Features

- **Cloudflare WARP (Free & Trusted WireGuard):** One-tap free Curve25519 keypair registration with Cloudflare WARP, automatically verified end-to-end with HTTP 204.
- **Verified Free Server Subscriptions (Only Usable Nodes):** Syncs configurable raw or Base64 `ss://` subscription URLs and runs concurrent **real end-to-end HTTP 204 probes** (`connectivitycheck.gstatic.com/generate_204`) *through* each server in Go — dead or "connected-but-no-internet" nodes are automatically filtered out.
- **Trust Tier Transparency:** Every server displays a clear badge (`PERSONAL`, `TRUSTED FREE`, or `COMMUNITY RELAY`), protocol pill (`OUTLINE` / `WIREGUARD`), and `Verified 204 ✓` indicator.
- **Live Split Tunneling (Zero-Reconnect):** Dynamically routes TCP/UDP flows per Android app UID (`All Apps`, `Bypass Selected`, `Only Selected`) inside the Go engine using `ConnectivityManager.getConnectionOwnerUid` + `VpnService.protect`, so toggling apps applies immediately without tearing down the VPN.
- **Per-Server Traffic Usage (Daily + Total):** Real-time TX/RX tracking persisted per server and per day in Room DB.
- **Per-App Traffic Usage:** Real-time per-app TX/RX accounting across active sessions.
- **Server Metadata & Latency:** Automatic country + flag, resolved IP:Port, connected server ISP / ASN, and TCP handshake latency measurement.
- **Multi-Server Management:** Add multiple servers via `ss://` (SIP002 & legacy), `ssconf://` dynamic keys, Outline `?prefix=` obfuscation, or manual entry.
- **Live DNS Ad & Tracker Blocker:** In-tunnel port-53 DNS sinkhole with bundled blocklist, custom domain rules, blocked counter, and instant toggle without reconnecting.
- **Android 16 Ready:** Targets API 36, Material 3 Jetpack Compose edge-to-edge UI, `FOREGROUND_SERVICE_SPECIAL_USE`, and 16 KB ELF page-size aligned native libraries (`arm64-v8a` & `x86_64`).

## Release Notes

See [CHANGELOG.md](CHANGELOG.md) for full release notes across all versions (`v1.0.0` → `v1.2.0`).

## Project Structure

- `go-engine/` — Go Outline SDK + gVisor `tun2socks`, dynamic split-tunnel router, per-UID traffic tracker, and DNS ad blocker compiled to `outlineengine.aar` via `gomobile`.
- `android/` — Android 16 Jetpack Compose + Material 3 client (`app.prismtunnel.vpn`).
- `scripts/` — Isolated Incus VM sandbox setup (`setup-android-sandbox.sh`) and build/test/verification pipeline (`build-in-sandbox.sh`).

## Building in an Isolated Incus Sandbox

```bash
# 1. Provision toolchain once inside the Incus VM
incus file push scripts/setup-android-sandbox.sh android-sandbox/root/setup-android-sandbox.sh
incus exec android-sandbox -- bash /root/setup-android-sandbox.sh

# 2. Push source and build AAR + APK + run tests + verify 16 KB alignment
incus file push -r . android-sandbox/workspace/vpn-client/
incus exec android-sandbox -- bash /workspace/vpn-client/scripts/build-in-sandbox.sh /workspace/vpn-client
```

## License

PrismTunnel is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) for details.

