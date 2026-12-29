"""Exercise the standalone release runner's gates without a key or network access."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest


def script(step):
    # The signing job cannot import code from a checkout. Test its actual inline script.
    workflow = Path(".github/workflows/release.yml").read_text("utf-8")
    block = workflow.split("      - name: " + step + "\n", 1)[1].split("\n      - ", 1)[0]
    return textwrap.dedent(block.split("        run: |\n", 1)[1])


@unittest.skipUnless(os.name == "posix" and shutil.which("bash"), "Requires a Unix runner")
class SigningChecks(unittest.TestCase):
    def run_step(self, command, **env):
        return subprocess.run(["bash", "-c", command], cwd=self.work,
                              env={"PATH": os.environ["PATH"], **env}, capture_output=True)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)

    @unittest.skipUnless(shutil.which("jq"), "Requires jq on the Actions runner")
    def test_designated_reviewer_and_tag(self):
        command = """
        function gh() {
            case "$2" in
                repos/a/b/actions/runs/10/approvals) echo "$REVIEWS" ;;
                repos/a/b/commits/refs/tags/v1.0.0) echo "$REMOTE" ;;
                *) return 1 ;;
            esac
        }
        """ + script("Require designated reviewer approval and the original tag")
        env = dict(GITHUB_REF_NAME="v1.0.0", GITHUB_REF="refs/tags/v1.0.0", GITHUB_SHA="sha",
                   GITHUB_REPOSITORY="a/b", GITHUB_RUN_ID="10", GITHUB_REPOSITORY_OWNER_ID="12",
                   REVIEWER_ID="42",
                   BUNDLE_ID="100", REMOTE="sha")
        approved = dict(state="approved", user={"id": 42}, environments=[{"name": "production"}])
        env["REVIEWS"] = json.dumps([approved])
        result = self.run_step(command, **env)
        self.assertEqual(result.returncode, 0, result.stderr)
        for change in ({"REMOTE": "other"}, {"BUNDLE_ID": ""}, {"REVIEWS": "[]"},
                       {"REVIEWER_ID": ""}, {"REVIEWER_ID": "12"},
                       {"REVIEWS": json.dumps([approved | {"user": {"id": 12}}])},
                       {"REVIEWS": json.dumps([approved | {"state": "rejected"}])},
                       {"REVIEWS": json.dumps([approved | {"environments": [{"name": "test"}]}])}):
            self.assertNotEqual(self.run_step(command, **(env | change)).returncode, 0, change)

    def test_certificate_formats_and_mismatch(self):
        signer = self.work / "build-tools/37.0.0/apksigner"
        signer.parent.mkdir(parents=True)
        signer.write_text('#!/bin/sh\necho "$REPORT"\nexit "$STATUS"\n')
        signer.chmod(0o700)
        (self.work / "PaseoNative-1.0.0.apk").write_bytes(b"test")
        command = script("Verify signer and calculate SHA256")
        fingerprint = "ab" * 32
        env = dict(GITHUB_REF_NAME="v1.0.0", EXPECTED_CERT=fingerprint,
                   ANDROID_HOME=str(self.work), STATUS="0")
        for prefix in ("Signer #1", "V2 Signer:", "V3.0 Signer:"):
            report = prefix + " certificate SHA-256 digest: " + fingerprint
            result = self.run_step(command, REPORT=report, **env)
            self.assertEqual(result.returncode, 0, result.stderr)
        for report, status in (("", "0"), (report, "1"), (report + "\n" + report, "0"),
                               (report.replace(fingerprint, "cd" * 32), "0")):
            result = self.run_step(command, **(env | dict(REPORT=report, STATUS=status)))
            self.assertNotEqual(result.returncode, 0)
