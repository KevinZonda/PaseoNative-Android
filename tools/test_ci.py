"""Fast regression checks for changes, tag validation and artifact selection."""
import hashlib
import io
import json
from pathlib import Path
import unittest
from unittest.mock import patch
import zipfile

import ci
import release


class Checks(unittest.TestCase):
    def test_plan(self):
        self.assertEqual(ci.plan(["docs/screenshot.png", "README.md"]), [])
        self.assertEqual(ci.plan(ci.POLICIES), [":app:mergeReleaseAssets"])
        self.assertEqual(ci.plan(["app/src/androidTest/java/Foo.kt"]), [ci.FAST[-1]])
        self.assertEqual(ci.plan(["app/src/main/java/Foo.kt"]), list(ci.FAST))
        self.assertIn(":macrobenchmark:compileBenchmarkKotlin", ci.plan(["gradle/libs.versions.toml"]))
        self.assertIn(":app:mergeReleaseAssets", ci.plan(["app/a.kt", "PRIVACY.md"]))
        self.assertNotIn(":app:assembleRelease", ci.FAST)

    def test_benchmark_analysis_is_opt_in_by_path(self):
        self.assertTrue(ci.needs_benchmark_tests(["macrobenchmark/move_present.py", "app/main.kt"]))
        self.assertTrue(ci.needs_benchmark_tests([".github/workflows/ci.yml"]))
        self.assertFalse(ci.needs_benchmark_tests(["macrobenchmark/README.md", "app/main.kt"]))

    def test_version_notes_and_monotonic_code(self):
        name, code = release.version(Path(release.GRADLE).read_text("utf-8"))
        self.assertGreater(code, 0)
        text = "## 1.2.30\nOther\n## 1.2.3 New\n\n- 发布\n## 1.2.2\nOld"
        notes = release.notes(text, "1.2.3")
        self.assertEqual(notes, "## 1.2.3 New\n\n- 发布\n")
        release.check_tag("v1.2.3", "1.2.3", 5, notes, [1, 4])
        for tag, description, previous in [
            ("v1.2.4", notes, []), ("v1.2.3", "", []), ("v1.2.3", notes, [5]),
            ("v1.2.3", notes, [6]), ("v1.2.3", release.notes(text + "\n" + text, "1.2.3"), []),
        ]:
            with self.assertRaises(ValueError):
                release.check_tag(tag, "1.2.3", 5, description, previous)

    def test_bundle_trust_and_integrity(self):
        archive = io.BytesIO()
        files = {release.APK: b"apk", "notes.md": b"notes", release.MAPPING: b"cms"}
        manifest = {"sha": "expected", "mapping_cert": "cert",
                    "files": {k: hashlib.sha256(v).hexdigest() for k, v in files.items()}}
        with zipfile.ZipFile(archive, "w") as z:
            for path, data in files.items():
                z.writestr(path, data)
            z.writestr("manifest.json", json.dumps(manifest))
        data = archive.getvalue()
        checksum = "sha256:" + release.digest(data)
        self.assertEqual(release.unpack(data, checksum, "expected"), (manifest, files))
        with self.assertRaises(ValueError):
            release.unpack(data, checksum, "different")
        with self.assertRaises(ValueError):
            release.unpack(data + b"x", checksum, "expected")
        with zipfile.ZipFile(archive, "a") as z:
            z.writestr("../unexpected", "file")
        data = archive.getvalue()
        with self.assertRaises(ValueError):
            release.unpack(data, "sha256:" + release.digest(data), "expected")

    def test_only_trusted_run_can_supply_artifacts(self):
        run = dict(path=".github/workflows/build.yml", head_branch="main", head_sha="sha",
                   event="workflow_dispatch", conclusion="success", head_repository={"full_name": "a/b"})
        for change in [dict(event="pull_request"), dict(head_branch="other"), dict(head_sha="other"),
                       dict(head_repository={"full_name": "a/fork"}), dict(conclusion="failure"),
                       dict(path=".github/workflows/ci.yml")]:
            with patch.object(release, "api", return_value={"workflow_runs": [run | change]}):
                self.assertIsNone(release.find_bundle("a/b", "build", "workflow_dispatch", "main", "sha", "candidate"))

    def test_reuse_only_latest_attempt_of_matching_main_build(self):
        run = dict(id=42, path=".github/workflows/build.yml", head_branch="main", head_sha="sha",
                   event="workflow_dispatch", conclusion="success", run_attempt=2,
                   head_repository={"full_name": "a/b"})
        artifacts = [
            dict(id=1, name="candidate-sha-1", expired=False),
            dict(id=2, name="unsigned-sha-2", expired=False),
            dict(id=3, name="candidate-sha-2", expired=True),
            dict(id=4, name="candidate-sha-2", expired=False, digest="expected"),
        ]
        with patch.object(release, "api", side_effect=[{"workflow_runs": [run]}, {"artifacts": artifacts}]), \
                patch.object(release.subprocess, "check_output", return_value=b"archive") as fetch, \
                patch.object(release, "unpack") as verify:
            release.find_bundle("a/b", "build", "workflow_dispatch", "main", "sha", "candidate")
        fetch.assert_called_once_with(["gh", "api", "repos/a/b/actions/artifacts/4/zip"])
        verify.assert_called_once_with(b"archive", "expected", "sha")
