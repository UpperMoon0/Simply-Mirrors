import unittest
from unittest.mock import patch
import report_paired_yaw as report


def run(tag, digest):
    mode = tag.split("-")[1]
    fps = 50 if mode == "release" else 60
    if tag.endswith("bad"):
        fps = 100
    stages, rows = {}, {}
    for number, name in report.CASES:
        rate = 75 if number == 7 else fps
        stages[name] = dict(medianAvgFps=rate, medianP95FrameMs=20, medianP99FrameMs=25)
        rows[name] = dict(averageFps=rate, p95FrameMs=20, p99FrameMs=25)
    return {"gpu":"test"}, mode, tag, {"stages":stages}, rows


class PairedYawTests(unittest.TestCase):
    @patch.object(report, "load_run", run)
    def test_image_failure_cannot_seed_the_timing_reference(self):
        def compare(paths, scene):
            return {"passed": not (scene == 9 and paths[1].endswith("bad"))}
        with patch.object(report, "image_delta", compare):
            result = report.audit(["fps-release-a","fps-reuse-bad","fps-reuse-b","fps-release-b"], "candidate")
        self.assertEqual(result["stablePairs"], 1)
        self.assertIn("Image mismatch", result["pairs"][0]["instability"])
        self.assertEqual(result["stableMedians"]["one-mirror"]["averageFps"]["changePct"], 20)

    @patch.object(report, "load_run", run)
    @patch.object(report, "image_delta", return_value={"passed":False})
    def test_no_medians_for_failed_images(self, unused):
        result = report.audit(["fps-release-a","fps-reuse-b"], "candidate")
        self.assertEqual(result["stablePairs"], 0)
        self.assertFalse(result["stableMedians"])

    @patch.object(report, "load_run", run)
    def test_order_and_duplicate_checks(self):
        for tags in (["fps-reuse-a","fps-release-b"], ["fps-release-a"]*2):
            with self.assertRaises(ValueError):
                report.audit(tags, "candidate")
