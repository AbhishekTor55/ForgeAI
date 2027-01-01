# Forge Ubuntu Wayland agent

This companion lets Forge control one Ubuntu desktop from the same trusted LAN or private Tailscale network. It uses Ubuntu's XDG RemoteDesktop and ScreenCast portals for keyboard, pointer, and screen permission. The first run opens Ubuntu's own approval dialog. Access lasts only while the agent process is running.

## Install on Ubuntu 26.04 Wayland

Open a terminal in this folder and install the desktop-side packages:

```bash
sudo apt update
sudo apt install python3-venv openssl gstreamer1.0-tools gstreamer1.0-pipewire gstreamer1.0-plugins-good
./setup.sh
```

Start the agent from the logged-in GNOME Wayland session:

```bash
.venv/bin/python forge_linux_agent.py
```

Approve the Ubuntu dialog that asks to share a monitor and allow keyboard/pointer control. Keep this terminal and agent running. The agent prints one compact JSON pairing line. In Forge open **Settings → Linux desktop → paste pairing line → save and test**. Keep the phone and Ubuntu desktop on the same Wi-Fi/LAN.

## Recommended when LAN access is blocked: Tailscale

Install Tailscale on Ubuntu using its [Linux install instructions](https://tailscale.com/docs/install/linux), then authenticate it:

```bash
sudo tailscale up
tailscale ip -4
```

Install the [Tailscale Android app](https://tailscale.com/docs/install/android), sign in to the same tailnet, and turn on its VPN connection. On Ubuntu, start Forge's agent bound to the Tailscale address:

```bash
FORGE_LAN_IP="$(tailscale ip -4)" .venv/bin/python forge_linux_agent.py
```

Paste the new JSON pairing line in Forge. The phone's Tailscale VPN must be connected while using desktop control. Forge accepts Tailscale's `100.64.0.0/10` addresses. Tailscale keeps these device addresses stable across Wi-Fi/cellular changes; its clients must be signed in to the same tailnet. [Tailscale device access guide](https://tailscale.com/docs/use-cases/personal-or-at-home-use/access-nas-media-file-servers?tab=android)

For direct LAN use, the agent first tries Ubuntu's selected route, then falls back to an assigned private IPv4 address on an active interface. If Ubuntu has several LAN interfaces, set `FORGE_LAN_IP` to the address that can reach the phone. The agent uses HTTPS with a self-signed certificate pinned in Forge and requires a random bearer token on every request. Do not set up router port forwarding.

## How use works

1. Forge checks the agent and the current Ubuntu user, home, and working directory.
2. For graphical work Forge requests a screenshot, examines it, performs one action, and checks another screenshot. Click coordinates refer to the most recent screenshot.
3. For a terminal command, Forge shows the exact command and working directory and waits for an explicit voice or button approval. It runs as the logged-in Ubuntu account. The Stop control sends an interrupt to the running process group.
4. A shell command can change the agent's remembered working directory; later commands without a directory continue there. Restarting the agent starts at the Ubuntu home directory.

The agent does not start with root privileges or use Android root, ADB, or Shizuku. A command that explicitly requests `sudo` still depends on Ubuntu's own sudo policy and may not work without an interactive terminal; enter privileged commands manually in Ubuntu when needed.

## Data and permissions

- The D-Bus portal permission is approved on the Ubuntu desktop. Forge cannot grant or bypass it.
- A token, private TLS key, and certificate live under `~/.config/forge-linux-agent/` with user-only permissions. Forge stores the token and certificate SHA-256 pin using Android encrypted preferences.
- No MCP server is exposed. The small HTTPS API binds to the private LAN interface; it is not intended for internet exposure.
- Screenshots go from the Ubuntu agent to Forge, then to the active Gemini Live voice session for visual reasoning. Desktop screenshots are not routed through the live camera UI.
- `linux_desktop_run_command` accepts a user-confirmed command and runs it as the logged-in Ubuntu account. Keep normal account and sudo protections enabled.

## Troubleshooting

- **No permission dialog:** run the agent from the active graphical GNOME Wayland session, not an SSH shell. Check that `XDG_SESSION_TYPE=wayland` and that `xdg-desktop-portal` plus Ubuntu's GNOME portal backend are running.
- **Connected but portal says permission required:** stop the agent with Ctrl+C, run it again in the desktop session, and approve the dialog.
- **Screenshot failed:** check that the packages above installed `pipewiresrc` and `jpegenc`; restarting the agent renews its screen stream.
- **No local IP found:** connect Ubuntu to the same Wi-Fi/Ethernet LAN as the phone and check `ip -4 addr`, or use Tailscale and set `FORGE_LAN_IP` to the address printed by `tailscale ip -4`.
- **Phone cannot connect:** confirm both devices are on the same LAN, use the IP printed by the agent, check the phone's Wi-Fi/VPN isolation and Ubuntu firewall, and keep the token and fingerprint unchanged.
- **Permission was revoked:** stop and restart the agent; Ubuntu will show a new approval request.

## API used by Forge

All routes require `Authorization: Bearer <pairing-token>` over the pinned TLS connection: `GET /health`, `GET /v1/status`, `GET /v1/screenshot`, `POST /v1/action`, `POST /v1/command`, and `POST /v1/cancel`. Requests and responses are JSON; command output is capped at 64 KiB per stream and command runtime at 120 seconds.
