"""Mirror a published Android GitHub release to R2, then advance the public update feed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
from urllib.parse import quote

import boto3
from botocore.exceptions import ClientError
import requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry

REPO = "KirkG529/LensLink-Android"
BUCKET = "lenslink-android"
ENDPOINT = "https://83954e6c76f443267658c7421803ed2c.r2.cloudflarestorage.com"
PUBLIC = "https://data.cldproxy.uno"
PREFIX = "lenslink/android"
LATEST = PREFIX + "/latest.json"
VERSION = re.compile(r"(\d{1,6})\.(\d{1,6})\.(\d{1,6})(?:-(alpha|beta|rc)\.(\d{1,6}))?")
MIME = {".apk": "application/vnd.android.package-archive", ".zip": "application/zip",
        ".exe": "application/octet-stream", ".txt": "text/plain; charset=utf-8"}


def version_key(version):
    match = VERSION.fullmatch(version)
    if not match:
        raise ValueError(f"Unexpected Android version: {version}")
    major, minor, patch, channel, number = match.groups()
    return (int(major), int(minor), int(patch), {"alpha": 0, "beta": 1, "rc": 2, None: 3}[channel], int(number or 0))


def http_client():
    http = requests.Session()
    http.mount("https://", HTTPAdapter(max_retries=Retry(total=4, backoff_factor=1,
               status_forcelist=[429, 500, 502, 503, 504], allowed_methods=["GET", "HEAD"])))
    return http


def digest_stream(chunks):
    digest = hashlib.sha256()
    for chunk in chunks:
        digest.update(chunk)
    return digest.hexdigest()


def mirror_asset(s3, http, asset, tag, directory, local, build):
    name = asset["name"]
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]*", name):
        raise ValueError("Unsupported release asset name")
    source = f"https://github.com/{REPO}/releases/download/{tag}/{quote(name)}"
    expected = asset.get("digest") or ""
    if (asset["state"] != "uploaded" or asset["browser_download_url"] != source
            or not re.fullmatch(r"sha256:[0-9a-f]{64}", expected) or asset["size"] <= 0):
        raise ValueError(f"Incomplete or unverifiable release asset: {name}")
    revision = f"/build.{build}" if build else ""
    key = f"{PREFIX}/releases/{tag}{revision}/{name}"
    if local:
        path = local / name
    else:
        path = directory / name
        with http.get(source, stream=True, timeout=(12, 120)) as response, path.open("wb") as out:
            response.raise_for_status()
            for chunk in response.iter_content(256 * 1024):
                out.write(chunk)
    with path.open("rb") as src:
        digest = digest_stream(iter(lambda: src.read(256 * 1024), b""))
        if "sha256:" + digest != expected or path.stat().st_size != asset["size"]:
            raise ValueError(f"GitHub digest or size mismatch: {name}")
        src.seek(0)
        try:
            s3.put_object(Bucket=BUCKET, Key=key, Body=src, IfNoneMatch="*",
                          ContentType=MIME.get(path.suffix, "application/octet-stream"),
                          ContentDisposition=f'attachment; filename="{name}"',
                          CacheControl="public, max-age=31536000, immutable", Metadata={"sha256": digest})
        except ClientError as error:
            if error.response["ResponseMetadata"]["HTTPStatusCode"] != 412:
                raise
    # Verify the exact bytes served by the public download domain, including on retries.
    url = f"{PUBLIC}/{key}"
    with http.get(url, stream=True, timeout=(12, 120)) as response:
        response.raise_for_status()
        if digest_stream(response.iter_content(256 * 1024)) != digest:
            raise ValueError(f"Public R2 digest mismatch: {name}")
    print(f"Verified {name}", flush=True)
    return {"name": name, "url": url, "size": asset["size"], "sha256": digest}


def release_order(manifest):
    return version_key(manifest["version"]), manifest.get("build", 0)


def promote(s3, manifest):
    body = json.dumps(manifest, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
    for _ in range(6):
        try:
            obj = s3.get_object(Bucket=BUCKET, Key=LATEST)
            with obj["Body"] as stream:
                current = json.loads(stream.read())
            if release_order(current) > release_order(manifest):
                return
            if release_order(current) == release_order(manifest):
                if current != manifest:
                    raise ValueError("This published version has different metadata")
                return
            condition = {"IfMatch": obj["ETag"]}
        except ClientError as error:
            if error.response["Error"]["Code"] not in ("NoSuchKey", "404"):
                raise
            condition = {"IfNoneMatch": "*"}
        try:
            s3.put_object(Bucket=BUCKET, Key=LATEST, Body=body, ContentType="application/json",
                          CacheControl="no-store, max-age=0", **condition)
            return
        except ClientError as error:
            if error.response["ResponseMetadata"]["HTTPStatusCode"] not in (409, 412):
                raise
    raise RuntimeError("Could not update the manifest after concurrent releases")


def prune_replaced_files(s3, live):
    # The manifest is monotonic. A simultaneous newer upload is left alone until it publishes.
    prefix = PREFIX + "/releases/android-v"
    order = release_order(live)
    stale = []
    for page in s3.get_paginator("list_objects_v2").paginate(Bucket=BUCKET, Prefix=prefix):
        for item in page.get("Contents", []):
            key = item["Key"]
            parts = key[len(prefix):].split("/")
            if len(parts) not in (2, 3) or not VERSION.fullmatch(parts[0]):
                continue
            if len(parts) == 3 and not re.fullmatch(r"build\.[1-9][0-9]{0,8}", parts[1]):
                continue
            if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]*", parts[-1]):
                continue
            build = int(parts[1][6:]) if len(parts) == 3 else 0
            if (version_key(parts[0]), build) < order:
                stale.append({"Key": key})
    for offset in range(0, len(stale), 1000):
        result = s3.delete_objects(Bucket=BUCKET, Delete={"Objects": stale[offset:offset + 1000], "Quiet": True})
        if result.get("Errors"):
            raise RuntimeError("Some superseded release files could not be removed")
    print(f"Removed {len(stale)} superseded release files", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("--assets-dir", type=Path, help="Use locally staged copies of the GitHub assets")
    args = parser.parse_args()
    if not args.tag.startswith("android-v"):
        parser.error("Expected an android-v tag")
    version = args.tag[len("android-v"):]
    version_key(version)
    http = http_client()
    response = http.get(f"https://api.github.com/repos/{REPO}/releases/tags/{args.tag}", timeout=30)
    response.raise_for_status()
    release = response.json()
    apk = f"LensLink-Android-{version}.apk"
    if release["draft"] or release["tag_name"] != args.tag or not any(a["name"] == apk for a in release["assets"]):
        raise ValueError("Expected a published release containing the versioned Android APK")
    s3 = boto3.client("s3", endpoint_url=ENDPOINT, region_name="auto",
                      aws_access_key_id=os.environ["R2_ACCESS_KEY_ID"],
                      aws_secret_access_key=os.environ["R2_SECRET_ACCESS_KEY"])
    # An amended release keeps its public version name and its new files get immutable URLs.
    marker = re.search(r"^<!-- r2-build: ([1-9][0-9]{0,8}) -->$", release.get("body") or "", re.MULTILINE)
    build = int(marker[1]) if marker else 0
    try:
        obj = s3.get_object(Bucket=BUCKET, Key=LATEST)
        with obj["Body"] as stream:
            live = json.loads(stream.read())
    except ClientError as error:
        if error.response["Error"]["Code"] not in ("NoSuchKey", "404"):
            raise
        live = None
    if live and release_order(live) > (version_key(version), build):
        print("Superseded release; skipped")
        return
    with tempfile.TemporaryDirectory() as temp:
        files = [mirror_asset(s3, http, a, args.tag, Path(temp), args.assets_dir, build)
                 for a in sorted(release["assets"], key=lambda item: item["name"])]
    manifest = {"schema": 1, "version": version, "apk": next(item for item in files if item["name"] == apk), "files": files}
    if build:
        manifest["build"] = build
    promote(s3, manifest)
    check = http.get(f"{PUBLIC}/{LATEST}", headers={"Cache-Control": "no-cache"}, timeout=30)
    check.raise_for_status()
    public = check.json()
    if public != manifest and release_order(public) <= release_order(manifest):
        raise ValueError("Public update manifest is stale or inconsistent")
    prune_replaced_files(s3, public)
    print(f"Public update feed verified: {public['version']}", flush=True)


if __name__ == "__main__":
    main()
