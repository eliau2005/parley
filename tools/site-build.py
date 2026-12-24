#!/usr/bin/env python3
"""Copies site/ and writes what GitHub knows into the pages: the newest version, its download and the number of stars.

    tools/site-build.py OUT                   asks GitHub (GH_TOKEN is used when set)
    tools/site-build.py OUT --state release   uses a sample answer: release, soon (no release yet) or failure
    tools/site-build.py --self-test

The pages have no scripts, so this runs when they are deployed. A page holds its own words for every state:

    <!-- download -->
    shown when GitHub did not answer, and when the page is opened without building it
    <!-- when release: markup with {version}, {size} and {url} -->
    <!-- when soon: markup -->
    <!-- /download -->

    <!-- steps --> works like download: how to install, which says nothing before there is a release <!-- /steps -->

    <!-- stars --><!-- when known: markup with {stars} --><!-- /stars -->

GitHub not answering is never a reason to fail: the pages then link to the list of releases.
"""
import argparse
import html
import json
import os
import re
import shutil
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO = "eliau2005/parley"
SITE = Path(__file__).resolve().parent.parent / "site"
SAMPLE_RELEASE = {
    "tag_name": "v1.2.3", "draft": False, "prerelease": False,
    "assets": [
        {"name": "mapping.txt", "size": 9, "browser_download_url": f"https://github.com/{REPO}/releases/download/v1.2.3/mapping.txt"},
        {"name": "parley-1.2.3.apk", "size": 21_400_000,
         "browser_download_url": f"https://github.com/{REPO}/releases/download/v1.2.3/parley-1.2.3.apk"},
        {"name": "parley-1.2.3.apk.sha256", "size": 83,
         "browser_download_url": f"https://github.com/{REPO}/releases/download/v1.2.3/parley-1.2.3.apk.sha256"},
    ],
}
# (status, answer) for the repository and for its newest release; status 0 is no answer at all
SAMPLES = {
    "release": ((200, {"stargazers_count": 1284}), (200, SAMPLE_RELEASE)),
    "soon": ((200, {"stargazers_count": 0}), (404, None)),
    "failure": ((0, None), (0, None)),
}


def ask(path):
    """The status and answer of GitHub's API. Tries again when the trouble may pass."""
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "parley-site"}
    if os.environ.get("GH_TOKEN"):
        headers["Authorization"] = "Bearer " + os.environ["GH_TOKEN"]
    status = 0
    for wait in (0, 3, 10):
        time.sleep(wait)
        try:
            with urllib.request.urlopen(urllib.request.Request(f"https://api.github.com/{path}", headers=headers), timeout=20) as r:
                return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            status = e.code
            if status == 404:
                break
        except (OSError, ValueError):
            status = 0
    return status, None


def download(repository, release):
    """The state of the download and the values its markup may use."""
    status, answer = release
    # 404 means "no release" only if the repository itself can be seen.
    if status == 404 and repository[0] == 200:
        return "soon", {}
    try:
        version = re.fullmatch(r"v(\d+\.\d+\.\d+)", answer["tag_name"])[1]
        apk, = [a for a in answer["assets"] if a["name"].endswith(".apk")]
        url, size = apk["browser_download_url"], int(apk["size"])
        if answer["draft"] or answer["prerelease"] or size <= 0 or not url.startswith(f"https://github.com/{REPO}/releases/download/"):
            raise ValueError
    except (KeyError, TypeError, ValueError):
        return None, {}
    megabytes = size / 1_000_000
    return "release", {"version": version, "url": url, "size": f"{megabytes:.0f} MB" if megabytes >= 10 else f"{megabytes:.1f} MB"}


def stars(repository):
    """Nothing is said about zero stars."""
    count = (repository[1] or {}).get("stargazers_count")
    if not isinstance(count, int) or count < 1:
        return None, {}
    return "known", {"stars": str(count) if count < 1000 else f"{count // 100 / 10:.1f}".removesuffix(".0") + "k"}


def fill(page, block, state, values):
    """Keeps the markup of one state in every such block of the page."""
    def one(match):
        inside = match[1]
        states = dict(re.findall(r"<!-- when (\w+):(.*?)-->", inside, re.S))
        if state not in states:
            return re.sub(r"\s*<!-- when \w+:.*?-->", "", inside, flags=re.S).strip()
        text = states[state].strip()
        for name, value in values.items():
            text = text.replace("{" + name + "}", html.escape(value))
        return text
    return re.sub(rf"<!-- {block} -->(.*?)<!-- /{block} -->", one, page, flags=re.S)


def build(out, repository, release):
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(SITE, out)
    found = download(repository, release)
    states = {"download": found, "steps": found, "stars": stars(repository)}
    for path in out.rglob("*.html"):
        page = path.read_text(encoding="utf-8")
        for block, (state, values) in states.items():
            page = fill(page, block, state, values)
        left = re.search(r"<!-- (when |/?download|/?steps|/?stars)|\{(version|size|url|stars)\}", page)
        if left:
            sys.exit(f"{path}: not filled in: {left[0]}")
        path.write_text(page, encoding="utf-8")
    return {block: state for block, (state, _) in states.items()}


def self_test():
    ok = SAMPLES["release"][0]
    assert download(ok, (200, SAMPLE_RELEASE)) == ("release", {
        "version": "1.2.3", "size": "21 MB", "url": f"https://github.com/{REPO}/releases/download/v1.2.3/parley-1.2.3.apk"})
    for broken in ({}, {**SAMPLE_RELEASE, "assets": []}, {**SAMPLE_RELEASE, "tag_name": "nightly"}, {**SAMPLE_RELEASE, "draft": True},
                   {**SAMPLE_RELEASE, "assets": [{"name": "x.apk", "size": 5, "browser_download_url": "https://example.com/x.apk"}]}):
        assert download(ok, (200, broken)) == (None, {}), broken
    assert download((0, None), (404, None)) == (None, {})
    assert download((404, None), (404, None)) == (None, {})
    assert download(ok, (503, None)) == (None, {})
    for count, text in ((1, "1"), (999, "999"), (1000, "1k"), (1284, "1.2k"), (1999, "1.9k")):
        assert stars((200, {"stargazers_count": count})) == ("known", {"stars": text})
    assert stars((200, {"stargazers_count": 0})) == (None, {})
    apk, releases = "/releases/download/v1.2.3/parley-1.2.3.apk", f"https://github.com/{REPO}/releases\""
    with tempfile.TemporaryDirectory() as folder:
        for state, sample in SAMPLES.items():
            out = Path(folder) / state
            build(out, *sample)
            for home in ("index.html", "he/index.html"):
                page = (out / home).read_text(encoding="utf-8")
                assert page.count(apk) == (2 if state == "release" else 0), (state, home)
                assert page.count(releases) == (2 if state == "failure" else 0), (state, home)
                assert ("<ol" in page) == (state != "soon"), (state, home)
                assert ("1.2k" in page) == (state == "release"), (state, home)
    print("ok")


def main():
    parser = argparse.ArgumentParser(description="Builds the website.")
    parser.add_argument("out", nargs="?", type=Path)
    parser.add_argument("--state", choices=SAMPLES)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    if not args.out:
        parser.error("where to?")
    if args.out.resolve() == SITE or SITE.is_relative_to(args.out.resolve()):
        parser.error("the output replaces that folder")
    answers = SAMPLES[args.state] if args.state else (ask(f"repos/{REPO}"), ask(f"repos/{REPO}/releases/latest"))
    done = build(args.out, *answers)
    print(f"GitHub answered {answers[0][0]} and {answers[1][0]}. Download: {done['download'] or 'link to the releases'}. "
          f"Stars: {done['stars'] or 'not shown'}.")


if __name__ == "__main__":
    main()
