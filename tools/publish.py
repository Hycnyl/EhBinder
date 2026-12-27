#!/usr/bin/env python3
"""Promote a completely verified signed delivery. Does not replace existing public assets."""
import json
import os
from pathlib import Path
import subprocess
import tempfile

from release import REPO, ROOT, require, run, sha256, verify, version


def github(path, method="GET", data=None):
    cmd = ["gh", "api", "-X", method, "repos/" + REPO + "/" + path]
    if data is not None:
        cmd.extend(["--input", "-"])
    proc = subprocess.run(cmd, capture_output=True, input=json.dumps(data).encode() if data is not None else None)
    if proc.returncode:
        try:
            reason = json.loads(proc.stdout).get("message", "unknown API response")
        except (ValueError, AttributeError):
            reason = "GitHub CLI exited with code " + str(proc.returncode)
        raise RuntimeError(f"{method} {path} failed ({str(reason)[:200]})")
    return json.loads(proc.stdout)


def check_assets(record, expected):
    found = {a["name"]: a for a in record["assets"]}
    require(set(found) == set(expected), "Wrong release asset set")
    for filename, digest in expected.items():
        entry = found[filename]
        require(entry["state"] == "uploaded" and entry["digest"] == "sha256:" + digest, f"Asset mismatch: {filename}")


def publish():
    require(os.environ.get("GITHUB_REPOSITORY") == REPO and os.environ.get("GITHUB_REF") == "refs/heads/main"
            and os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch", "Only explicit main releases")
    delivery = ROOT / "delivery"
    verify(delivery)
    name, code = version()
    tag = "v" + name
    sha = os.environ["GITHUB_SHA"]
    require(github("commits/main")["sha"] == sha, "main changed since build")
    expected = {p.name: sha256(p) for p in sorted(delivery.iterdir())}
    releases = github("releases?per_page=100")
    existing = next((r for r in releases if r["tag_name"] == tag), None)
    notes = (ROOT / "releases" / (tag + ".md")).read_text()
    if existing is None:
        listing = github("git/matching-refs/tags/" + tag)
        require(not any(ref["ref"] == "refs/tags/" + tag for ref in listing), "Tag already exists")
        fields = {"tag_name": tag, "target_commitish": sha, "name": "EhBinder " + name,
                  "draft": True, "prerelease": False, "body": notes}
        existing = github("releases", "POST", fields)
    path = "releases/" + str(existing["id"])
    if existing["draft"]:
        require(existing["target_commitish"] == sha and existing["body"].replace("\r\n", "\n").strip() == notes.strip(),
                "Existing draft does not match this source")
        for asset in existing["assets"]:
            require(asset["name"] in expected and asset["digest"] == "sha256:" + expected[asset["name"]],
                    "Different draft assets already exist, nothing overwritten")
        missing = set(expected) - {a["name"] for a in existing["assets"]}
        if missing:
            run("gh", "release", "upload", tag, *[delivery / f for f in sorted(missing)], "--repo", REPO)
        check_assets(github(path), expected)
        require(github("commits/main")["sha"] == sha, "Source changed while uploading")
        github(path, "PATCH", {"draft": False, "prerelease": False, "make_latest": "true"})
    result = github("releases/tags/" + tag)
    require(not result["draft"] and not result["prerelease"] and github("commits/" + tag)["sha"] == sha,
            "The published tag does not point to the built commit")
    check_assets(result, expected)
    print("Published", result["html_url"], flush=True)
    with tempfile.TemporaryDirectory() as tmp:
        for filename, digest in expected.items():
            url = f"https://github.com/{REPO}/releases/download/{tag}/{filename}"
            out = Path(tmp, filename)
            run("curl", "--proto", "=https", "--proto-redir", "=https", "-fsSL", "--retry", "5",
                "--retry-all-errors", "--max-time", "120", "-o", out, url)
            require(sha256(out) == digest, "Public download hash mismatch: " + filename)
        verify(Path(tmp))


if __name__ == "__main__":
    publish()
