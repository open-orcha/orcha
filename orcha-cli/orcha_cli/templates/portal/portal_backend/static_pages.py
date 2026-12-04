"""Load portal HTML and return an actionable response when assets are missing."""

import hashlib
import json
import pathlib

from fastapi.responses import HTMLResponse

STATIC_DIR = pathlib.Path(__file__).parent.parent / "static"
# The React shell every page route serves, and the folder `orcha update` builds the
# screens into on a source install (orcha_cli/cli_portal_build.py; git ignores it).
SHELL_PAGE = "dist/index.html"
LOCAL_DIST = "dist-local"
BUILD_STAMP = ".orcha-build.json"
# ((stamp, local shell, shipped shell) file signatures) -> is the local build in use.
_LOCAL_BUILD_CACHE: dict[str, tuple[tuple, bool]] = {}
# name -> ((st_mtime_ns, st_size), html). The signature lets a rebuilt page (a pulled
# update, `npm run build`) replace the cached copy without a restart. Serving the old
# copy would point browsers at a hashed script the rebuild deleted: a blank page (#297).
_HTML_CACHE: dict[str, tuple[tuple[int, int], str]] = {}


def _signature(path: pathlib.Path) -> tuple[int, int] | None:
    try:
        stat = path.stat()
    except OSError:
        return None
    return (stat.st_mtime_ns, stat.st_size)


def local_build_active() -> bool:
    """True when a complete local build exists and was made on top of the shipped bundle.

    The stamp is the last file a build writes, so a folder without it is half-written and
    ignored. It records the hash of the shipped `dist/index.html` at build time: when a
    pull brings another shipped bundle, that one wins until `orcha update` runs again.
    """
    local = STATIC_DIR / LOCAL_DIST
    stamp_path = local / BUILD_STAMP
    shipped = STATIC_DIR / SHELL_PAGE
    key = (_signature(stamp_path), _signature(local / "index.html"), _signature(shipped))
    cached = _LOCAL_BUILD_CACHE.get("state")
    if cached is not None and cached[0] == key:
        return cached[1]
    active = False
    if key[0] is not None and key[1] is not None:
        try:
            stamp = json.loads(stamp_path.read_text(encoding="utf-8"))
            if isinstance(stamp, dict):
                active = key[2] is None or (
                    stamp.get("base_index_sha256")
                    == hashlib.sha256(shipped.read_bytes()).hexdigest()
                )
        except (OSError, ValueError):
            active = False
    _LOCAL_BUILD_CACHE["state"] = (key, active)
    return active


def serve_page(name: str) -> HTMLResponse:
    if name == SHELL_PAGE and local_build_active():
        name = f"{LOCAL_DIST}/index.html"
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
