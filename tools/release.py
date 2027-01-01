import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tomllib
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

root = Path(__file__).resolve().parents[1]
props = dict(line.split("=", 1) for line in (root / "gradle.properties").read_text().splitlines() if "=" in line)
version = props["version"]
pack = json.loads((root / "VOLT/pack.json").read_text(encoding="utf-8"))
volt = root / "VOLT/dist" / f"VOLT-{pack['version']}.zip"
jars = {loader: root / loader / "build/libs" / f"LuxelWave-{loader}-{version}.jar" for loader in ("fabric", "neoforge")}
docs = root / "docs/RELEASE.md"
out = root / "build/public/LuxelWave" / version
gradle = str(root / ("gradlew.bat" if os.name == "nt" else "gradlew"))


def check_fabric(archive):
    manifest = json.loads(archive.read("fabric.mod.json"))
    if manifest["version"] != version or manifest["environment"] != "client":
        raise ValueError("Invalid Fabric metadata")
    if manifest["id"] != "pathtracer" or manifest["name"] != "LuxelWave":
        raise ValueError("Unexpected Fabric ID or display name")
    if manifest.get("license") != "MPL-2.0":
        raise ValueError("Unexpected Fabric license")
    archive.read(manifest["icon"])


def check_neoforge(archive):
    manifest = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode("utf-8"))
    mod, = manifest["mods"]
    if mod["version"] != version:
        raise ValueError("Invalid NeoForge metadata")
    if mod["modId"] != "pathtracer" or mod["displayName"] != "LuxelWave":
        raise ValueError("Unexpected NeoForge ID or display name")
    if manifest.get("license") != "MPL-2.0":
        raise ValueError("Unexpected NeoForge license")
    dependencies = {entry["modId"]: entry["type"] for entry in manifest["dependencies"]["pathtracer"]}
    if dependencies != {"neoforge": "required", "minecraft": "required", "sodium": "optional",
                        "distanthorizons": "optional"}:
        raise ValueError("Unexpected NeoForge dependencies")
    if not {config["config"] for config in manifest["mixins"]}.issubset(archive.namelist()):
        raise ValueError("Missing NeoForge mixin config")


# The only library the jars may bundle, at the path where each loader looks for it
xz = f"xz-{props['xz_version']}.jar"
libraries = {"fabric": f"META-INF/jars/{xz}", "neoforge": f"META-INF/jarjar/{xz}"}

# Files that only this loader's jar contains, and the check for its metadata
loaders = {
    "fabric": ({"fabric.mod.json", "dev/pathtracer/fabric/PathTracerFabric.class"}, check_fabric),
    "neoforge": ({"META-INF/neoforge.mods.toml", "pathtracer.neoforge.mixins.json",
                  "dev/pathtracer/neoforge/PathTracerNeoForge.class"}, check_neoforge),
}


def check(path, required, prefixes, loader=None):
    with ZipFile(path) as archive:
        names = archive.namelist()
        if archive.testzip() or len(set(names)) != len(names) or not required.issubset(names):
            raise ValueError(f"Invalid archive or missing files in {path}")
        for name in names:
            if name.endswith("/"):
                continue
            if ".." in name.split("/") or not name.startswith(prefixes) or (
                    name.endswith((".dll", ".exe", ".jar", ".so")) and name != libraries.get(loader)):
                raise ValueError(f"Unexpected release file {name}")
        license_entry = "META-INF/LICENSE" if loader else "LICENSE"
        if archive.read(license_entry) != (root / "LICENSE").read_bytes():
            raise ValueError(f"Incorrect license in {path}")
        if loader:
            loaders[loader][1](archive)
            if any(name.startswith("dev/pathtracer/mc/compat/") and "Probes" in name for name in names):
                raise ValueError("Unexpected test probes in release")
            others = set().union(*(files for other, (files, _) in loaders.items() if other != loader))
            if others.intersection(names):
                raise ValueError(f"Files of another loader in {path}")
            for mode in ("srgb", "scrgb"):
                archive.read(f"assets/pathtracer/luts/aces2-{mode}.rgba16f.gz")
        elif set(names) != required:
            raise ValueError("Unexpected VOLT contents")


def main():
    subprocess.run([sys.executable, "VOLT/build.py"], cwd=root, check=True)
    for tasks in (["build", "packCheck"], ["packCheck", f"--args={volt.as_posix()}"]):
        subprocess.run([gradle, *sys.argv[1:], *tasks], cwd=root, check=True)
    for loader, jar in jars.items():
        files = loaders[loader][0]
        check(jar, {"pathtracer.mixins.json", "pathtracer.sodium.mixins.json",
                    "META-INF/services/dev.pathtracer.mc.Platform", "META-INF/RELEASE.md",
                    "assets/pathtracer/shaders/core/trace.comp", libraries[loader], *files},
              ("META-INF/", "pathtracer.mixins.json", "pathtracer.sodium.mixins.json", "assets/pathtracer/",
               "dev/pathtracer/core/", "dev/pathtracer/mc/", f"dev/pathtracer/{loader}/", *files), loader)
    shaders = {p.relative_to(root / "VOLT").as_posix() for p in (root / "VOLT/shaders").rglob("*.glsl")}
    check(volt, {"LICENSE", "pack.json", "pack.png", pack["options_file"], *pack["entry_points"].values(), *shaders},
          ("LICENSE", "pack.json", "pack.png", "options.glsl", "shaders/"))
    install = docs.read_text(encoding="utf-8-sig")
    if any(path.name not in install for path in (*jars.values(), volt)):
        raise ValueError("Update docs/RELEASE.md before publishing")
    out.mkdir(parents=True, exist_ok=True)
    for source in (*jars.values(), volt, docs):
        shutil.copyfile(source, out / source.name)
    bundles = []
    for loader, jar in jars.items():
        bundle = out / f"LuxelWave-{loader}-{version}-MC{props['minecraft_version']}-VOLT.zip"
        with ZipFile(bundle, "w") as archive:
            for folder, source in [("mods/", jar), ("shaderpacks/", volt), ("", docs)]:
                archive.writestr(ZipInfo(folder + source.name), source.read_bytes(), compress_type=ZIP_DEFLATED)
        bundles.append(bundle)
    files = [out / source.name for source in (*jars.values(), volt, docs, *bundles)]
    hashes = [f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}\n" for file in files]
    (out / "SHA256SUMS.txt").write_text("".join(hashes), encoding="ascii", newline="\n")
    print(out)


if __name__ == "__main__":
    main()
