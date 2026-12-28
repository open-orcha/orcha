"""Load portal HTML and return an actionable response when assets are missing."""

import hashlib
import json
import pathlib
import re

from fastapi.responses import HTMLResponse

STATIC_DIR = pathlib.Path(__file__).parent.parent / "static"
# The React shell every page route serves, and the folder `orcha update` builds the
# screens into on a source install (orcha_cli/cli_portal_build.py; git ignores it).
# Each build has its own folder there; the stamp file names the one in use.
SHELL_PAGE = "dist/index.html"
LOCAL_DIST = "dist-local"
BUILD_STAMP = ".orcha-build.json"
_BUILD_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
# (stamp signature, shipped shell signature) -> shell of the local build, or None.
_LOCAL_BUILD_CACHE: dict[str, tuple[tuple, str | None]] = {}
# name -> ((st_mtime_ns, st_size), html). The signature lets a rebuilt page (a pulled
# update, `npm run build`) replace the cached copy without a restart. Serving the old
# copy would point browsers at a hashed script the rebuild deleted: a blank page (#297).
_HTML_CACHE: dict[str, tuple[tuple[int, int], str]] = {}


def _signature(path: pathlib.Path) -> tuple[int, int, int] | None:
    try:
        stat = path.stat()
    except OSError:
        return None
    # The stamp is replaced by a new file each time, so the inode changes even when a
    # coarse file-system clock gives two stamps the same time.
    return (stat.st_mtime_ns, stat.st_size, stat.st_ino)


def _read_local_shell(stamp_path: pathlib.Path, shipped: pathlib.Path) -> str | None:
    try:
        stamp = json.loads(stamp_path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    name = stamp.get("build") if isinstance(stamp, dict) else None
    if not isinstance(name, str) or not _BUILD_NAME.match(name):
        return None
    try:
        shipped_sha256 = hashlib.sha256(shipped.read_bytes()).hexdigest()
    except OSError:
        shipped_sha256 = None
    if shipped_sha256 is not None and stamp.get("base_index_sha256") != shipped_sha256:
        return None
    return f"{LOCAL_DIST}/{name}/index.html"


def local_shell() -> str | None:
    """Return the shell of the local build in use (a path under static/), or None.

    A build is in use when the stamp names it, its folder is complete and it was made on
    top of the shipped bundle. The stamp is replaced in one step after the build folder
    is in place, so a half-written build is never named. It records the hash of the
    shipped `dist/index.html` at build time: when a pull brings another shipped bundle,
    that one wins until `orcha update` runs again.
    """
    stamp_path = STATIC_DIR / LOCAL_DIST / BUILD_STAMP
    shipped = STATIC_DIR / SHELL_PAGE
    key = (_signature(stamp_path), _signature(shipped))
    cached = _LOCAL_BUILD_CACHE.get("state")
    if cached is None or cached[0] != key:
        shell = _read_local_shell(stamp_path, shipped) if key[0] is not None else None
        cached = (key, shell)
        _LOCAL_BUILD_CACHE["state"] = cached
    shell = cached[1]
    if shell is None or not (STATIC_DIR / shell).is_file():
        return None
    return shell


def serve_page(name: str) -> HTMLResponse:
    if name == SHELL_PAGE:
        name = local_shell() or name
    path = STATIC_DIR / name
    if not path.is_file():
        _HTML_CACHE.pop(name, None)
        cause = (
            "the portal/static/ directory is missing entirely"
            if not STATIC_DIR.is_dir()
            else f"portal/static/{name} is missing"
        )
        return HTMLResponse(missing_static_page(name, cause), status_code=503)
    stat = path.stat()
    signature = (stat.st_mtime_ns, stat.st_size)
    cached = _HTML_CACHE.get(name)
    if cached is None or cached[0] != signature:
        cached = (signature, path.read_text(encoding="utf-8"))
        _HTML_CACHE[name] = cached
    return HTMLResponse(cached[1])


def missing_static_page(name: str, cause: str) -> str:
    return f"""<!doctype html>
<html lang=en><head><meta charset=utf-8>
<meta name=viewport content="width=device-width, initial-scale=1">
<title>Embodent · portal not provisioned</title>
<style>
  body{{margin:0;min-height:100vh;display:grid;place-items:center;
    background:#0b0e14;color:#e6ebf5;
    font:15px/1.6 ui-sans-serif,system-ui,-apple-system,"Segoe UI",Roboto,Helvetica,Arial}}
  .card{{max-width:640px;margin:24px;padding:28px 30px;background:#141925;
    border:1px solid #263149;border-radius:16px;box-shadow:0 8px 30px rgba(0,0,0,.35)}}
  h1{{margin:0 0 6px;font-size:20px}}
  .sub{{color:#fbbf24;font-weight:600;margin-bottom:18px}}
  p{{color:#8a97b1;margin:10px 0}}
  code,pre{{font:13px ui-monospace,SFMono-Regular,Menlo,monospace}}
  pre{{background:#0b0e14;border:1px solid #263149;border-radius:10px;
    padding:12px 14px;overflow-x:auto;color:#e6ebf5}}
  .muted{{color:#5b6680;font-size:13px;margin-top:18px}}
</style></head><body>
<div class=card>
  <h1>Portal not fully provisioned</h1>
  <div class=sub>Static page <code>{name}</code> couldn&#39;t be served</div>
  <p>The API is running, but {cause}. This <code>.orcha/</code> stack most
     likely predates PR&nbsp;#10, when the dashboard HTML moved out of
     <code>main.py</code> into <code>portal/static/</code>.</p>
  <p>Fix it from this project root:</p>
  <pre>uv tool install --reinstall --from &lt;repo&gt;/orcha-cli orcha-cli
orcha down -v &amp;&amp; orcha init</pre>
  <p class=muted>After re-init, reload this page (a hard refresh clears any
     cached old bundle). — Orcha #13</p>
</div></body></html>"""
