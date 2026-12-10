#!/usr/bin/env python3
"""
Reproducible build script for SpireAdvisorCompanion runtime assets.
Downloads official Termux ARM64 packages (python, python-numpy, python-torch),
pure-Python PyTorch runtime dependencies from PyPI, and server/vocab files
from YuuLuo/spire-advisor, then packages them into:
  - app/src/main/assets/py_runtime.tgz
  - app/src/main/assets/spire_advisor.tgz
"""

import gzip
import io
import json
import os
import shutil
import subprocess
import tarfile
import urllib.request
import zipfile

TERMUX_BASE = "https://packages.termux.dev/apt/termux-main/"
SPIRE_ADVISOR_REPO = "https://github.com/YuuLuo/spire-advisor.git"

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
ASSETS_DIR = os.path.join(ROOT, "app", "src", "main", "assets")
WORK_DIR = os.path.join(ROOT, ".runtime_build")


def fetch_termux_packages():
    url = TERMUX_BASE + "dists/stable/main/binary-aarch64/Packages.gz"
    req = urllib.request.Request(url, headers={"User-Agent": "curl/8.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        raw = gzip.decompress(resp.read()).decode("utf-8", errors="ignore")

    pkgs = {}
    for block in raw.strip().split("\n\n"):
        info = {}
        for line in block.split("\n"):
            if ":" in line and not line.startswith(" "):
                k, v = line.split(":", 1)
                info[k.strip()] = v.strip()
        if "Package" in info:
            pkgs[info["Package"]] = info
    return pkgs


def build_python_runtime():
    print("[1/4] Resolving Termux ARM64 packages (python, python-numpy, python-torch)...")
    pkgs = fetch_termux_packages()
    needed = set()
    queue = ["python", "python-numpy", "python-torch"]
    skip = {"python-pip", "python-ensurepip-wheels"}

    while queue:
        p = queue.pop(0)
        if p in needed or p in skip or p not in pkgs:
            continue
        needed.add(p)
        for d in pkgs[p].get("Depends", "").split(","):
            d = d.strip().split(" ")[0].split("|")[0].strip()
            if d and d not in needed:
                queue.append(d)

    deb_dir = os.path.join(WORK_DIR, "debs")
    raw_dir = os.path.join(WORK_DIR, "raw")
    os.makedirs(deb_dir, exist_ok=True)
    if os.path.exists(raw_dir):
        shutil.rmtree(raw_dir)
    os.makedirs(raw_dir, exist_ok=True)

    for p in sorted(needed):
        fn = pkgs[p]["Filename"]
        local_deb = os.path.join(deb_dir, os.path.basename(fn))
        if not os.path.exists(local_deb):
            print(f"  Downloading {p}...")
            urllib.request.urlretrieve(TERMUX_BASE + fn, local_deb)
        subprocess.run(["dpkg-deb", "-x", local_deb, raw_dir], check=True)

    usr = os.path.join(raw_dir, "data", "data", "com.termux", "files", "usr")
    clean_dir = os.path.join(WORK_DIR, "py_clean")
    if os.path.exists(clean_dir):
        shutil.rmtree(clean_dir)
    shutil.copytree(usr, clean_dir, symlinks=True)

    # Detect python3.x site-packages directory dynamically
    lib_dir = os.path.join(clean_dir, "lib")
    py_ver_dir = next(
        d for d in os.listdir(lib_dir) if d.startswith("python3.") and os.path.isdir(os.path.join(lib_dir, d))
    )
    sp_dir = os.path.join(lib_dir, py_ver_dir, "site-packages")

    print(f"[2/4] Installing pure-Python PyTorch runtime deps into {py_ver_dir}/site-packages...")
    pure_deps = [
        "typing-extensions",
        "filelock",
        "fsspec",
        "jinja2",
        "networkx",
        "sympy",
        "mpmath",
        "packaging",
        "setuptools",
    ]
    for pkg in pure_deps:
        with urllib.request.urlopen(f"https://pypi.org/pypi/{pkg}/json", timeout=20) as resp:
            data = json.loads(resp.read().decode())
        whl_url = next(
            (f["url"] for f in data["urls"] if f["filename"].endswith("-none-any.whl")),
            None,
        )
        if whl_url:
            print(f"  Installing {pkg}...")
            with urllib.request.urlopen(whl_url, timeout=30) as wresp:
                with zipfile.ZipFile(io.BytesIO(wresp.read())) as zf:
                    zf.extractall(sp_dir)

    # Install pure-python markupsafe from sdist
    with urllib.request.urlopen("https://pypi.org/pypi/markupsafe/json", timeout=20) as resp:
        data = json.loads(resp.read().decode())
    for f in data["urls"]:
        if f["packagetype"] == "sdist":
            with urllib.request.urlopen(f["url"], timeout=30) as tresp:
                with tarfile.open(fileobj=io.BytesIO(tresp.read()), mode="r:gz") as tf:
                    for m in tf.getmembers():
                        if "/src/markupsafe/" in m.name and m.name.endswith(".py"):
                            rel = m.name.split("/src/", 1)[1]
                            dest = os.path.join(sp_dir, rel)
                            os.makedirs(os.path.dirname(dest), exist_ok=True)
                            with open(dest, "wb") as out:
                                out.write(tf.extractfile(m).read())
            print("  Installing markupsafe (pure-python)...")
            break

    print("[3/4] Stripping headers/tests/caches and packing py_runtime.tgz...")
    for rel in [
        "include",
        "share/doc",
        "share/man",
        "share/info",
        "share/terminfo",
        "share/tabset",
        "lib/pkgconfig",
        "lib/cmake",
        f"lib/{py_ver_dir}/test",
        f"lib/{py_ver_dir}/idlelib",
        f"lib/{py_ver_dir}/tkinter",
        f"lib/{py_ver_dir}/turtledemo",
        f"lib/{py_ver_dir}/ensurepip",
        f"lib/{py_ver_dir}/pydoc_data",
        f"lib/{py_ver_dir}/site-packages/torch/include",
        f"lib/{py_ver_dir}/site-packages/torch/test",
        f"lib/{py_ver_dir}/site-packages/torch/share",
        f"lib/{py_ver_dir}/site-packages/numpy/tests",
        f"lib/{py_ver_dir}/site-packages/numpy/_core/tests",
    ]:
        p = os.path.join(clean_dir, rel)
        if os.path.exists(p):
            shutil.rmtree(p)

    for root, dirs, files in os.walk(clean_dir, topdown=True):
        for d in list(dirs):
            if d == "__pycache__":
                shutil.rmtree(os.path.join(root, d))
                dirs.remove(d)
        for f in files:
            if f.endswith((".a", ".pyc", ".pyi")):
                os.remove(os.path.join(root, f))

    bin_dir = os.path.join(clean_dir, "bin")
    for f in os.listdir(bin_dir):
        if not f.startswith("python"):
            fp = os.path.join(bin_dir, f)
            if os.path.isdir(fp) and not os.path.islink(fp):
                shutil.rmtree(fp)
            else:
                os.remove(fp)

    # Avoid shadowing /system/lib64/liblzma.so (needed by Android's libunwindstack.so for Xzs_Construct)
    unversioned_lzma = os.path.join(clean_dir, "lib", "liblzma.so")
    if os.path.lexists(unversioned_lzma):
        os.remove(unversioned_lzma)

    py_tgz = os.environ.get("PY_RUNTIME_OUT") or os.path.join(ASSETS_DIR, "py_runtime.tgz")
    os.makedirs(os.path.dirname(os.path.abspath(py_tgz)), exist_ok=True)
    subprocess.run(["tar", "-czf", py_tgz, "-C", clean_dir, "."], check=True)
    print(f"  Built {py_tgz} ({os.path.getsize(py_tgz) / 1024 / 1024:.1f} MB)")


def build_spire_advisor_assets():
    print("[4/4] Fetching server & vocab from YuuLuo/spire-advisor...")
    os.makedirs(ASSETS_DIR, exist_ok=True)
    adv_dir = os.path.join(WORK_DIR, "spire-advisor")
    if os.path.exists(adv_dir):
        shutil.rmtree(adv_dir)
    subprocess.run(["git", "clone", "--depth", "1", SPIRE_ADVISOR_REPO, adv_dir], check=True)
    adv_tgz = os.path.join(ASSETS_DIR, "spire_advisor.tgz")
    subprocess.run(["tar", "-czf", adv_tgz, "-C", adv_dir, "server", "vocab"], check=True)
    print(f"  Built {adv_tgz} ({os.path.getsize(adv_tgz) / 1024 / 1024:.1f} MB)")


if __name__ == "__main__":
    os.makedirs(WORK_DIR, exist_ok=True)
    build_python_runtime()
    print("Python runtime asset built cleanly!")
