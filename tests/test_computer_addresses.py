"""Which address of this computer the pairing code carries, with and without a VPN."""

import types

import pytest

from portal_backend import computer_addresses

WIFI, VPN = "192.168.86.35", "10.20.30.40"
MAC = f"""lo0: flags=8049<UP,LOOPBACK,RUNNING,MULTICAST> mtu 16384
\tinet 127.0.0.1 netmask 0xff000000
en0: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
\tinet6 fe80::1%en0 prefixlen 64 secured scopeid 0xf
\tinet {WIFI} netmask 0xffffff00 broadcast 192.168.86.255
en10: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
\tinet 169.254.4.205 netmask 0xffff0000 broadcast 169.254.255.255
bridge100: flags=8a63<UP,BROADCAST,SMART,RUNNING,ALLMULTI,SIMPLEX,MULTICAST> mtu 1500
\tinet 192.168.64.1 netmask 0xffffff00 broadcast 192.168.64.255
"""
LINUX = f"""1: lo    inet 127.0.0.1/8 scope host lo\\       valid_lft forever
2: wlan0    inet {WIFI}/24 brd 192.168.86.255 scope global dynamic wlan0\\       valid_lft 80000sec
3: docker0    inet 172.17.0.1/16 brd 172.17.255.255 scope global docker0\\       valid_lft forever
"""


def _point_to_point(name):
    return (f"{name}: flags=8051<UP,POINTOPOINT,RUNNING,MULTICAST> mtu 1400\n"
            f"\tinet {VPN} --> {VPN} netmask 0xffffffff\n")


def _computer(monkeypatch, default, ifconfig=None, ip=None):
    """A computer with this output of the system tools, and this address on its default route."""
    def run(argv, **_):
        text = ip if argv[0] == "ip" else ifconfig
        if text is None:
            raise FileNotFoundError(argv[0])
        return types.SimpleNamespace(stdout=text)

    monkeypatch.setattr(computer_addresses.subprocess, "run", run)
    monkeypatch.setattr(computer_addresses, "_default_route", lambda: default)


def _kinds():
    return [(row["address"], row["kind"]) for row in computer_addresses.phone_addresses()]


def test_without_a_vpn_only_the_network_address_is_listed(monkeypatch):
    _computer(monkeypatch, WIFI, ifconfig=MAC)
    assert _kinds() == [(WIFI, "network")]


# utun: most VPN apps. ipsec: the VPN that is built into macOS. ppp: L2TP and FortiClient.
# gpd: older GlobalProtect. The last name is one we do not know: only its flag tells.
@pytest.mark.parametrize("name", ["utun4", "ipsec0", "ppp0", "gpd0", "corpvpn0"])
def test_the_network_address_is_first_while_a_vpn_carries_all_traffic(monkeypatch, name):
    _computer(monkeypatch, VPN, ifconfig=_point_to_point(name) + MAC)
    assert _kinds() == [(WIFI, "network"), (VPN, "private")]


def test_a_vpn_that_looks_like_a_network_card_is_known_by_its_name(monkeypatch):
    tap = (f"tap0: flags=8843<UP,BROADCAST,RUNNING,SIMPLEX,MULTICAST> mtu 1500\n"
           f"\tinet {VPN} netmask 0xffffff00 broadcast 10.20.30.255\n")
    _computer(monkeypatch, VPN, ifconfig=tap + MAC)
    assert _kinds() == [(WIFI, "network"), (VPN, "private")]


@pytest.mark.parametrize("line", [
    f"4: tun0    inet {VPN}/24 scope global tun0\\       valid_lft forever\n",
    f"4: wg0    inet {VPN}/32 scope global wg0\\       valid_lft forever\n",
])
def test_linux_lists_the_network_first_too(monkeypatch, line):
    _computer(monkeypatch, VPN, ip=LINUX + line)
    assert _kinds() == [(WIFI, "network"), (VPN, "private")]


def test_a_vpn_address_is_offered_when_there_is_no_other(monkeypatch):
    _computer(monkeypatch, VPN, ifconfig=_point_to_point("utun4"))
    assert _kinds() == [(VPN, "private")]


def test_of_two_network_addresses_the_one_that_carries_the_traffic_is_first(monkeypatch):
    cable = ("en7: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500\n"
             "\tinet 192.168.86.90 netmask 0xffffff00 broadcast 192.168.86.255\n")
    _computer(monkeypatch, "192.168.86.90", ifconfig=MAC + cable)
    assert _kinds() == [("192.168.86.90", "network"), (WIFI, "network")]
