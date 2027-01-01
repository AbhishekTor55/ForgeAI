#!/usr/bin/env python3
"""Forge's paired Ubuntu Wayland agent. Control is gated by XDG desktop portals."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import ipaddress
import json
import os
import re
import shlex
import signal
import socket
import ssl
import subprocess
import tempfile
import time
import uuid
from pathlib import Path
from typing import Any

from aiohttp import web
from dbus_next import Message, MessageType, Variant
from dbus_next.aio import MessageBus
from PIL import Image


PORT = 8765
TAILSCALE_IPV4 = ipaddress.ip_network("100.64.0.0/10")
MAX_COMMAND_CHARS = 4000
MAX_OUTPUT_BYTES = 64 * 1024
MAX_SCREEN_BYTES = 8 * 1024 * 1024
PORTAL = "org.freedesktop.portal.Desktop"
PORTAL_PATH = "/org/freedesktop/portal/desktop"
REMOTE = "org.freedesktop.portal.RemoteDesktop"
SCREEN = "org.freedesktop.portal.ScreenCast"
REQUEST = "org.freedesktop.portal.Request"


def variants(raw: dict[str, Any]) -> dict[str, Any]:
    return {key: value.value if isinstance(value, Variant) else value for key, value in raw.items()}


class PortalRequestError(RuntimeError):
    pass


class WaylandPortal:
    def __init__(self) -> None:
        self.bus: MessageBus | None = None
        self.session: str | None = None
        self.stream_id: int | None = None
        self.stream_width = 0
        self.stream_height = 0
        self.pipewire_fd: int | None = None
        self.portal_state = "waiting_for_desktop_permission"
        self.last_capture_size = (0, 0)
        self._responses: dict[str, tuple[int, dict[str, Any]]] = {}
        self._waiters: dict[str, asyncio.Future[tuple[int, dict[str, Any]]]] = {}

    def _on_message(self, message: Message) -> bool:
        if message.message_type != MessageType.SIGNAL or message.interface != REQUEST or message.member != "Response":
            return False
        if len(message.body) < 2:
            return False
        path = message.path or ""
        response = (int(message.body[0]), variants(message.body[1]))
        waiter = self._waiters.get(path)
        if waiter and not waiter.done():
            waiter.set_result(response)
        else:
            self._responses[path] = response
        return False

    async def _call(self, interface: str, member: str, signature: str, body: list[Any], path: str = PORTAL_PATH) -> Message:
        assert self.bus is not None
        reply = await self.bus.call(Message(
            destination=PORTAL,
            path=path,
            interface=interface,
            member=member,
            signature=signature,
            body=body,
        ))
        if reply.message_type == MessageType.ERROR:
            raise PortalRequestError(reply.body[0] if reply.body else f"Portal call {member} failed")
        return reply

    async def _request(self, interface: str, member: str, signature: str, body: list[Any]) -> dict[str, Any]:
        reply = await self._call(interface, member, signature, body)
        handle = str(reply.body[0])
        cached = self._responses.pop(handle, None)
        if cached is None:
            waiter = asyncio.get_running_loop().create_future()
            self._waiters[handle] = waiter
            try:
                cached = await asyncio.wait_for(waiter, timeout=180)
            finally:
                self._waiters.pop(handle, None)
        code, result = cached
        if code != 0:
            raise PortalRequestError(f"Ubuntu desktop permission was not granted (portal response {code}).")
        return result

    async def start(self) -> None:
        self.portal_state = "waiting_for_desktop_permission"
        self.bus = await MessageBus().connect()
        self.bus.add_message_handler(self._on_message)
        await self.bus.call(Message(
            destination="org.freedesktop.DBus",
            path="/org/freedesktop/DBus",
            interface="org.freedesktop.DBus",
            member="AddMatch",
            signature="s",
            body=["type='signal',interface='org.freedesktop.portal.Request',member='Response'"],
        ))
        suffix = uuid.uuid4().hex[:10]
        created = await self._request(REMOTE, "CreateSession", "a{sv}", [{
            "handle_token": Variant("s", "forge_req_" + suffix),
            "session_handle_token": Variant("s", "forge_session_" + suffix),
        }])
        self.session = str(created["session_handle"])

        await self._request(REMOTE, "SelectDevices", "oa{sv}", [self.session, {
            "handle_token": Variant("s", "forge_devices_" + suffix),
            "types": Variant("u", 3),  # keyboard + pointer
            "persist_mode": Variant("u", 1),  # only while this agent process is running
        }])
        await self._request(SCREEN, "SelectSources", "oa{sv}", [self.session, {
            "handle_token": Variant("s", "forge_sources_" + suffix),
            "types": Variant("u", 1),  # monitor
            "multiple": Variant("b", False),
            "cursor_mode": Variant("u", 2),
        }])
        started = await self._request(REMOTE, "Start", "osa{sv}", [
            self.session, "", {"handle_token": Variant("s", "forge_start_" + suffix)}
        ])
        streams = started.get("streams", [])
        if not streams:
            raise PortalRequestError("Ubuntu granted input but returned no screen stream.")
        self.stream_id = int(streams[0][0])
        props = variants(streams[0][1])
        size = props.get("size") or props.get("logical_size") or (0, 0)
        if isinstance(size, (list, tuple)) and len(size) == 2:
            self.stream_width, self.stream_height = int(size[0]), int(size[1])

        fd_reply = await self._call(SCREEN, "OpenPipeWireRemote", "oa{sv}", [self.session, {}])
        fd_value = fd_reply.body[0]
        fd_list = getattr(fd_reply, "unix_fds", []) or []
        if hasattr(fd_value, "fd"):
            self.pipewire_fd = os.dup(fd_value.fd)
        elif isinstance(fd_value, int) and 0 <= fd_value < len(fd_list):
            self.pipewire_fd = os.dup(fd_list[fd_value])
        elif isinstance(fd_value, int) and fd_value >= 0:
            self.pipewire_fd = os.dup(fd_value)
        else:
            raise PortalRequestError("The portal did not return a usable PipeWire screen handle.")
        os.set_inheritable(self.pipewire_fd, True)
        self.portal_state = "approved"

    async def close(self) -> None:
        if self.pipewire_fd is not None:
            try:
                os.close(self.pipewire_fd)
            except OSError:
                pass
            self.pipewire_fd = None
        if self.bus is not None and self.session:
            try:
                await self._call("org.freedesktop.portal.Session", "Close", "", [], path=self.session)
            except Exception:
                pass
        if self.bus is not None:
            self.bus.disconnect()
            self.bus = None
        self.portal_state = "stopped"

    async def _input(self, method: str, signature: str, body: list[Any]) -> None:
        if self.bus is None or self.session is None or self.portal_state != "approved":
            raise PortalRequestError("Approve Forge in Ubuntu's screen and input permission dialog first.")
        await self._call(REMOTE, method, signature, [self.session, *body])

    def status(self) -> dict[str, Any]:
        return {
            "portal": self.portal_state,
            "user": os.environ.get("USER") or __import__("pwd").getpwuid(os.getuid()).pw_name,
            "home": str(Path.home()),
            "working_directory": str(Path.home()),
            "screen_width": self.stream_width,
            "screen_height": self.stream_height,
            "input": "keyboard_and_pointer" if self.portal_state == "approved" else "not_available",
        }

    async def screenshot(self) -> dict[str, Any]:
        if self.portal_state != "approved" or self.pipewire_fd is None or self.stream_id is None:
            raise PortalRequestError("Approve Forge in Ubuntu's screen and input permission dialog first.")
        binary = "gst-launch-1.0"
        node_id = self.stream_id
        fd = self.pipewire_fd
        with tempfile.TemporaryDirectory(prefix="forge-screen-") as temp_dir:
            raw_path = Path(temp_dir) / "desktop.jpg"
            command = [
                binary, "-q",
                "pipewiresrc", f"fd={fd}", f"path={node_id}", "num-buffers=1", "do-timestamp=true",
                "!", "videoconvert", "!", "jpegenc", "quality=83", "!", "filesink", f"location={raw_path}",
            ]
            try:
                done = await asyncio.to_thread(
                    subprocess.run, command, check=False, capture_output=True, timeout=10, pass_fds=(fd,)
                )
            except FileNotFoundError as exc:
                raise PortalRequestError("Install gstreamer1.0-tools and gstreamer1.0-pipewire on Ubuntu to capture the approved screen.") from exc
            except subprocess.TimeoutExpired as exc:
                raise PortalRequestError("Screen capture timed out. Check the PipeWire screen stream on Ubuntu.") from exc
            if done.returncode != 0 or not raw_path.exists():
                detail = (done.stderr or done.stdout or b"").decode("utf-8", "replace")[-500:]
                raise PortalRequestError("PipeWire screenshot failed: " + (detail or "no frame returned"))
            if raw_path.stat().st_size > MAX_SCREEN_BYTES:
                raise PortalRequestError("Ubuntu screenshot exceeded the 8 MB capture limit.")
            with Image.open(raw_path) as source:
                source.load()
                source = source.convert("RGB")
                source.thumbnail((1600, 1600), Image.Resampling.LANCZOS)
                image_path = Path(temp_dir) / "screen-small.jpg"
                source.save(image_path, format="JPEG", quality=82, optimize=True)
                width, height = source.size
                payload = image_path.read_bytes()
        self.last_capture_size = (width, height)
        return {
            "ok": True,
            "mime_type": "image/jpeg",
            "width": width,
            "height": height,
            "image_base64": base64.b64encode(payload).decode("ascii"),
        }

    def _map_coordinates(self, x: int, y: int) -> tuple[float, float]:
        capture_width, capture_height = self.last_capture_size
        if capture_width <= 0 or capture_height <= 0:
            raise PortalRequestError("Take a fresh screenshot before clicking.")
        if not (0 <= x < capture_width and 0 <= y < capture_height):
            raise PortalRequestError(f"Coordinates must be within the latest screenshot ({capture_width}x{capture_height}).")
        width = self.stream_width or capture_width
        height = self.stream_height or capture_height
        return (x * width / capture_width, y * height / capture_height)

    async def click(self, x: int, y: int, button: str) -> None:
        if button not in {"left", "middle", "right"}:
            raise ValueError("button must be left, middle, or right")
        px, py = self._map_coordinates(x, y)
        assert self.stream_id is not None
        code = {"left": 0x110, "middle": 0x112, "right": 0x111}[button]
        try:
            await self._input("NotifyPointerMotionAbsolute", "oua{sv}dd", [self.stream_id, {}, px, py])
            await self._input("NotifyPointerButton", "a{sv}iu", [{}, code, 1])
        finally:
            try:
                await self._input("NotifyPointerButton", "a{sv}iu", [{}, code, 0])
            finally:
                self.last_capture_size = (0, 0)

    async def scroll(self, direction: str, amount: int) -> None:
        if direction not in {"up", "down"}:
            raise ValueError("direction must be up or down")
        amount = max(100, min(1200, amount))
        sign = -1.0 if direction == "up" else 1.0
        try:
            await self._input("NotifyPointerAxis", "a{sv}dd", [
                {"finish": Variant("b", True)}, 0.0, sign * float(amount)
            ])
        finally:
            self.last_capture_size = (0, 0)

    async def key(self, expression: str) -> None:
        parts = [part.strip().lower() for part in expression.split("+") if part.strip()]
        if not parts or len(parts) > 4:
            raise ValueError("Use one key or a shortcut such as Ctrl+C.")
        values = [keyval(part) for part in parts]
        pressed: list[int] = []
        try:
            for value in values:
                await self._input("NotifyKeyboardKeysym", "a{sv}iu", [{}, value, 1])
                pressed.append(value)
        finally:
            for value in reversed(pressed):
                try:
                    await self._input("NotifyKeyboardKeysym", "a{sv}iu", [{}, value, 0])
                except Exception:
                    pass
            self.last_capture_size = (0, 0)

    async def type_text(self, text: str) -> None:
        if not text or len(text) > 2000:
            raise ValueError("text must contain 1 to 2,000 characters")
        try:
            for char in text:
                value = char_keysym(char)
                await self._input("NotifyKeyboardKeysym", "a{sv}iu", [{}, value, 1])
                await self._input("NotifyKeyboardKeysym", "a{sv}iu", [{}, value, 0])
                await asyncio.sleep(0.003)
        finally:
            self.last_capture_size = (0, 0)


def keyval(name: str) -> int:
    special = {
        "enter": 0xFF0D, "return": 0xFF0D, "escape": 0xFF1B, "esc": 0xFF1B,
        "tab": 0xFF09, "backspace": 0xFF08, "delete": 0xFFFF, "space": 0x20,
        "up": 0xFF52, "down": 0xFF54, "left": 0xFF51, "right": 0xFF53,
        "home": 0xFF50, "end": 0xFF57, "pageup": 0xFF55, "pagedown": 0xFF56,
        "ctrl": 0xFFE3, "control": 0xFFE3, "shift": 0xFFE1, "alt": 0xFFE9,
        "super": 0xFFEB, "meta": 0xFFEB, "f1": 0xFFBE, "f2": 0xFFBF,
        "f3": 0xFFC0, "f4": 0xFFC1, "f5": 0xFFC2, "f6": 0xFFC3,
        "f7": 0xFFC4, "f8": 0xFFC5, "f9": 0xFFC6, "f10": 0xFFC7,
        "f11": 0xFFC8, "f12": 0xFFC9,
    }
    if name in special:
        return special[name]
    if len(name) == 1 and name.isascii():
        return ord(name)
    raise ValueError("Unsupported key. Use letters, digits, Enter, Escape, Tab, arrows, F1-F12, or Ctrl/Alt/Shift/Super shortcuts.")


def char_keysym(char: str) -> int:
    if char == "\n":
        return 0xFF0D
    if char == "\t":
        return 0xFF09
    value = ord(char)
    if value == 0x20:
        return 0x20
    if value < 0x80:
        return value
    return 0x01000000 | value


class ForgeAgent:
    def __init__(self, portal: WaylandPortal, token: str) -> None:
        self.portal = portal
        self.token = token
        self.current_directory = str(Path.home())
        self.active_process: asyncio.subprocess.Process | None = None
        self.cancelled_pid: int | None = None

    def application(self) -> web.Application:
        @web.middleware
        async def auth_middleware(request: web.Request, handler):
            if request.headers.get("Authorization", "") != f"Bearer {self.token}":
                return web.json_response({"ok": False, "error": "unauthorized", "hint": "Pair this agent from Forge Settings."}, status=401)
            return await handler(request)

        app = web.Application(middlewares=[auth_middleware], client_max_size=64 * 1024)
        app.router.add_get("/health", self.health)
        app.router.add_get("/v1/status", self.status)
        app.router.add_get("/v1/screenshot", self.screenshot)
        app.router.add_post("/v1/action", self.action)
        app.router.add_post("/v1/command", self.command)
        app.router.add_post("/v1/cancel", self.cancel)
        app.on_cleanup.append(self.cleanup)
        return app

    async def health(self, _request: web.Request) -> web.Response:
        return web.json_response({"ok": True, "service": "Forge Ubuntu Wayland agent", "portal": self.portal.portal_state})

    async def status(self, _request: web.Request) -> web.Response:
        result = self.portal.status()
        result["working_directory"] = self.current_directory
        return web.json_response({"ok": True, **result})

    async def screenshot(self, _request: web.Request) -> web.Response:
        try:
            return web.json_response(await self.portal.screenshot())
        except (PortalRequestError, ValueError) as exc:
            return web.json_response({"ok": False, "error": "screenshot_failed", "hint": str(exc)}, status=503)

    async def action(self, request: web.Request) -> web.Response:
        try:
            data = await request.json()
            action_name = data.get("action")
            args = data.get("args") or {}
            if action_name == "click":
                await self.portal.click(int(args.get("x", -1)), int(args.get("y", -1)), str(args.get("button", "left")))
            elif action_name == "type":
                await self.portal.type_text(str(args.get("text", "")))
            elif action_name == "key":
                await self.portal.key(str(args.get("key", "")))
            elif action_name == "scroll":
                await self.portal.scroll(str(args.get("direction", "down")), int(args.get("amount", 480)))
            else:
                raise ValueError("action must be click, type, key, or scroll")
            return web.json_response({"ok": True, "action": action_name, "working_directory": self.current_directory})
        except (PortalRequestError, ValueError, TypeError) as exc:
            return web.json_response({"ok": False, "error": "action_failed", "hint": str(exc)}, status=400)

    async def command(self, request: web.Request) -> web.Response:
        try:
            data = await request.json()
            command = str(data.get("command", ""))
            if not command.strip() or len(command) > MAX_COMMAND_CHARS:
                raise ValueError("command must contain 1 to 4,000 characters")
            requested = str(data.get("working_directory", "")).strip()
            cwd = Path(requested or self.current_directory).expanduser().resolve()
            if not cwd.is_dir():
                raise ValueError("working_directory must be an existing directory")
            timeout_seconds = max(1, min(120, int(data.get("timeout_seconds", 120))))
            self.cancelled_pid = None
            wrapper = (
                f"cd -- {shlex.quote(str(cwd))} || exit $?;\n"
                f"{{ {command}\n}};\n"
                "__forge_status=$?;\n"
                "printf '\\n__FORGE_CWD__%s\\n__FORGE_STATUS__%s\\n' \"$PWD\" \"$__forge_status\";\n"
                "exit \"$__forge_status\"\n"
            )
            process = await asyncio.create_subprocess_exec(
                "/bin/bash", "--noprofile", "--norc", "-lc", wrapper,
                cwd=str(cwd), stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
                start_new_session=True,
            )
            self.active_process = process
            try:
                stdout, stderr = await asyncio.wait_for(process.communicate(), timeout=timeout_seconds)
            except asyncio.TimeoutError:
                await self._stop_process(process, signal.SIGINT)
                return web.json_response({
                    "ok": False, "error": "timeout", "hint": f"Command stopped after {timeout_seconds} seconds.",
                    "stdout": "", "stderr": "", "exit_code": process.returncode,
                }, status=408)
            finally:
                if self.active_process is process:
                    self.active_process = None
            stdout_text = stdout.decode("utf-8", "replace")
            stderr_text = stderr.decode("utf-8", "replace")
            marker = re.search(r"\n__FORGE_CWD__(.*)\n__FORGE_STATUS__(-?\d+)\n?$", stdout_text)
            if marker:
                candidate = Path(marker.group(1)).resolve()
                if candidate.is_dir():
                    self.current_directory = str(candidate)
                stdout_text = stdout_text[:marker.start()]
            stdout_text = stdout_text.encode("utf-8")[:MAX_OUTPUT_BYTES].decode("utf-8", "ignore")
            stderr_text = stderr_text.encode("utf-8")[:MAX_OUTPUT_BYTES].decode("utf-8", "ignore")
            code = int(process.returncode if process.returncode is not None else 1)
            return web.json_response({
                "ok": code == 0,
                "command": command,
                "working_directory": self.current_directory,
                "stdout": stdout_text,
                "stderr": stderr_text,
                "exit_code": code,
                "cancelled": self.cancelled_pid == process.pid,
            })
        except (ValueError, TypeError, json.JSONDecodeError) as exc:
            return web.json_response({"ok": False, "error": "invalid_command", "hint": str(exc)}, status=400)
        except Exception as exc:
            return web.json_response({"ok": False, "error": "command_failed", "hint": str(exc)[:500]}, status=500)

    async def cancel(self, _request: web.Request) -> web.Response:
        process = self.active_process
        if process is None or process.returncode is not None:
            return web.json_response({"ok": True, "cancelled": False, "hint": "No Ubuntu command is currently running."})
        self.cancelled_pid = process.pid
        await self._stop_process(process, signal.SIGINT)
        return web.json_response({"ok": True, "cancelled": True, "pid": process.pid})

    @staticmethod
    async def _stop_process(process: asyncio.subprocess.Process, sig: int) -> None:
        if process.returncode is not None:
            return
        try:
            os.killpg(process.pid, sig)
            await asyncio.wait_for(process.wait(), timeout=2.0)
        except (ProcessLookupError, asyncio.TimeoutError):
            if process.returncode is None:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                    await asyncio.wait_for(process.wait(), timeout=1.0)
                except (ProcessLookupError, asyncio.TimeoutError):
                    if process.returncode is None:
                        try:
                            os.killpg(process.pid, signal.SIGKILL)
                        except ProcessLookupError:
                            pass
                        await process.wait()

    async def cleanup(self, _app: web.Application) -> None:
        if self.active_process and self.active_process.returncode is None:
            await self._stop_process(self.active_process, signal.SIGINT)
        await self.portal.close()


def private_lan_ip() -> str:
    """Choose an assigned LAN or explicit Tailscale IPv4 address."""
    override = os.environ.get("FORGE_LAN_IP", "").strip()
    if override:
        try:
            address = ipaddress.ip_address(override)
            if address.version == 4 and (
                address in TAILSCALE_IPV4 or
                address.is_private and not address.is_loopback and not address.is_link_local
            ):
                return str(address)
        except ValueError:
            pass
        raise RuntimeError("FORGE_LAN_IP must be an assigned LAN IPv4 address or a Tailscale 100.64.0.0/10 address.")

    ip: str | None = None
    probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        # This only selects a route; UDP connect sends no packet. A missing route is normal
        # on an offline LAN, so fall back to addresses actually assigned to local interfaces.
        probe.connect(("192.0.2.1", 9))
        ip = probe.getsockname()[0]
    except OSError:
        pass
    finally:
        probe.close()
    if ip:
        try:
            address = ipaddress.ip_address(ip)
            if address.version == 4 and (
                address in TAILSCALE_IPV4 or
                address.is_private and not address.is_loopback and not address.is_link_local
            ):
                return str(address)
        except ValueError:
            pass

    try:
        result = subprocess.run(
            ["ip", "-j", "-4", "addr", "show", "up"],
            check=True, capture_output=True, text=True, timeout=3,
        )
        interfaces = json.loads(result.stdout)
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
        raise RuntimeError(
            "No default route is available and local IPv4 addresses could not be listed. "
            "Connect Ubuntu to the same LAN/Wi-Fi as the phone, or install the iproute2 `ip` command."
        ) from exc

    blocked_prefixes = ("lo", "docker", "br-", "virbr", "veth", "podman", "lxc", "tun", "tap", "wg", "tailscale", "zt", "cni")
    candidates: list[tuple[int, str]] = []
    for interface in interfaces:
        name = str(interface.get("ifname", ""))
        if not name or name.startswith(blocked_prefixes):
            continue
        for info in interface.get("addr_info", []):
            if info.get("family") != "inet":
                continue
            candidate = str(info.get("local", ""))
            try:
                address = ipaddress.ip_address(candidate)
            except ValueError:
                continue
            if address.version != 4 or not address.is_private or address.is_loopback or address.is_link_local:
                continue
            # Prefer an ordinary, globally scoped interface address when no route exists.
            scope_priority = 0 if info.get("scope") == "global" else 1
            candidates.append((scope_priority, candidate))
    if candidates:
        candidates.sort()
        return candidates[0][1]
    raise RuntimeError(
        "Ubuntu has no assigned private IPv4 address. Connect it to the same Wi-Fi/Ethernet LAN as the phone, "
        "then run the agent again. You can check with `ip -4 addr`; if several LANs exist, set FORGE_LAN_IP first."
    )


def config_material() -> tuple[Path, Path, str, str]:
    config_dir = Path.home() / ".config" / "forge-linux-agent"
    config_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chmod(config_dir, 0o700)
    key_file = config_dir / "key.pem"
    cert_file = config_dir / "cert.pem"
    token_file = config_dir / "pairing-token"
    if not key_file.exists() or not cert_file.exists():
        ip = private_lan_ip()
        subprocess.run([
            "openssl", "req", "-x509", "-newkey", "rsa:3072", "-nodes", "-days", "825",
            "-keyout", str(key_file), "-out", str(cert_file), "-subj", "/CN=ForgeUbuntuAgent",
            "-addext", f"subjectAltName=IP:{ip}",
        ], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        os.chmod(key_file, 0o600)
        os.chmod(cert_file, 0o600)
    if not token_file.exists():
        token_file.write_text(__import__("secrets").token_urlsafe(32) + "\n", encoding="utf-8")
        os.chmod(token_file, 0o600)
    token = token_file.read_text(encoding="utf-8").strip()
    certificate_sha256 = hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert_file.read_text(encoding="ascii"))).hexdigest()
    return cert_file, key_file, token, certificate_sha256


async def main() -> None:
    ip = private_lan_ip()
    cert_file, key_file, token, fingerprint = config_material()
    print(json.dumps({
        "host": ip,
        "port": PORT,
        "token": token,
        "certificate_sha256": fingerprint,
    }, separators=(",", ":")), flush=True)
    print("Paste that JSON line in Forge → Settings → Linux desktop → paste pairing line.", flush=True)
    print("Approve the Ubuntu screen and input dialog when it appears. Press Ctrl+C to stop the agent.", flush=True)

    portal = WaylandPortal()
    agent = ForgeAgent(portal, token)
    portal_task = asyncio.create_task(portal.start(), name="wayland-portal-approval")

    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(str(cert_file), str(key_file))
    runner = web.AppRunner(agent.application(), access_log=None)
    await runner.setup()
    site = web.TCPSite(runner, host=ip, port=PORT, ssl_context=tls, shutdown_timeout=3)
    await site.start()
    print(f"Forge agent listening on https://{ip}:{PORT} (bound only to this LAN interface).", flush=True)
    try:
        await portal_task
    except asyncio.CancelledError:
        raise
    except Exception as exc:
        portal.portal_state = "permission_required"
        print(f"Wayland portal setup is not ready: {exc}", flush=True)
    try:
        while True:
            await asyncio.sleep(3600)
    finally:
        if not portal_task.done():
            portal_task.cancel()
        await runner.cleanup()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
