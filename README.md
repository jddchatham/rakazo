# Rakazo launcher

One APK that puts **three home-screen icons** on the phone — one per tailnet
machine — each opening that machine's [Rakazo](https://github.com/jddchatham)
web UI (`:5173`) in the browser.

| Icon | Machine | Tailscale IP | Local port |
|------|---------|--------------|-----------|
| Rakazo 1 | terminal-2 · ASUS VivoBook (main) | 100.112.192.117 | 5173 |
| Rakazo 2 | terminal · old ASUS | 100.76.116.65 | 5175 |
| Rakazo 3 | terminal-1 · Acer | 100.122.176.123 | 5174 |
| ntfy | terminal-2 · notifications (:2586) | 100.112.192.117 | 2587 |
| Ollama | terminal-2 · local models (:11434) | 100.112.192.117 | 11434 |

## How it works

The phone has no direct tailnet route — it reaches Tailscale through a
userspace `tailscaled` running in Termux (`SOCKS5 127.0.0.1:1055`). A browser
can't use that proxy, so each icon:

1. asks Termux (`RUN_COMMAND`) to run `~/bin/tsfwd <alias> <port>`, which
   keeps an `ssh -L <port>:127.0.0.1:5173` forward alive (auto-reconnect loop,
   reuses the forwards `tunnels` already maintains for 5173/5174);
2. polls `127.0.0.1:<port>` until the tunnel answers (max ~25 s);
3. opens `http://127.0.0.1:<port>` in the default browser.

If Tailscale SSH **check mode** demands re-auth, `tsfwd` pops the
`login.tailscale.com/a/...` URL in the browser once per URL; approving it
lets the next retry connect.

## Requirements

- Termux with `allow-external-apps=true` in `~/.termux/termux.properties`
- `tailscaled` userspace daemon (`~/tailscale-bin/ts-up.sh`, also started by
  Termux:Boot) and ssh config aliases `asus` / `terminal` / `acer`
- `~/bin/tsfwd` (installed by this repo's setup, see `tsfwd` file)

## Build

Termux-only toolchain: `aapt2`, `ecj`, `dx`, `zipalign`, `apksigner`.

```
./build.sh
# -> app/build/outputs/apk/debug/app-debug.apk
```

Three launcher icons come from `activity-alias` entries `.R1/.R2/.R3` in the
manifest, all targeting the single `MainActivity`.

Package: `com.rakazo.app` · minSdk 21 · targetSdk 33
