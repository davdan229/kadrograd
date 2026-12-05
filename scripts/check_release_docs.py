"""Verify that the public guides reference the release being published."""

import json
import re
from pathlib import Path
from urllib.parse import unquote, urlsplit


ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = "https://github.com/davdan229/kadrograd"
INSTALL_URL = "https://raw.githubusercontent.com/davdan229/kadrograd/main/repo.json"
GUIDES = (
    "README.md",
    "README.en.md",
    "client/README.md",
    "client/README.en.md",
    "docs/architecture.md",
    "docs/architecture.en.md",
)


def main():
    client = json.loads((ROOT / "client/upstream.json").read_text(encoding="utf-8"))
    gradle = (ROOT / "Kadrograd/build.gradle.kts").read_text(encoding="utf-8")
    release_version = re.search(r'val releaseVersion = "([^"]+)"', gradle)
    if release_version is None:
        raise SystemExit("The extension release version is missing")

    client_version = client["versionName"]
    extension_version = release_version[1]
    client_tag = f"client-v{client_version}"
    client_release = f"{REPOSITORY}/releases/tag/{client_tag}"
    extension_release = f"{REPOSITORY}/releases/tag/v{extension_version}"
    apk = f"{REPOSITORY}/releases/download/{client_tag}/CloudStream-Kadrograd-{client_version}.apk"
    errors = []

    for guide in GUIDES:
        path = ROOT / guide
        text = path.read_text(encoding="utf-8")
        translation = path.name.replace(".en.", ".") if ".en." in path.name else f"{path.stem}.en.md"
        required = {f"]({translation})"}
        if path.parent == ROOT:
            required.update((client_release, extension_release, apk))
            if not re.search(r"```text[ \t]*\n[ \t]*" + re.escape(INSTALL_URL) + r"[ \t]*\n[ \t]*```", text):
                errors.append(f"{guide}: put the repository URL in a copyable text block")
        if path.parent == ROOT / "client":
            required.update((client_release, extension_version, client["upstreamVersion"], client["revision"]))
        for value in required:
            if value not in text:
                errors.append(f"{guide}: missing {value}")

        for link in re.findall(r"\[[^\]\n]+\]\(([^)\s]+)\)", text):
            address = urlsplit(link)
            if path.parent == ROOT and address.hostname == "cs.repo":
                errors.append(f"{guide}: replace the browser-only cs.repo link with the repository URL")
            if not address.scheme and address.path and not (path.parent / unquote(address.path)).exists():
                errors.append(f"{guide}: missing link target {link}")
            if link.startswith(f"{REPOSITORY}/releases/") and link not in {client_release, extension_release, apk}:
                errors.append(f"{guide}: outdated release link {link}")

    if errors:
        raise SystemExit("\n".join(sorted(errors)))
    print(f"Release guides match Kadrograd {extension_version} and CloudStream {client_version}")


if __name__ == "__main__":
    main()
