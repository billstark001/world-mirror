import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import release


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.dist = self.root / "build/distributions"
        self.dist.mkdir(parents=True)
        (self.root / "gradle.properties").write_text(
            "mod_version=1.2.3\narchives_base_name=demo\nmod_id=example\n", encoding="utf-8")
        (self.root / "CHANGELOG.md").write_text(
            "## [Unreleased]\n\n- Next.\n## world-mirror-format [2.3.4]\nIgnore\n"
            "## [1.2.3] - 2026-12-01\n\n- Current.\n\n---\n## [1.2.2]\nOld", encoding="utf-8")
        self.row = dict(minecraft="26.4", loader="fabric", javaVersion=25,
                        filename="demo-1.2.3+26.4-fabric.jar",
                        gameVersions=["26.4", "26.4.1"], dependencies=["fabric-api(required)"])
        self.write_rows([self.row])
        self.jar = self.dist / self.row["filename"]
        self.write_jar(self.jar, self.row["gameVersions"])

    def write_rows(self, rows):
        (self.root / "build/target-manifest.json").write_text(
            json.dumps(dict(version="1.2.3", modId="example", targets=rows)), encoding="utf-8")

    def write_jar(self, path, predicate):
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("fabric.mod.json", json.dumps(dict(id="example", version="1.2.3+26.4-fabric",
                                                          depends={"minecraft": predicate})))

    def test_single_file_covers_two_runtimes(self):
        result = release.prepare(self.root, "v1.2.3", "source")
        self.assertEqual(len(result["artifacts"]), 1)
        self.assertEqual(result["artifacts"][0]["gameVersions"], ["26.4", "26.4.1"])
        self.assertEqual(result["artifacts"][0]["sha256"], release.digest(self.jar))
        self.assertEqual((self.root / "build/release-bundle/release-notes.md").read_text().strip(), "- Current.")
        self.assertEqual(result, release.prepare(self.root, "v1.2.3", "source"))

    def test_reject_overlap(self):
        self.write_rows([self.row, dict(self.row, minecraft="26.4.1", gameVersions=["26.4.1"],
                                       filename="demo-1.2.3+26.4.1-fabric.jar")])
        with self.assertRaisesRegex(ValueError, "overlapping"):
            release.prepare(self.root)

    def test_stable_loader_ranges(self):
        for predicate in ("~26.4", ">=26.4 <26.5-", "[26.4,26.5)", ["26.4", "26.4.1"]):
            self.assertTrue(release.admits(predicate, "26.4.1"))
            self.assertFalse(release.admits(predicate, "26.5"))
        self.assertFalse(release.admits(">=26.3 <26.4-", "26.4"))
        self.assertFalse(release.admits("[26.4]", "26.4.1"))

    def test_runtime_pin(self):
        self.write_jar(self.jar, "26.4")
        with self.assertRaisesRegex(ValueError, "pin excludes"):
            release.prepare(self.root)

    def test_supplement_exact_and_series(self):
        self.write_rows([self.row, dict(self.row, minecraft="26.40", gameVersions=["26.40"],
                                       filename="demo-1.2.3+26.40-fabric.jar")])
        for targets in ("fabric-26.4", "series-26.4"):
            result = release.prepare(self.root, mode="supplement", targets=targets)
            self.assertEqual([r["file"] for r in result["artifacts"]], [self.jar.name])
        for targets in ("", "neoforge-26.4", "fabric-26.4.1", "series-26.4,fabric-26.4"):
            with self.assertRaises(ValueError):
                release.prepare(self.root, mode="supplement", targets=targets)

    def test_reject_wrong_files_and_versions(self):
        for wrong in ("v1.2.4", "--bad", "v1.2.3\n"):
            with self.assertRaises(ValueError):
                release.prepare(self.root, wrong)
        extra = self.dist / "unwanted.jar"
        extra.touch()
        with self.assertRaisesRegex(ValueError, "matrix mismatch"):
            release.prepare(self.root)
        extra.unlink()
        self.jar.unlink()
        with self.assertRaisesRegex(ValueError, "matrix mismatch"):
            release.prepare(self.root)

    def test_no_accidental_upload_or_reduction_on_retry(self):
        row = dict(self.row, sha512="expected")
        remote = dict(version_number="version", loaders=["fabric"], game_versions=["26.4"],
                      files=[{"primary": True, "hashes": {"sha512": "expected"}}])
        def action(mode):
            return release.decide([remote], "version", row, mode)[0]
        self.assertEqual(action("extend"), "extend")
        other = dict(remote, version_number="version+26.4.1", game_versions=["26.4.1"])
        with self.assertRaisesRegex(ValueError, "Another file"):
            release.decide([remote, other], "version", row, "extend")
        with self.assertRaisesRegex(ValueError, "Only extend"):
            action("retry")
        remote["game_versions"] = ["26.4.2", "26.4.1", "26.4"]
        self.assertEqual(action("retry"), "skip")
        remote["files"][0]["hashes"]["sha512"] = "bad"
        with self.assertRaisesRegex(ValueError, "conflict"):
            action("extend")
        with self.assertRaisesRegex(ValueError, "No existing"):
            release.decide([], "version", row, "extend")
        self.assertEqual(release.decide([], "version", row, "retry")[0], "upload")

    def test_extend_checks_hash_and_preserves_versions(self):
        remote = dict(body="old", assets=[dict(name=self.jar.name, digest="sha256:" + release.digest(self.jar))])
        dest = self.root / release.BUNDLE / self.jar.name
        with patch.object(release, "view", return_value=remote), patch.object(
                release, "gh", side_effect=lambda *args: dest.write_bytes(self.jar.read_bytes())):
            def extend(sha):
                return release.prepare(self.root, mode="extend", targets="fabric-26.4",
                                       tested_hash=sha, from_github=True)
            with self.assertRaisesRegex(ValueError, "Tested SHA"):
                extend("0" * 64)
            bundle = extend(release.digest(self.jar))
        current = dict(id="abc", version_number="1.2.3+26.4-fabric", loaders=["fabric"],
                       game_versions=["26.4.2", "26.4"],
                       files=[dict(primary=True, hashes=dict(sha512=release.digest(self.jar, "sha512")))])
        saved = dict(current, game_versions=["26.4", "26.4.1", "26.4.2"])
        with patch.dict(release.os.environ, MODRINTH_PROJECT_ID="project"), patch.object(
                release, "api", side_effect=[[current], None, saved]) as http, patch.object(release, "output"):
            release.modrinth(bundle, self.jar.name, False)
            path, data = http.call_args_list[1].args
            self.assertEqual(path, "version/abc")
            self.assertCountEqual(data["game_versions"], saved["game_versions"])

    def test_github_conflict_prevents_all_writes(self):
        bundle = release.prepare(self.root)
        remote = dict(assets=[dict(name=self.jar.name, digest="sha256:conflict")], isImmutable=False, isDraft=False)
        with patch.object(release, "view", return_value=remote), patch.object(
                release, "BUNDLE", self.root / release.BUNDLE), patch.object(release, "gh") as gh:
            with self.assertRaisesRegex(ValueError, "Refusing"):
                release.github(bundle)
            gh.assert_not_called()

    def test_retry_skips_uploaded_github_assets(self):
        bundle = release.prepare(self.root)
        bundle["mode"] = "retry"
        remote = dict(assets=[dict(name=self.jar.name, digest="sha256:" + release.digest(self.jar))],
                      isImmutable=True, isDraft=False)
        with patch.object(release, "view", return_value=remote), patch.object(
                release, "BUNDLE", self.root / release.BUNDLE), patch.object(release, "gh") as gh:
            release.github(bundle)
            gh.assert_not_called()

    def test_retry_legacy_asset_does_not_add_unrecorded_coverage(self):
        remote = dict(name="Original title", body="old", assets=[dict(name=self.jar.name, digest="sha256:" + release.digest(self.jar))])
        dest = self.root / release.BUNDLE / self.jar.name
        with patch.object(release, "view", return_value=remote), patch.object(
                release, "gh", side_effect=lambda *args: dest.write_bytes(self.jar.read_bytes())):
            bundle = release.prepare(self.root, mode="retry", from_github=True)
        self.assertEqual("Original title", bundle["release_name"])
        self.assertEqual(["26.4"], bundle["artifacts"][0]["gameVersions"])

    def test_separate_supplement_requires_unique_base_file(self):
        bundle = release.prepare(self.root, tag="supplement-02-v1.2.3", mode="supplement",
                                 targets="fabric-26.4")
        base = dict(isDraft=False, assets=[dict(name=self.jar.name, digest="sha256:" + release.digest(self.jar))])
        with patch.object(release, "view", return_value=base) as view, patch.object(release, "gh") as gh:
            with self.assertRaisesRegex(ValueError, "duplicates a base release"):
                release.github(bundle)
            gh.assert_not_called()
            view.assert_called_once_with("v1.2.3")

    def test_github_preview_is_read_only(self):
        bundle = release.prepare(self.root)
        remote = dict(assets=[], isDraft=False, isImmutable=False)
        with patch.object(release, "view", return_value=remote), patch.object(
                release, "BUNDLE", self.root / release.BUNDLE), patch.object(release, "gh") as gh:
            release.github(bundle, preview=True)
            remote["isImmutable"] = True
            with self.assertRaisesRegex(ValueError, "locked"):
                release.github(bundle, preview=True)
            gh.assert_not_called()
