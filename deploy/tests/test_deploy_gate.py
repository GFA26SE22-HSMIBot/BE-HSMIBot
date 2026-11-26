"""Offline tests for the CI-proof gate embedded in .github/workflows/deploy-vps.yml.

The gate decides whether the deployment workflow must re-run CI. It may turn the
re-run off only when it has verified that a successful CI run recorded the exact
source tree about to be deployed. Every other outcome -- manual dispatch, missing
run, moved base, expired artifact, GitHub API failure -- must fail closed and keep
the re-run. These tests execute the real shell block from the workflow against a
stub `gh`, so the YAML and the behaviour cannot drift apart.
"""

import os
import re
import shutil
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
WORKFLOW = REPO / ".github/workflows/deploy-vps.yml"

SHA_A = "a" * 40
SHA_B = "b" * 40
TREE = "c" * 40
OTHER_TREE = "d" * 40


def gate_script():
    """The gate's `run:` block, lifted verbatim out of the workflow."""
    text = WORKFLOW.read_text()
    start = text.index("        id: proof")
    body = text[text.index("        run: |", start) + len("        run: |\n"):]
    lines = []
    for line in body.splitlines():
        if line.strip() and not line.startswith("          "):
            break
        lines.append(line)
    script = textwrap.dedent("\n".join(lines))
    assert "retest=true" in script and "retest=false" in script, script
    return script


class StubGh:
    """A fake `gh` whose answers are driven by a table of url-fragment -> output."""

    def __init__(self, directory, answers, exit_code=0):
        self.path = Path(directory)
        rules = "\n".join(
            f'  *{fragment}*) printf "%s" {self._quote(output)}; exit {exit_code};;'
            for fragment, output in answers.items()
        )
        script = f"""#!/usr/bin/env bash
case "$*" in
{rules}
esac
exit 1
"""
        gh = self.path / "gh"
        gh.write_text(script)
        gh.chmod(0o755)

    @staticmethod
    def _quote(value):
        return "'" + value.replace("'", "'\\''") + "'"


class DeployGateTests(unittest.TestCase):
    def run_gate(self, answers, *, deploy_sha=SHA_A, head_sha=SHA_B, exit_code=0):
        with tempfile.TemporaryDirectory() as directory:
            bin_dir = Path(directory) / "bin"
            bin_dir.mkdir()
            StubGh(bin_dir, answers, exit_code)
            output = Path(directory) / "github_output"
            output.touch()
            environment = {
                "PATH": f"{bin_dir}:{os.environ['PATH']}",
                "GITHUB_OUTPUT": str(output),
                "GH_TOKEN": "stub-token",
                "REPO": "owner/BE-HSMIBot",
                "DEPLOY_SHA": deploy_sha,
                "HEAD_SHA": head_sha,
            }
            completed = subprocess.run(
                [shutil.which("bash") or "/bin/bash", "-c", gate_script()],
                env=environment, capture_output=True, text=True, timeout=60,
            )
            self.assertEqual(completed.returncode, 0, completed.stderr)
            decisions = re.findall(r"^retest=(true|false)$", output.read_text(), re.M)
            self.assertTrue(decisions, "the gate must always record a decision")
            # A workflow output takes the last written value.
            return decisions[-1], completed.stdout

    def assertRetest(self, answers, reason, **kwargs):
        decision, log = self.run_gate(answers, **kwargs)
        self.assertEqual(decision, "true", log)
        self.assertIn("CI_PROOF=ABSENT", log)
        self.assertIn(reason, log)

    # --- the one case that may skip the re-run -------------------------------
    def test_matching_tree_from_successful_run_skips_the_rerun(self):
        decision, log = self.run_gate({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "101\n102",
            "artifacts": f"tested-tree-{TREE}",
        })
        self.assertEqual(decision, "false", log)
        self.assertIn("CI_PROOF=PASS", log)

    # --- everything else must fail closed ------------------------------------
    def test_manual_dispatch_without_a_pull_request_head_reruns(self):
        self.assertRetest({}, "no_pull_request_head", head_sha="")

    def test_malformed_shas_rerun(self):
        self.assertRetest({}, "malformed_sha", deploy_sha="not-a-sha")
        self.assertRetest({}, "malformed_sha", head_sha="HEAD")

    def test_unresolvable_deploy_tree_reruns(self):
        self.assertRetest({f"commits/{SHA_A}": ""}, "deploy_tree_unresolved")

    def test_api_failure_reruns(self):
        """A `gh` that errors out leaves the run list empty, so the re-run stays on."""
        self.assertRetest({f"commits/{SHA_A}": TREE}, "no_successful_ci_run_for_head")

    def test_no_successful_ci_run_for_the_head_commit_reruns(self):
        self.assertRetest({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "",
        }, "no_successful_ci_run_for_head")

    def test_a_run_that_tested_a_different_tree_reruns(self):
        """The moved-base case: CI passed on this head, but not on this tree."""
        self.assertRetest({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "101",
            "artifacts": f"tested-tree-{OTHER_TREE}",
        }, "no_run_recorded_this_tree")

    def test_a_run_with_no_artifacts_reruns(self):
        self.assertRetest({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "101",
            "artifacts": "",
        }, "no_run_recorded_this_tree")

    def test_a_tree_that_is_only_a_prefix_of_an_artifact_name_reruns(self):
        """grep must match the whole name, never a prefix or substring."""
        self.assertRetest({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "101",
            "artifacts": f"tested-tree-{TREE}-stale",
        }, "no_run_recorded_this_tree")

    def test_artifact_listing_failure_reruns(self):
        decision, log = self.run_gate({
            f"commits/{SHA_A}": TREE,
            f"head_sha={SHA_B}": "101",
        })
        self.assertEqual(decision, "true", log)
        self.assertIn("CI_PROOF=ABSENT", log)


class CiRecordsTheTreeTests(unittest.TestCase):
    """The gate is only sound because CI publishes the tree it tested."""

    def test_ci_uploads_an_artifact_named_after_the_tested_tree(self):
        ci = (REPO / ".github/workflows/ci.yml").read_text()
        self.assertIn("git rev-parse HEAD^{tree}", ci)
        self.assertIn("name: tested-tree-${{ env.TESTED_TREE }}", ci)
        self.assertIn("if-no-files-found: error", ci)

    def test_deploy_runs_only_when_checks_passed_or_was_proven_redundant(self):
        deploy = WORKFLOW.read_text()
        for job in ("rollout-gate", "deploy"):
            block = deploy[deploy.index(f"  {job}:"):]
            condition = block[:block.index("runs-on")]
            self.assertIn("needs.gate.result == 'success'", condition, job)
            self.assertIn(
                "(needs.checks.result == 'success' || needs.checks.result == 'skipped')",
                condition, job)


if __name__ == "__main__":
    unittest.main()
