"""Check the revision recorded by the Android Gradle plugin before publishing."""
import argparse
from pathlib import Path
import subprocess
from zipfile import BadZipFile, ZipFile


ROOT = Path(__file__).resolve().parents[1]
METADATA = "META-INF/version-control-info.textproto"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()


def verify_revision(apk, expected):
    with ZipFile(apk) as archive:
        if archive.namelist().count(METADATA) != 1:
            raise ValueError(f"Expected one {METADATA} entry.")
        metadata = archive.read(METADATA)

    revisions = [line.strip() for line in metadata.splitlines() if line.lstrip().startswith(b"revision:")]
    if revisions != [f'revision: "{expected}"'.encode("ascii")]:
        raise ValueError(f"Expected a single APK revision matching {expected}. Rebuild from the release commit.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        if git("status", "--porcelain", "--untracked-files=normal"):
            raise ValueError("Commit release changes and build from a clean checkout.")
        head = git("rev-parse", "--verify", "HEAD")
        verify_revision(args.apk, head)
    except (OSError, ValueError, BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, f"APK revision check failed. {error}\n")
    print(f"APK revision matches HEAD {head}.")


if __name__ == "__main__":
    main()
