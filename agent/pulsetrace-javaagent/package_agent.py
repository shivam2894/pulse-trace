#!/usr/bin/env python3
"""
Repackages upstream opentelemetry-javaagent.jar with pulsetrace-otel-extension.jar
following OpenTelemetry's inst/*.classdata + inst/META-INF/services/* archive layout.
"""
import sys
import zipfile
from pathlib import Path

def main():
    upstream_jar, ext_jar, out_jar = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    out_jar.parent.mkdir(parents=True, exist_ok=True)

    services: dict[str, list[str]] = {}
    entries: dict[str, bytes] = {}

    with zipfile.ZipFile(upstream_jar, "r") as uz:
        for info in uz.infolist():
            if info.is_dir():
                continue
            data = uz.read(info.filename)
            if info.filename.startswith("inst/META-INF/services/"):
                services.setdefault(info.filename, []).extend(
                    line for line in data.decode("utf-8").splitlines() if line.strip()
                )
            else:
                entries[info.filename] = data

    with zipfile.ZipFile(ext_jar, "r") as ez:
        for info in ez.infolist():
            if info.is_dir():
                continue
            name = info.filename
            if name in ("META-INF/MANIFEST.MF",) or name.startswith("META-INF/maven/"):
                continue
            data = ez.read(name)
            if name.startswith("META-INF/services/"):
                target = "inst/" + name
                services.setdefault(target, []).extend(
                    line for line in data.decode("utf-8").splitlines() if line.strip()
                )
            elif name.endswith(".class"):
                target = "inst/" + name[:-6] + ".classdata"
                entries[target] = data
            else:
                entries["inst/" + name] = data

    for svc_path, lines in services.items():
        deduped = list(dict.fromkeys(lines))
        entries[svc_path] = ("\n".join(deduped) + "\n").encode("utf-8")

    with zipfile.ZipFile(out_jar, "w", compression=zipfile.ZIP_DEFLATED) as oz:
        for name, data in entries.items():
            oz.writestr(name, data)

    print(f"Packaged {out_jar} ({out_jar.stat().st_size} bytes)")

if __name__ == "__main__":
    main()
