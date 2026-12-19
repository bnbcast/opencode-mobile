"""Fetches the on-phone server assets into app/src/main/assets/standalone.

- proot and its libs: Termux packages (Android/bionic builds)
- rootfs.tar.gz: Ubuntu base (arm64)
- opencode: the linux-arm64 CLI artifact from bnbcast/opencode (needs GH_TOKEN)

The APK carries them; StandaloneServerService unpacks and runs them. The
directory is gitignored: run this before building the selfhost-legacy APK.
"""

import hashlib
import io
import lzma
import os
import tarfile
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "standalone")

TERMUX = "https://packages.termux.dev/apt/termux-main/pool/main"
# Output name -> (deb URL, the file's name prefix inside it). proot needs the
# sonames, and the debs carry versioned file names.
DEBS = {
    "proot": (f"{TERMUX}/p/proot/proot_5.1.107.105_aarch64.deb", "proot"),
    "libtalloc.so.2": (f"{TERMUX}/libt/libtalloc/libtalloc_2.5.0_aarch64.deb", "libtalloc.so."),
    "libandroid-shmem.so": (f"{TERMUX}/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb", "libandroid-shmem.so"),
}
UBUNTU = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
# The linux-arm64 CLI, published as a release asset (public: no token needed).
OPENCODE_CLI = "https://github.com/bnbcast/opencode/releases/download/selfhost-v0.1.0/cli-linux-arm64.zip"


class StripAuthOnRedirect(urllib.request.HTTPRedirectHandler):
    """Artifact downloads redirect to a pre-signed storage URL that rejects a bearer token."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new is not None and not newurl.startswith("https://api.github.com"):
            new.remove_header("Authorization")
        return new


opener = urllib.request.build_opener(StripAuthOnRedirect)


def download(url, token=None):
    request = urllib.request.Request(url, headers={"User-Agent": "opencode-selfhost"})
    if token and "api.github.com" in url:
        request.add_header("Authorization", "Bearer " + token)
        request.add_header("Accept", "application/vnd.github+json")
    with opener.open(request) as response:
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


def opencode_cli():
    with zipfile.ZipFile(io.BytesIO(download(OPENCODE_CLI))) as zipped:
        for name in zipped.namelist():
            if os.path.basename(name) == "opencode":
                return zipped.read(name)
    raise SystemExit("The CLI archive has no opencode binary")


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, (url, prefix) in DEBS.items():
        files = deb_files(download(url))
        matched = [data for base, data in files.items() if base == prefix or base.startswith(prefix)]
        if not matched:
            raise SystemExit(f"{prefix} not in {url}: {sorted(files)}")
        write(name, matched[0])
    write("rootfs.tar.gz", download(UBUNTU))
    write("opencode", opencode_cli())


if __name__ == "__main__":
    main()
