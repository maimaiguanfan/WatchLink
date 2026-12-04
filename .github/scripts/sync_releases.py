"""Mirror published WatchLink releases; never execute upstream code."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from datetime import datetime, timedelta, timezone
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import Request, urlopen

SOURCE = "maimaiguanfan/WatchLink"
TARGET = "Xposed-Modules-Repo/io.github.maimaiguanfan.watchlink"
PACKAGE = "io.github.maimaiguanfan.watchlink"
# Start with the latest release present when synchronization was installed.
SYNC_SINCE = "2026-12-04T02:01:24Z"


def api(path, *, method="GET", data=None):
    headers = {"Accept": "application/vnd.github+json",
               "X-GitHub-Api-Version": "2022-11-28",
               "User-Agent": "WatchLink-release-sync"}
    token = (os.environ.get("GH_SOURCE_TOKEN") if path.startswith(f"/repos/{SOURCE}/")
             else os.environ.get("GH_TOKEN"))
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if data is not None:
        headers["Content-Type"] = "application/json"
    request = Request("https://api.github.com" + path,
                      data=None if data is None else json.dumps(data).encode(),
                      headers=headers, method=method)
    with urlopen(request, timeout=60) as response:
        body = response.read()
        return json.loads(body) if body else None


def releases(repo):
    result = []
    page = 1
    while True:
        batch = api(f"/repos/{repo}/releases?per_page=100&page={page}")
        result.extend(batch)
        if len(batch) < 100:
            return result
        page += 1


def marker(release):
    return f"<!-- watchlink-sync:{SOURCE}:{release['id']} -->"


def asset_identity(assets):
    """Recognize identical releases that were uploaded manually before setup."""
    if not assets or any(not a.get("digest") for a in assets):
        return None
    return sorted((a["name"], a["size"], a["digest"]) for a in assets)


def already_synced(source, targets):
    identity = asset_identity(source["assets"])
    return any(not target["draft"] and (
        marker(source) in (target.get("body") or "") or
        (identity is not None and identity == asset_identity(target["assets"]))
    ) for target in targets)


def ready(release, now):
    if release["draft"] or not any(a["name"].lower().endswith(".apk")
                                   for a in release["assets"]):
        return False
    if any(a.get("state") != "uploaded" for a in release["assets"]):
        return False
    times = [release["published_at"], release["updated_at"]]
    times.extend(a["updated_at"] for a in release["assets"])
    last_update = max(datetime.fromisoformat(t.replace("Z", "+00:00")) for t in times)
    return now - last_update >= timedelta(minutes=5)


def wait_for_assets(release, seconds):
    deadline = time.monotonic() + seconds
    while not ready(release, datetime.now(timezone.utc)):
        remaining = deadline - time.monotonic()
        if remaining <= 0 or release["draft"]:
            return None
        print(f"Waiting for APK/assets to settle: {release['tag_name']}", flush=True)
        time.sleep(min(30, remaining))
        release = api(f"/repos/{SOURCE}/releases/{release['id']}")
    return release


def download_asset(asset, directory):
    name = asset["name"]
    if name in ("", ".", "..") or "/" in name or "\\" in name:
        raise ValueError(f"Invalid asset filename: {name!r}")
    url = asset["browser_download_url"]
    if not url.startswith(f"https://github.com/{SOURCE}/releases/download/"):
        raise ValueError("Unexpected upstream asset URL")
    path = directory / name
    digest = hashlib.sha256()
    # Public download: do not forward the destination token to asset hosts.
    with urlopen(Request(url, headers={"User-Agent": "WatchLink-release-sync"}),
                 timeout=120) as response, path.open("wb") as output:
        while chunk := response.read(1024 * 1024):
            digest.update(chunk)
            output.write(chunk)
    if path.stat().st_size != asset["size"]:
        raise ValueError(f"Incomplete download: {name}")
    actual = "sha256:" + digest.hexdigest()
    if asset.get("digest") and actual != asset["digest"]:
        raise ValueError(f"SHA-256 mismatch: {name}")
    return path, actual


def apk_version(path):
    aapt = os.environ.get("AAPT")
    if not aapt:
        sdk = Path(os.environ.get("ANDROID_HOME", os.environ.get("ANDROID_SDK_ROOT", "")))
        candidates = sorted((sdk / "build-tools").glob("*/aapt"))
        if not candidates:
            raise RuntimeError("Android SDK aapt not found; set AAPT to its path")
        aapt = str(candidates[-1])
    output = subprocess.check_output([aapt, "dump", "badging", str(path)],
                                     text=True, timeout=60)
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",
                      output, re.MULTILINE)
    if not match or match[1] != PACKAGE:
        raise ValueError(f"APK package must be {PACKAGE}: {path.name}")
    code, name = match[2], match[3]
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+\-]*", name):
        raise ValueError(f"Unsupported versionName for release tag: {name!r}")
    tag = f"{code}-{name}"
    subprocess.run(["git", "check-ref-format", f"refs/tags/{tag}"], check=True)
    return tag, name


def upload(release_id, path):
    url = (f"https://uploads.github.com/repos/{TARGET}/releases/"
           f"{release_id}/assets?name={quote(path.name, safe='')}")
    request = Request(url, data=path.read_bytes(), method="POST", headers={
        "Authorization": f"Bearer {os.environ['GH_TOKEN']}",
        "Accept": "application/vnd.github+json",
        "Content-Type": "application/octet-stream",
        "User-Agent": "WatchLink-release-sync",
        "X-GitHub-Api-Version": "2022-11-28",
    })
    with urlopen(request, timeout=180) as response:
        return json.load(response)


def sync_release(source, targets, dry_run):
    with tempfile.TemporaryDirectory(prefix="watchlink-sync-") as temp:
        directory = Path(temp)
        names = [a["name"] for a in source["assets"]]
        if len(names) != len(set(names)):
            raise ValueError("Duplicate upstream asset names")
        files = [download_asset(a, directory) for a in source["assets"]]
        versions = {apk_version(path) for path, _ in files
                    if path.suffix.lower() == ".apk"}
        if len(versions) != 1:
            raise ValueError("All APKs in a release must have the same package and version")
        tag, name = versions.pop()
        print(f"{source['tag_name']} -> {tag}: {len(files)} asset(s)", flush=True)
        matches = [r for r in targets if r["tag_name"] == tag or
                   marker(source) in (r.get("body") or "")]
        if len(matches) > 1:
            raise RuntimeError(f"Multiple destination releases match {tag}; inspect manually")
        target = matches[0] if matches else None
        if target and (not target["draft"] or marker(source) not in (target.get("body") or "")):
            raise RuntimeError(f"Existing release {tag} differs; refusing to overwrite it")
        if dry_run:
            print(f"Dry run: would {'resume draft' if target else 'create'} {tag}")
            return
        payload = {
            "tag_name": tag, "target_commitish": "master", "name": name,
            "body": (source.get("body") or "") + "\n\n" + marker(source),
            "prerelease": source["prerelease"], "draft": True,
        }
        if target:
            target = api(f"/repos/{TARGET}/releases/{target['id']}",
                         method="PATCH", data=payload)
        else:
            target = api(f"/repos/{TARGET}/releases", method="POST", data=payload)
        existing = {a["name"]: a for a in target["assets"]}
        for path, digest in files:
            old = existing.get(path.name)
            if old and old.get("digest") == digest and old["size"] == path.stat().st_size:
                continue
            if old:
                api(f"/repos/{TARGET}/releases/assets/{old['id']}", method="DELETE")
            uploaded = upload(target["id"], path)
            if uploaded["size"] != path.stat().st_size or (
                    uploaded.get("digest") and uploaded["digest"] != digest):
                raise RuntimeError(f"Upload verification failed: {path.name}")
        # Remove obsolete files only from drafts created by this automation.
        for old in existing.values():
            if old["name"] not in names:
                api(f"/repos/{TARGET}/releases/assets/{old['id']}", method="DELETE")
        published = api(f"/repos/{TARGET}/releases/{target['id']}", method="PATCH",
                        data={"draft": False, "make_latest": "legacy"})
        targets.append(published)
        print(f"Published {published['html_url']}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--tag", default="", help="Explicit source tag, including older versions")
    parser.add_argument("--wait-seconds", type=int, default=0,
                        help="Wait for release assets to settle (0 to 900 seconds)")
    args = parser.parse_args()
    if not 0 <= args.wait_seconds <= 900:
        parser.error("--wait-seconds must be between 0 and 900")
    if not args.dry_run and not os.environ.get("GH_TOKEN"):
        parser.error("GH_TOKEN is required for publishing; use --dry-run for local checks")
    if not args.dry_run:
        repo = api(f"/repos/{TARGET}")
        if not repo.get("permissions", {}).get("push"):
            raise RuntimeError(f"Token account cannot write to {TARGET}; check MODULES_REPO_TOKEN")
    if args.tag:
        sources = [api(f"/repos/{SOURCE}/releases/tags/{quote(args.tag, safe='')}")]
    else:
        sources = [r for r in releases(SOURCE) if not r["draft"] and
                   r["published_at"] >= SYNC_SINCE]
    targets = releases(TARGET)
    for source in sorted(sources, key=lambda r: r.get("published_at") or ""):
        if already_synced(source, targets):
            print(f"Already synchronized: {source['tag_name']}")
            continue
        settled = wait_for_assets(source, args.wait_seconds)
        if settled is None:
            print(f"Deferred until next scheduled run: {source['tag_name']}")
            continue
        # Assets can change during the wait; repeat duplicate detection.
        if not already_synced(settled, targets):
            sync_release(settled, targets, args.dry_run)


if __name__ == "__main__":
    try:
        main()
    except HTTPError as error:
        raise SystemExit(f"GitHub request failed: HTTP {error.code} {error.reason}") from None
