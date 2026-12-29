"""Build and verify unsigned release bundles. Uses only Python's standard library and gh."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

BUNDLE = Path("build/distribution")
APK = "app-release-unsigned.apk"
MAPPING = "mapping.txt.cms"
VERSION = r"(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?"
GRADLE = "app/build.gradle.kts"


def command(*args):
    return subprocess.check_output(args).decode("utf-8").strip()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def version(text):
    name = re.search(r'(?m)^\s*versionName\s*=\s*"(' + VERSION + r')"', text)
    code = re.search(r"(?m)^\s*versionCode\s*=\s*([1-9]\d*)\s*$", text)
    if not name or not code or int(code[1]) > 2_100_000_000:
        raise ValueError("Expected a literal Android versionName and positive versionCode")
    return name[1], int(code[1])


def notes(text, name):
    sections = re.split(r"(?m)^## ", text)[1:]
    matches = [s for s in sections if s.split(maxsplit=1)[0] == name]
    return ("## " + matches[0].strip() + "\n") if len(matches) == 1 else ""


def check_tag(tag, name, code, description, previous):
    if tag != "v" + name:
        raise ValueError(f"Expected tag v{name}")
    if not description or not description.partition("\n")[2].strip():
        raise ValueError(f"Add one nonempty '## {name}' entry to CHANGELOG.md")
    if any(old >= code for old in previous):
        raise ValueError("versionCode must increase from previous releases")


def api(path):
    return json.loads(command("gh", "api", path))


def unpack(data, expected, sha):
    # Verify the archive against GitHub's digest before using even the manifest.
    if expected != "sha256:" + digest(data):
        raise ValueError("GitHub artifact digest mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        manifest = json.loads(archive.read("manifest.json"))
        files = {APK, "notes.md"}
        if manifest["mapping_cert"]:
            files.add(MAPPING)
        if (manifest["sha"] != sha or set(manifest["files"]) != files
                or sorted(archive.namelist()) != sorted(files | {"manifest.json"})):
            raise ValueError("Unexpected bundle contents or source commit")
        payload = {name: archive.read(name) for name in files}
    if any(digest(value) != manifest["files"][key] for key, value in payload.items()):
        raise ValueError("Bundle checksum mismatch")
    return manifest, payload


def find_bundle(repo, workflow, event, branch, sha, kind):
    # Restrict reuse to this repository and a successful run on the exact ref and commit.
    path = f"repos/{repo}/actions"
    runs = api(f"{path}/workflows/{workflow}.yml/runs?event={event}&status=success&head_sha={sha}")
    for run in runs["workflow_runs"]:
        if (run["path"] != f".github/workflows/{workflow}.yml" or run["head_branch"] != branch
                or run["head_sha"] != sha or run["event"] != event or run["conclusion"] != "success"
                or (run.get("head_repository") or {}).get("full_name") != repo):
            continue
        name = f"{kind}-{sha}-{run['run_attempt']}"
        for item in api(f"{path}/runs/{run['id']}/artifacts")["artifacts"]:
            if not item["expired"] and item["name"] == name:
                print(f"Verifying {name} from run {run['id']}")
                data = subprocess.check_output(["gh", "api", f"{path}/artifacts/{item['id']}/zip"])
                return unpack(data, item["digest"], sha)
    return None


def write_bundle(meta, payload):
    BUNDLE.mkdir(parents=True, exist_ok=True)
    for key, value in payload.items():
        (BUNDLE / key).write_bytes(value)
    (BUNDLE / "manifest.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")


def certificate():
    return os.environ.get("MAPPING_CERT", "").strip().replace("\r\n", "\n").encode()


def prepare(tag):
    name, code = version(Path(GRADLE).read_text("utf-8"))
    description = notes(Path("CHANGELOG.md").read_text("utf-8"), name)
    subprocess.run(["git", "merge-base", "--is-ancestor", "HEAD", "origin/main"], check=True)
    previous = [version(command("git", "show", f"{old}:{GRADLE}"))[1]
                for old in command("git", "tag", "--merged", "HEAD", "-l", "v*").splitlines()
                if old != tag and re.fullmatch("v" + VERSION, old)]
    check_tag(tag, name, code, description, previous)
    if not certificate():
        raise ValueError("Run tools/publish.ps1 -InitMapping to configure encrypted R8 archives")
    sha = os.environ["GITHUB_SHA"]
    build = find_bundle(os.environ["GITHUB_REPOSITORY"], "build", "workflow_dispatch",
                        "main", sha, "candidate")
    if build:
        meta, payload = build
        if (meta["version"] == name and meta["code"] == code and
                meta["mapping_cert"] == digest(certificate()) and
                payload["notes.md"] == description.encode()):
            write_bundle(meta, payload)
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
                print("reused=true", file=out)
            print("Reusing the checked main build, including its matching R8 mapping")


def package():
    name, code = version(Path(GRADLE).read_text("utf-8"))
    outputs = Path("app/build/outputs")
    payload = {APK: (outputs / "apk/release" / APK).read_bytes(),
               "notes.md": notes(Path("CHANGELOG.md").read_text("utf-8"), name).encode()}
    cert = certificate()
    if cert:
        with tempfile.TemporaryDirectory() as tmp:
            recipient = Path(tmp) / "recipient.pem"
            recipient.write_bytes(cert)
            payload[MAPPING] = subprocess.check_output([
                "openssl", "cms", "-encrypt", "-binary", "-aes-256-cbc", "-outform", "DER",
                "-in", outputs / "mapping/release/mapping.txt", recipient])
    else:
        print("::warning::No MAPPING_CERT configured. Omitting the private mapping.")
    write_bundle({"sha": os.environ["GITHUB_SHA"], "version": name, "code": code,
                  "mapping_cert": digest(cert) if cert else "",
                  "files": {key: digest(value) for key, value in payload.items()}}, payload)


def download(tag, destination):
    """Local signing accepts only a verified release workflow artifact, never a PR APK."""
    if not re.fullmatch("v" + VERSION, tag):
        raise ValueError("Expected a vX.Y.Z tag, optionally with a prerelease suffix")
    repo = command("gh", "repo", "view", "--json", "nameWithOwner", "--jq", ".nameWithOwner")
    ref = f"refs/tags/{tag}"
    tags = {key: value for value, key in (line.split() for line in
            command("git", "ls-remote", "origin", ref, ref + "^{}").splitlines())}
    sha = tags.get(ref + "^{}") or tags.get(ref)
    if not sha or api(f"repos/{repo}/commits/{tag}")["sha"] != sha:
        raise ValueError("Remote tag missing or inconsistent")
    result = find_bundle(repo, "release", "push", tag, sha, "release")
    if not result:
        raise ValueError(f"No successful, unexpired Release candidate for {tag} at {sha}")
    meta, payload = result
    if tag != "v" + meta["version"] or MAPPING not in payload or not payload["notes.md"].strip():
        raise ValueError("Incomplete release or mismatched version")
    for key, value in payload.items():
        (destination / key).write_bytes(value)
    (destination / "manifest.json").write_text(json.dumps(meta), encoding="utf-8")
    print(f"Verified {repo} {tag} at {sha}")


if __name__ == "__main__":
    if sys.argv[1:] == ["package"]:
        package()
    elif len(sys.argv) == 3 and sys.argv[1] == "prepare":
        prepare(sys.argv[2])
    elif len(sys.argv) == 4 and sys.argv[1] == "download":
        download(sys.argv[2], Path(sys.argv[3]))
    else:
        raise SystemExit("Expected package, prepare TAG or download TAG DIRECTORY")
