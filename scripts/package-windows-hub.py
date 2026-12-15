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
)


def bundle_files():
    dashboard = ROOT / "hub/dashboard/dist"
    if not (dashboard / "index.html").is_file() or not any((dashboard / "assets").glob("*.js")):
        raise SystemExit("Build the Hub dashboard before packaging.")
    yield from (ROOT / path for path in FILES)
    yield from (ROOT / "hub").glob("*.py")
    yield from (ROOT / "backend").glob("*.py")
    yield from (ROOT / "android/app/src/main/assets/third-party").glob("*")
    yield from (path for path in dashboard.rglob("*") if path.is_file())
    if (ROOT / "LICENSE").is_file():
        yield ROOT / "LICENSE"
    if (ROOT / "THIRD_PARTY_NOTICES.md").is_file():
        yield ROOT / "THIRD_PARTY_NOTICES.md"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    files = sorted(bundle_files())
    for source in files:
        if not source.is_file() or not source.resolve().is_relative_to(ROOT):
            raise SystemExit(f"Invalid bundle input: {source}")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(args.output, "x", compression=ZIP_DEFLATED) as archive:
        for source in files:
            relative = source.relative_to(ROOT).as_posix()
            archive.write(source, "README.md" if relative == "hub/BUNDLE.md" else relative)
    print(f"Created {args.output}")


if __name__ == "__main__":
    main()
