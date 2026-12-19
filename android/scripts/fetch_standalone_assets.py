"""Fetches the on-phone server assets into app/src/main/assets/standalone.

- proot and its libs: Termux packages (Android/bionic builds)
- rootfs.tar.gz: Ubuntu base (arm64)
- opencode: the linux-arm64 CLI artifact from bnbcast/opencode (needs GH_TOKEN)

The APK carries them; StandaloneServerService unpacks and runs them. The
directory is gitignored: run this before building the selfhost-legacy APK.
"""

import hashlib
import io
import json
import lzma
import os
import tarfile
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "standalone")

TERMUX = "https://packages.termux.dev/apt/termux-main/pool/main"
DEBS = {
    "proot": f"{TERMUX}/p/proot/proot_5.1.107.105_aarch64.deb",
    "libtalloc.so.2": f"{TERMUX}/libt/libtalloc/libtalloc_2.5.0_aarch64.deb",
    "libandroid-shmem.so": f"{TERMUX}/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
}
UBUNTU = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
OPENCODE_REPO = "bnbcast/opencode"
OPENCODE_ARTIFACT = "cli-linux-arm64"


def download(url, token=None):
    request = urllib.request.Request(url, headers={"User-Agent": "opencode-selfhost"})
    if token and "api.github.com" in url:
        request.add_header("Authorization", "Bearer " + token)
        request.add_header("Accept", "application/vnd.github+json")
    with urllib.request.urlopen(request) as response:
        return response.read()


def write(name, data):
    with open(os.path.join(OUT, name), "wb") as file:
        file.write(data)
    print(f"{name}: {len(data)} bytes sha256={hashlib.sha256(data).hexdigest()}")


def deb_members(data):
    assert data[:8] == b"!<arch>\n", "not a deb"
    index = 8
    while index < len(data):
        header = data[index : index + 60]
        name = header[:16].decode().strip().strip("/").strip()
        size = int(header[48:58].decode().strip())
        body = data[index + 60 : index + 60 + size]
        if name.startswith("data.tar"):
            if name.endswith(".xz"):
                body = lzma.decompress(body)
            yield body
        index += 60 + size + (size % 2)


def deb_files(data):
    files = {}
    for tar_data in deb_members(data):
        with tarfile.open(fileobj=io.BytesIO(tar_data)) as tar:
            for member in tar.getmembers():
                if member.isfile():
                    files[os.path.basename(member.name)] = tar.extractfile(member).read()
    return files


def github_artifact(token):
    request = urllib.request.Request(
        f"https://api.github.com/repos/{OPENCODE_REPO}/actions/artifacts?per_page=100",
        headers={"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json", "User-Agent": "opencode-selfhost"},
    )
    with urllib.request.urlopen(request) as response:
        artifacts = json.loads(response.read())["artifacts"]
    matching = [a for a in artifacts if a["name"] == OPENCODE_ARTIFACT and not a["expired"]]
    if not matching:
        raise SystemExit(f"No unexpired {OPENCODE_ARTIFACT} artifact in {OPENCODE_REPO}")
    newest = max(matching, key=lambda a: a["created_at"])
    print(f"opencode artifact: id={newest['id']} created={newest['created_at']}")
    archive = download(newest["archive_download_url"], token)
    with zipfile.ZipFile(io.BytesIO(archive)) as zipped:
        for name in zipped.namelist():
            if os.path.basename(name) == "opencode":
                return zipped.read(name)
    raise SystemExit("The artifact has no opencode binary")


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, url in DEBS.items():
        files = deb_files(download(url))
        if name not in files:
            raise SystemExit(f"{name} not in {url}: {sorted(files)}")
        write(name, files[name])
    write("rootfs.tar.gz", download(UBUNTU))
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token:
        raise SystemExit("GH_TOKEN is needed for the opencode linux-arm64 artifact")
    write("opencode", github_artifact(token))


if __name__ == "__main__":
    main()
