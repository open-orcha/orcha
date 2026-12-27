"""The certificate of the phone door: one self-signed P-256 certificate for this computer.

Phones trust it by its fingerprint (docs/phone-pairing-protocol.md), not by a name, so it
survives a new network address. It is made with the ``openssl`` program of the system, once,
in ``~/.orcha/phone-door/``; every project on the computer uses the same one.
"""

from __future__ import annotations

import fcntl
import hashlib
import os
import pathlib
import shutil
import ssl
import subprocess
import tempfile

FILE = "phone-door.pem"
DAYS = "7300"  # phones pin the fingerprint, so an expiry would only force everybody to pair again


class CertificateError(Exception):
    """A plain reason why the phone door has no usable certificate."""


def certificate_dir() -> pathlib.Path:
    return pathlib.Path(os.environ.get("ORCHA_PHONE_DOOR_DIR") or pathlib.Path.home() / ".orcha" / "phone-door")


def _openssl() -> str:
    for candidate in ("/usr/bin/openssl", shutil.which("openssl")):
        if candidate and os.access(candidate, os.X_OK):
            return candidate
    raise CertificateError("The openssl program is not on this computer, so no certificate can be made.")


def _make(folder: pathlib.Path) -> None:
    """Write key and certificate as one private file with one rename: a crash leaves either
    nothing or a pair that fits, and the key is readable by its owner only from the start."""
    with tempfile.TemporaryDirectory(dir=folder, prefix=".new-") as tmp:  # mkdtemp: mode 0700
        key, cert = pathlib.Path(tmp) / "key.pem", pathlib.Path(tmp) / "cert.pem"
        config = pathlib.Path(tmp) / "openssl.cnf"
        config.write_text("[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n"
                          "[dn]\nCN=orcha-phone-door\n[ext]\nbasicConstraints=critical,CA:FALSE\n"
                          "keyUsage=critical,digitalSignature\nextendedKeyUsage=serverAuth\n"
                          "subjectAltName=DNS:orcha-phone-door\n")
        os.close(os.open(key, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
        for argv in (
            [_openssl(), "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", str(key)],
            [_openssl(), "req", "-new", "-x509", "-sha256", "-key", str(key), "-days", DAYS,
             "-config", str(config), "-out", str(cert)],
        ):
            done = subprocess.run(argv, capture_output=True, text=True, timeout=30)
            if done.returncode != 0:
                raise CertificateError("openssl could not make a certificate.")
        both = pathlib.Path(tmp) / FILE
        with open(os.open(both, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as out:
            out.write(key.read_text() + cert.read_text())
            out.flush()
            os.fsync(out.fileno())
        os.replace(both, folder / FILE)


def fingerprint(path: pathlib.Path) -> bytes:
    text = path.read_text()
    return hashlib.sha256(ssl.PEM_cert_to_DER_cert(text[text.index(ssl.PEM_HEADER):])).digest()


def ensure_certificate() -> tuple[pathlib.Path, bytes]:
    """(file with key and certificate, fingerprint); made on the first call on this computer."""
    folder = certificate_dir()
    try:
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        with open(folder / ".lock", "w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)  # several projects can start at the same time
            path = folder / FILE
            if not path.exists():
                _make(folder)
            if path.stat().st_mode & 0o077:
                raise CertificateError(f"Other users can read {path}. Run: chmod 600 {path}")
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(path)  # a damaged file stops here
            return path, fingerprint(path)
    except CertificateError:
        raise
    except (OSError, ValueError, ssl.SSLError, subprocess.SubprocessError) as error:
        raise CertificateError(f"The certificate files in {folder} cannot be used ({type(error).__name__}).") from error
