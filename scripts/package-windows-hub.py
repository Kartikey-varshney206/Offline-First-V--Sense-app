"""Package the Windows Hub and Guardian mailbox from reviewed source and the built dashboard."""

import argparse
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parents[1]
FILES = (
    "hub/BUNDLE.md",
    "android/README.md",
    "docs/DEPLOYMENT.md",
    "docs/guardian-pilot.md",
    "docs/model-assets.md",
    "docs/evidence/prototype-import.sha256",
    "hub/README.md",
    "hub/API_CONTRACT.md",
    "hub/start-hub.ps1",
    "hub/requirements.txt",
    "hub/requirements-windows.lock",
    "hub/radio/README.md",
    "hub/radio/mesh_bluetooth.py",
    "hub/radio/requirements-windows.txt",
    "backend/README.md",
    "backend/mailbox_schema.sql",
    "backend/requirements-postgres.txt",
    "android/app/src/main/assets/yolov8n.tflite",
    "android/app/src/main/assets/wake/manifest.json",
)


def bundle_files(dashboard):
    if not (dashboard / "index.html").is_file() or not any((dashboard / "assets").glob("*.js")):
        raise SystemExit("Build the Hub dashboard before packaging.")
    yield from (ROOT / path for path in FILES)
    yield from (ROOT / "hub").glob("*.py")
    yield from (ROOT / "backend").glob("*.py")
    yield from (ROOT / "android/app/src/main/assets/third-party").glob("*")
    if (ROOT / "LICENSE").is_file():
        yield ROOT / "LICENSE"
    if (ROOT / "THIRD_PARTY_NOTICES.md").is_file():
        yield ROOT / "THIRD_PARTY_NOTICES.md"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--dashboard-dir", type=Path, default=ROOT / "hub/dashboard/dist")
    args = parser.parse_args()
    dashboard = args.dashboard_dir.resolve()
    files = sorted(bundle_files(dashboard))
    for source in files:
        if not source.is_file() or not source.resolve().is_relative_to(ROOT):
            raise SystemExit(f"Invalid bundle input: {source}")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(args.output, "x", compression=ZIP_DEFLATED) as archive:
        for source in files:
            relative = source.relative_to(ROOT).as_posix()
            archive.write(source, "README.md" if relative == "hub/BUNDLE.md" else relative)
        for source in sorted(path for path in dashboard.rglob("*") if path.is_file()):
            if source.is_symlink() or not source.resolve().is_relative_to(dashboard):
                raise SystemExit(f"Invalid dashboard asset: {source}")
            archive.write(source, f"hub/dashboard/dist/{source.relative_to(dashboard).as_posix()}")
    print(f"Created {args.output}")


if __name__ == "__main__":
    main()
