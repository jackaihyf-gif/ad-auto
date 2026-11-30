"""Build the local-only Android DNS library and bundle its third-party notices."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(__file__).resolve().parents[1]
module = root / "dnsengine"
output = Path(sys.argv[1]).resolve()
output.parent.mkdir(parents=True, exist_ok=True)
go = shutil.which("go")
if not go:
    raise SystemExit("Go 1.26+ is required to build the DNS component.")
env = os.environ.copy()
ndk = env.get("ANDROID_NDK_HOME") or str(Path(env["ANDROID_HOME"]) / "ndk/28.2.13676358")
if not (Path(ndk) / "source.properties").exists():
    raise SystemExit("Install Android NDK 28.2.13676358 or set ANDROID_NDK_HOME.")
env["ANDROID_NDK_HOME"] = ndk
tools = output.parent / "tools"
tools.mkdir(exist_ok=True)
env["GOBIN"] = str(tools)
env["PATH"] = str(tools) + os.pathsep + env["PATH"]

def run(*args, capture=False, overrides=None):
    return subprocess.run(args, cwd=module, env={**env, **(overrides or {})}, check=True,
                          stdout=subprocess.PIPE if capture else None, text=True, encoding="utf8")

version = run(go, "list", "-m", "-f", "{{.Version}}", "golang.org/x/mobile", capture=True).stdout.strip()
run(go, "install", "golang.org/x/mobile/cmd/gomobile@"+version, "golang.org/x/mobile/cmd/gobind@"+version)
archive = output.with_suffix(".building.aar")
run(shutil.which("gomobile",path=env["PATH"]), "bind", "-target=android", "-androidapi", "26",
    "-ldflags=-s -w -buildid=", "-o", str(archive), ".")
dependencies = run(go, "list", "-deps", "-f", "{{if .Module}}{{.Module.Dir}}{{end}}", ".",
                   capture=True, overrides={"GOOS":"android","GOARCH":"arm64","CGO_ENABLED":"0"}).stdout
licenses = [Path(run(go,"env","GOROOT",capture=True).stdout.strip())]
licenses.extend(sorted({Path(p) for p in dependencies.splitlines() if p.strip() and Path(p).resolve()!=module}))
mobile_info = json.loads(run(go,"list","-m","-json","golang.org/x/mobile",capture=True).stdout)
licenses.append(Path(mobile_info["Dir"]))
with ZipFile(archive,"a",compression=ZIP_DEFLATED) as z:
    for i, directory in enumerate(dict.fromkeys(licenses)):
        for name in ("LICENSE", "LICENSE.txt", "NOTICE", "COPYING"):
            source = directory / name
            if source.is_file():
                z.write(source,f"assets/dns-licenses/{i}-{directory.name.split('@')[0]}-{name}.txt")
archive.replace(output)
