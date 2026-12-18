"""Select the public GHCR tag for a fork build."""
import json
import os
import re
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET


def registry_tags(repository):
    scope = urllib.parse.urlencode({"service": "ghcr.io", "scope": f"repository:{repository}:pull"})
    with urllib.request.urlopen(f"https://ghcr.io/token?{scope}", timeout=20) as response:
        token = json.load(response)["token"]
    params = {"n": 1000}
    while True:
        url = f"https://ghcr.io/v2/{repository}/tags/list?{urllib.parse.urlencode(params)}"
        request = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"})
        with urllib.request.urlopen(request, timeout=20) as response:
            page = json.load(response)["tags"]
            yield from page
            if 'rel="next"' not in response.headers.get("Link", ""):
                return
            params["last"] = page[-1]


def next_version(base, tags):
    version = tuple(map(int, base.split(".")))
    for tag in tags:
        if re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag):
            version = max(version, tuple(map(int, tag[1:].split("."))))
    major, minor, patch = version
    return f"v{major}.{minor}.{patch + 1}"


def release_name(branch):
    name = branch.removeprefix("release/")
    if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}", name):
        raise ValueError("Use a Docker-compatible branch name after release/")
    if name == "latest" or re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", name):
        raise ValueError("Version tags and latest are reserved")
    return name


if __name__ == "__main__":
    ref = os.environ["GITHUB_REF_NAME"]
    if ref == "main":
        base = ET.parse("pom.xml").getroot().findtext("{*}version")
        tag = next_version(base, registry_tags(os.environ["GITHUB_REPOSITORY"]))
    else:
        tag = release_name(ref)
    print(f"tag={tag}")
