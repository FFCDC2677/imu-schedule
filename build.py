#!/usr/bin/env python3
"""
Standalone zero-Gradle Android APK builder for IMU Schedule.
Uses Android SDK tools (aapt2, javac, d8 --release, zipalign, apksigner).
"""

import glob
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
BUILD_DIR = ROOT / "build"
OUT_APK_NAME = os.environ.get("APK_OUTPUT_NAME", "内大课表_v4.29.1_优化加固版.apk")


def run(cmd, **kwargs):
    print("+", " ".join(str(x) for x in cmd), flush=True)
    subprocess.run([str(x) for x in cmd], check=True, **kwargs)


def find_sdk_root() -> Path:
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env)
        if val and Path(val).is_dir():
            return Path(val)
    for cand in ("/usr/local/lib/android/sdk", str(Path.home() / "Android/Sdk")):
        if Path(cand).is_dir():
            return Path(cand)
    raise RuntimeError("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.")


def parse_ver(name: str):
    parts = []
    for tok in name.replace("android-", "").split("."):
        try:
            parts.append(int(tok))
        except ValueError:
            parts.append(0)
    return tuple(parts)


def find_build_tools(sdk: Path) -> Path:
    bt_dir = sdk / "build-tools"
    if not bt_dir.is_dir():
        raise RuntimeError(f"build-tools directory not found under {sdk}")
    candidates = [p for p in bt_dir.iterdir() if p.is_dir() and ((p / "aapt2").exists() or (p / "aapt2.exe").exists())]
    if not candidates:
        raise RuntimeError(f"No valid build-tools found under {bt_dir}")
    bt34 = [p for p in candidates if p.name.startswith("34.")]
    if bt34:
        bt34.sort(key=lambda p: parse_ver(p.name), reverse=True)
        return bt34[0]
    candidates.sort(key=lambda p: parse_ver(p.name), reverse=True)
    return candidates[0]


def find_android_jar(sdk: Path) -> Path:
    plat_dir = sdk / "platforms"
    preferred = plat_dir / "android-34" / "android.jar"
    if preferred.is_file():
        return preferred
    jars = sorted(plat_dir.glob("android-*/android.jar"), key=lambda p: parse_ver(p.parent.name), reverse=True)
    if not jars:
        raise RuntimeError(f"No android.jar found under {plat_dir}")
    return jars[0]


def tool_path(bt: Path, name: str) -> Path:
    for suffix in ("", ".exe", ".bat"):
        p = bt / (name + suffix)
        if p.is_file():
            return p
    raise RuntimeError(f"Tool {name} not found in {bt}")


def ensure_keystore() -> tuple[Path, str, str, str]:
    ks_env = os.environ.get("KEYSTORE_PATH", "").strip()
    alias = os.environ.get("KEY_ALIAS", "imuschedule").strip() or "imuschedule"
    ks_pass = os.environ.get("KEYSTORE_PASS", "imu_schedule_local_key").strip() or "imu_schedule_local_key"
    key_pass = os.environ.get("KEY_PASS", ks_pass).strip() or ks_pass

    if ks_env and Path(ks_env).is_file():
        return Path(ks_env), alias, ks_pass, key_pass

    ks_path = BUILD_DIR / "ephemeral_release.jks"
    if ks_path.exists():
        ks_path.unlink()
    run([
        "keytool", "-genkeypair", "-v",
        "-keystore", ks_path,
        "-storetype", "PKCS12",
        "-alias", alias,
        "-keyalg", "RSA",
        "-keysize", "2048",
        "-validity", "10000",
        "-storepass", ks_pass,
        "-keypass", key_pass,
        "-dname", "CN=IMU Schedule, OU=Student, O=IMU, L=Hohhot, ST=InnerMongolia, C=CN",
    ])
    return ks_path, alias, ks_pass, key_pass


def main():
    sdk = find_sdk_root()
    bt = find_build_tools(sdk)
    android_jar = find_android_jar(sdk)
    print(f"Using SDK={sdk}, build-tools={bt.name}, platform={android_jar.parent.name}", flush=True)

    if BUILD_DIR.exists():
        shutil.rmtree(BUILD_DIR)
    gen_dir = BUILD_DIR / "gen"
    cls_dir = BUILD_DIR / "classes"
    dex_dir = BUILD_DIR / "dex"
    for d in (gen_dir, cls_dir, dex_dir):
        d.mkdir(parents=True, exist_ok=True)

    aapt2 = tool_path(bt, "aapt2")
    d8 = tool_path(bt, "d8")
    zipalign = tool_path(bt, "zipalign")
    apksigner = tool_path(bt, "apksigner")

    # 1. Compile Android resources
    res_zip = BUILD_DIR / "compiled_res.zip"
    run([aapt2, "compile", "--dir", ROOT / "res", "-o", res_zip])

    # 2. Link resources, manifest, and assets into base APK + generate R.java
    base_apk = BUILD_DIR / "base.apk"
    run([
        aapt2, "link",
        "-o", base_apk,
        "-I", android_jar,
        "--manifest", ROOT / "AndroidManifest.xml",
        "-A", ROOT / "assets",
        "--java", gen_dir,
        "--min-sdk-version", "24",
        "--target-sdk-version", "34",
        "--auto-add-overlay",
        res_zip,
    ])

    # 3. Compile Java sources (Java 8 bytecode target)
    java_files = sorted(glob.glob(str(gen_dir / "**" / "*.java"), recursive=True))
    java_files += sorted(glob.glob(str(ROOT / "src" / "**" / "*.java"), recursive=True))
    if not java_files:
        raise RuntimeError("No Java source files found.")
    run([
        "javac",
        "-source", "8",
        "-target", "8",
        "-encoding", "UTF-8",
        "-Xlint:unchecked",
        "-classpath", android_jar,
        "-d", cls_dir,
        *java_files,
    ])

    # 4. Compile classes to DEX in release mode (strips debug symbols)
    class_files = sorted(glob.glob(str(cls_dir / "**" / "*.class"), recursive=True))
    run([
        d8,
        "--release",
        "--min-api", "24",
        "--lib", android_jar,
        "--output", dex_dir,
        *class_files,
    ])
    dex_file = dex_dir / "classes.dex"
    if not dex_file.is_file():
        raise RuntimeError("d8 did not produce classes.dex")

    # 5. Merge classes.dex into APK preserving resources.arsc ZIP_STORED alignment
    unaligned_apk = BUILD_DIR / "unaligned.apk"
    shutil.copy2(base_apk, unaligned_apk)
    with zipfile.ZipFile(unaligned_apk, "a", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(dex_file, "classes.dex")

    # 6. Align APK on 4-byte boundaries (required for Android 11+ resources.arsc)
    aligned_apk = BUILD_DIR / "aligned.apk"
    run([zipalign, "-p", "-f", "4", unaligned_apk, aligned_apk])

    # 7. Sign APK (V1 + V2 + V3) and verify
    ks_path, alias, ks_pass, key_pass = ensure_keystore()
    out_apk = BUILD_DIR / OUT_APK_NAME
    run([
        apksigner, "sign",
        "--ks", ks_path,
        "--ks-key-alias", alias,
        "--ks-pass", f"pass:{ks_pass}",
        "--key-pass", f"pass:{key_pass}",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--out", out_apk,
        aligned_apk,
    ])
    run([apksigner, "verify", "--verbose", "--print-certs", out_apk])
    print(f"SUCCESS: Built {out_apk} ({out_apk.stat().st_size} bytes)", flush=True)


if __name__ == "__main__":
    main()
