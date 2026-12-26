import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from release_fps_benchmark import CASES, prepare_actor_datapack
from paired_release_benchmark import BASELINE_SHA256, evaluate, fetch_baseline, pair_report


class PairedReceiptTests(unittest.TestCase):
    def fake_reports(self):
        base = {
            "inputJarSha256": BASELINE_SHA256, "minecraft": "1.20.1", "loader": "Forge",
            "resolution": "1280x720", "shader": None, "shaderSha256": None, "modBranch": "fixture",
            "coverageScissorEnabled": True, "nativeGpu": {"vendor": "NVIDIA", "renderer": "test"},
            "rounds": [{"round": 0}], "expandedScenes": False,
            "stages": {s: {"medianAvgFps": 80, "medianP50FrameMs": 12.5, "medianP95FrameMs": 16,
                           "medianP99FrameMs": 21} for _, s in CASES},
        }
        trial = copy.deepcopy(base)
        trial["inputJarSha256"] = "a" * 64
        trial["stages"]["one-mirror"]["medianAvgFps"] = 100
        return base, trial

    def test_timeout_unwinds_runner_before_releasing_gpu(self):
        from types import SimpleNamespace
        import paired_release_benchmark as paired
        import release_fps_benchmark as runner
        args = SimpleNamespace(screening=True, run_name="fps-test", shader_cache=Path("."), java_home=Path("."))
        with (patch.object(paired, "fetch_baseline", return_value=Path("baseline.jar")),
              patch.object(runner, "exclusive_graphics_lane") as lane,
              patch.object(runner, "run_benchmark") as run):
            events = []
            def timeout(argv):
                try:
                    self.assertIn("fps-test-0-baseline", argv)
                    raise TimeoutError("stage deadline")
                finally:
                    lane.return_value.__exit__.assert_not_called()
                    events.append("cleanup")
            run.side_effect = timeout
            with self.assertRaisesRegex(TimeoutError, "stage deadline"):
                paired.execute(args, Path("trial.jar"), "a" * 64, Path("."), None,
                               {"completedConfigurations": []})
            self.assertEqual(["cleanup"], events)
            lane.return_value.__exit__.assert_called_once()

    def test_empty_trials_and_missing_static_scenes_are_rejected(self):
        from paired_release_benchmark import compare_static_captures
        base, trial = self.fake_reports()
        with self.assertRaises(ValueError):
            pair_report(dict(base, rounds=[]), dict(trial, rounds=[]), "a" * 64)
        with tempfile.TemporaryDirectory() as output, patch("paired_release_benchmark.ROOT", Path(output)):
            (Path(output) / "scene-7.png").touch()
            with self.assertRaisesRegex(ValueError, "capture inventory"):
                compare_static_captures(dict(base, capturePaths=["scene-7.png"]),
                                        dict(trial, capturePaths=["scene-7.png"]))

    def test_wrong_scene_rejected_in_both_runners(self):
        import fps_benchmark
        import release_fps_benchmark
        for runner in (fps_benchmark, release_fps_benchmark):
            with self.assertRaisesRegex(AssertionError, "Expected scene"):
                runner.validate_frame_pass_cadence({"scenario": 8}, 18)

    def test_reports_exact_binary_gains_and_all_frame_metrics(self):
        base, trial = self.fake_reports()
        stats = pair_report(base, trial, "a" * 64)["scenes"]["one-mirror"]
        self.assertEqual(25.0, stats["medianAvgFps"]["changePct"])
        self.assertEqual(0.0, stats["medianP99FrameMs"]["changePct"])

    def test_performance_requires_shader_improvement_and_protects_tail(self):
        base, trial = self.fake_reports()
        row = pair_report(base, trial, "a" * 64)
        self.assertTrue(evaluate([row]))  # Significant vanilla-only gain is not sufficient.
        row["shader"] = "ComplementaryReimagined_r5.9.3.zip"
        self.assertEqual([], evaluate([row]))
        row["scenes"]["nine-coplanar-mirrors"]["medianP99FrameMs"]["changePct"] = 12
        self.assertIn("p99 +12.00%", evaluate([row])[0])

    def test_incompatible_environment_rejected(self):
        base, trial = self.fake_reports()
        for key, value in (("resolution", "1920x1080"), ("shader", "other.zip"),
                           ("inputJarSha256", "not-the-jar"), ("expandedScenes", True)):
            with self.subTest(key=key), self.assertRaises(ValueError):
                pair_report(base, {**trial, key: value}, "a" * 64)

    @patch("paired_release_benchmark.urllib.request.urlopen")
    def test_wrong_release_bytes_are_not_written(self, urlopen):
        urlopen.return_value.__enter__.return_value.read.return_value = b"wrong blob"
        with tempfile.TemporaryDirectory() as output:
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                fetch_baseline(Path(output))
            self.assertEqual([], list(Path(output).iterdir()))

    def test_actor_datapack_is_scoped_to_benchmark_entities(self):
        with tempfile.TemporaryDirectory() as root:
            p = Path(root)
            prepare_actor_datapack(p)
            pack = p / "fps-visual-world/datapacks/benchmark_actor"
            ticks = json.loads((pack / "data/minecraft/tags/functions/tick.json").read_text())
            self.assertEqual({"values": ["mirror_bench:tick"]}, ticks)
            actions = (pack / "data/mirror_bench/functions/tick.mcfunction").read_text().splitlines()
            self.assertEqual(4, len(actions))
            self.assertTrue(all("@e[tag=mirror_bench_actor" in line for line in actions))
            self.assertTrue(all("@a" not in line and "@p" not in line for line in actions))
