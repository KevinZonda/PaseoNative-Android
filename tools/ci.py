"""Plan fast checks from tracked paths. Unknown changes get the full fast suite."""
import os
import re
import subprocess
from pathlib import Path

FAST = (":app:checkCoreImports", ":app:checkReleaseNotices",
        ":app:testDebugUnitTest", ":app:compileDebugAndroidTestKotlin")
POLICIES = {name + suffix for name in ("PRIVACY", "TERMS", "SECURITY")
            for suffix in (".md", ".zh-CN.md")}


def plan(files):
    tasks = {}
    for path in files:
        if path in POLICIES:
            tasks[":app:mergeReleaseAssets"] = None
        elif path.startswith("docs/") or path.endswith(".md") or path in ("LICENSE", "NOTICE"):
            continue
        elif path.startswith("macrobenchmark/"):
            if not path.endswith(".py"):
                tasks[":macrobenchmark:compileBenchmarkKotlin"] = None
        elif path.startswith("app/src/androidTest/"):
            tasks[":app:compileDebugAndroidTestKotlin"] = None
        else:
            tasks.update(dict.fromkeys(FAST))
            if path.startswith("gradle/") or path.endswith(".gradle.kts"):
                tasks[":macrobenchmark:compileBenchmarkKotlin"] = None
    return list(tasks)


def needs_benchmark_tests(files):
    return any((p.startswith("macrobenchmark/") and p.endswith(".py"))
               or p in ("tools/ci.py", ".github/workflows/ci.yml") for p in files)


def changes(base):
    # Compare a PR's synthetic merge with its base, including deletes and both sides of renames.
    if not re.fullmatch("[0-9a-f]{40}", base) or not int(base, 16):
        return ["build.gradle.kts"]
    diff = subprocess.run(["git", "diff", "--no-renames", "--name-only", "-z", base, "HEAD"],
                          stdout=subprocess.PIPE)
    if diff.returncode:
        return ["build.gradle.kts"]
    return diff.stdout.decode(errors="replace").split("\0")[:-1]


def check_docs():
    for name in POLICIES | {"LICENSE", "NOTICE", "CHANGELOG.md"}:
        if not Path(name).read_text("utf-8").strip():
            raise ValueError(f"Empty document: {name}")
    for name in ("README.md", "README.zh-CN.md", "THIRD_PARTY_NOTICES.md"):
        for link in re.findall(r'\]\(([^)]+)\)|src="([^"]+)"', Path(name).read_text("utf-8")):
            path = "".join(link).split("#")[0]
            if path and "://" not in path and not Path(path).is_file():
                raise ValueError(f"{name}: missing {path}")


if __name__ == "__main__":
    check_docs()
    files = changes(os.environ.get("BASE", ""))
    benchmark = needs_benchmark_tests(files)
    tasks = " ".join(plan(files))
    print("Gradle tasks:", tasks or "none")
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
            print("tasks=" + tasks, file=out)
            print(f"benchmark={str(benchmark).lower()}", file=out)
