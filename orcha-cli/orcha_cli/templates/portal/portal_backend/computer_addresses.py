"""The IPv4 addresses of this computer that a phone could use, best first."""

from __future__ import annotations

import ipaddress
import re
import socket
import subprocess

_PRIVATE_LINK = ipaddress.ip_network("100.64.0.0/10")  # Tailscale and NordVPN Meshnet
# VPN and mesh interfaces by name, for the ones that do not say POINTOPOINT (`ip` never does).
_TUNNELS = ("utun", "tun", "tap", "ipsec", "ppp", "wg", "gpd", "tailscale", "zt", "feth")


def _interfaces() -> list[tuple[str, str, bool]]:
    """[(interface, address, tunnel)] from the system's own tool; [] when there is none."""
    for argv in (["/sbin/ifconfig"], ["ip", "-4", "-o", "addr"]):
        try:
            text = subprocess.run(argv, capture_output=True, text=True, timeout=5).stdout
        except (OSError, subprocess.SubprocessError):
            continue
        found, name, tunnel = [], "", False
        for line in text.splitlines():
            head = re.match(r"(?:\d+:\s+)?([A-Za-z0-9._-]+?)(?:@\S+)?:?\s", line)
            if head and not line[0].isspace():
                name = head.group(1)
                tunnel = "POINTOPOINT" in line or name.startswith(_TUNNELS)
            found += [(name, address, tunnel) for address in re.findall(r"\binet (\d+\.\d+\.\d+\.\d+)", line)]
        if found:
            return found
    return []


def _default_route() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(("192.0.2.1", 80))  # no packet is sent: this only asks for the route
            return probe.getsockname()[0]
    except OSError:
        return ""


def phone_addresses() -> list[dict]:
    """[{address, kind}]: ``network`` = Wi-Fi or cable, ``private`` = a VPN or mesh network.

    The network comes first, also while a VPN carries all traffic of the computer: a phone on
    the same Wi-Fi cannot reach the address that the VPN gave to this computer."""
    default = _default_route()
    rows = {}
    for name, address, tunnel in _interfaces() + ([("", default, False)] if default else []):
        ip = ipaddress.ip_address(address)
        if ip.is_loopback or ip.is_link_local or ip.is_unspecified or address in rows:
            continue
        if name.startswith(("bridge", "docker", "br-", "veth", "vmnet", "vmenet")):
            continue  # networks inside this computer: a phone is never on them
        private = tunnel or ip in _PRIVATE_LINK
        rows[address] = {"address": address, "kind": "private" if private else "network"}
    return sorted(rows.values(), key=lambda r: (r["kind"] != "network", r["address"] != default))
