#!/usr/bin/env python3
"""Serial native release-vs-candidate Forge benchmark on the protected graphics worker.

Runs identical probe code over immutable production-binary inputs remapped by Loom.
The screening fixture runs three static coplanar layouts; full mode adds
independent planes and a moving camera/actor. Other GPUs are separate tests.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import release_fps_benchmark
import urllib.request

from release_fps_benchmark import CASES, EXPANDED_CASES, binary_input

ROOT = Path(__file__).resolve().parents[1]
BASELINE = ("https://github.com/UpperMoon0/Simply-Mirrors/releases/download/v0.1.1/"
            "simply_mirrors-forge-1.20.1-0.1.1.jar")
BASELINE_SHA256 = "5fa726cdd871f7ea550ef3c0cd6fdd88ab24924c02772455e968ed4f58c6139f"
BASELINE_BYTES = 234568



def fetch_baseline(output: Path) -> Path:
    path = output / "simply_mirrors-forge-1.20.1-0.1.1.jar"
    with urllib.request.urlopen(BASELINE, timeout=30) as response:
        data = response.read(BASELINE_BYTES + 1)
    if len(data) != BASELINE_BYTES or hashlib.sha256(data).hexdigest() != BASELINE_SHA256:
        raise ValueError("Downloaded public baseline does not match its released SHA-256 and size")
    with path.open("xb") as out:
        out.write(data)
    return path


def pair_report(base: dict, trial: dict, candidate_sha: str) -> dict:
    if base["inputJarSha256"] != BASELINE_SHA256 or trial["inputJarSha256"] != candidate_sha:
        raise ValueError("Summary did not use the requested production binary")
    for key in ("minecraft", "loader", "modBranch", "resolution", "shader", "shaderSha256"):
        if base[key] != trial[key]:
            raise ValueError(f"Incomparable benchmark environment: {key}")
    if not base["coverageScissorEnabled"] or not trial["coverageScissorEnabled"]:
        raise ValueError("Release comparison requires default renderer optimizations")
    if base["nativeGpu"] != trial["nativeGpu"]:
        raise ValueError("Hardware GPU differed between benchmark arms")
    expanded = base["expandedScenes"]
    if expanded is not trial["expandedScenes"]:
        raise ValueError("Different fixture scene sets")
    cases = tuple(name for _, name in (EXPANDED_CASES if expanded else CASES))
    if set(base["stages"]) != set(cases) or set(trial["stages"]) != set(cases):
        raise ValueError("Missing benchmark scene")
    if not base["rounds"] or len(base["rounds"]) != len(trial["rounds"]):
        raise ValueError("Both arms must have equal trial counts")
    pairs = {}
    for name in cases:
        a, b = base["stages"][name], trial["stages"][name]
        metrics = ("medianAvgFps", "medianP50FrameMs", "medianP95FrameMs", "medianP99FrameMs")
        if any(not math.isfinite(x) or x <= 0 for k in metrics for x in (a[k], b[k])):
            raise ValueError("Invalid frame measurements")
        pairs[name] = {key: {"baseline": a[key], "candidate": b[key],
                             "changePct": round(100 * (b[key] / a[key] - 1), 2)} for key in metrics}
        pairs[name]["scissorCoverageCounters"] = {
            "baseline": a.get("scissorCoverageCounters"), "candidate": b.get("scissorCoverageCounters")}
    return {"resolution": base["resolution"], "shader": base["shader"],
            "gpu": base["nativeGpu"], "scenes": pairs}


def compare_static_captures(base: dict, trial: dict) -> list[dict]:
    # These are different released renderers (including correctness fixes).
    # Keep a quantitative visual-review receipt without conflating their pixel
    # difference with same-renderer optimization on/off parity expectations.
    from PIL import Image, ImageChops, ImageStat
    fixed = {7, 8, 9, 4}
    expanded = base["expandedScenes"]
    expected = {10 * (i + int(expanded)) + kind for i in range(len(base["rounds"]))
                for kind, _ in (EXPANDED_CASES if expanded else CASES) if kind in fixed}
    def index(summary):
        out = {}
        for raw in summary["capturePaths"]:
            path = (ROOT / raw).resolve(strict=True)
            if not path.is_relative_to(ROOT) or path.suffix != ".png":
                raise ValueError("Invalid benchmark capture path")
            scene = int(path.stem.removeprefix("scene-"))
            if scene % 10 in fixed:
                if scene in out:
                    raise ValueError("Duplicate static capture")
                out[scene] = path
        return out
    first, second = index(base), index(trial)
    if not first or first.keys() != expected or second.keys() != expected:
        raise ValueError("Different static capture inventory")
    diffs = []
    for scene, path in sorted(first.items()):
        with Image.open(path) as left, Image.open(second[scene]) as right:
            if left.size != right.size or f"{left.width}x{left.height}" != base["resolution"]:
                raise ValueError("Paired framebuffer screenshot dimensions differed")
            delta = ImageChops.difference(left.convert("RGB"), right.convert("RGB"))
            diffs.append({"scene": scene, "size": list(left.size),
                          "meanRgbAbsoluteDifference": round(sum(ImageStat.Stat(delta).mean) / 3, 3),
                          "baseline": str(path.relative_to(ROOT)),
                          "candidate": str(second[scene].relative_to(ROOT))})
    return diffs


def evaluate(configurations: list[dict]) -> list[str]:
    problems = []
    best_shader_mirror_gain = float("-inf")
    for row in configurations:
        for name, metrics in row["scenes"].items():
            fps = metrics["medianAvgFps"]["changePct"]
            p95 = metrics["medianP95FrameMs"]["changePct"]
            p99 = metrics["medianP99FrameMs"]["changePct"]
            label = f"{row['resolution']}/{row['shader'] or 'vanilla'}/{name}"
            if fps < -5 or p95 > 8 or p99 > 10:
                problems.append(f"{label}: FPS {fps:+.2f}%, p95 {p95:+.2f}%, p99 {p99:+.2f}%")
            if row["shader"] and name != "no-mirror":
                best_shader_mirror_gain = max(best_shader_mirror_gain, fps)
    if best_shader_mirror_gain < 5:
        problems.append("No shader-enabled mirror layout improved median trial throughput by at least 5%")
    return problems


def write_report(path: Path, data: dict) -> None:
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate-jar", type=Path, required=True)
    parser.add_argument("--candidate-sha256", required=True)
    parser.add_argument("--shader-cache", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--run-name", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--screening", action="store_true", help="Single 720p shader-enabled screening configuration")
    args = parser.parse_args()
    if os.name != "nt" or os.environ.get("CI_GRAPHICS_AGENT") != "1":
        parser.error("Require protected native graphics worker before downloading or launching anything")
    if not re.fullmatch(r"fps-[a-z0-9-]{1,46}", args.run_name):
        parser.error("Run name must be unique and match fps-[a-z0-9-]+")
    candidate, candidate_sha = binary_input(args.candidate_jar, args.candidate_sha256)
    if candidate_sha == BASELINE_SHA256:
        parser.error("Candidate and baseline are the same production bytes")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    output_file = output / "paired-report.json"
    report = {"baselineSha256": BASELINE_SHA256, "candidateSha256": candidate_sha,
              "screening": args.screening,
              "scope": "static coplanar screening" if args.screening else "static and moving hardware scenarios",
              "status": "RUNNING", "completedConfigurations": []}
    write_report(output_file, report)
    try:
        execute(args, candidate, candidate_sha, output, output_file, report)
    except BaseException as exc:
        if report["status"] != "FAIL":
            report["status"] = "ERROR"
            report["error"] = f"{type(exc).__name__}: {exc}"
            write_report(output_file, report)
        raise


def execute(args, candidate, candidate_sha, output, output_file, report):
    base = fetch_baseline(output)
    configs = [(1280, 720, True)]
    if not args.screening:
        configs.extend(((1920, 1080, True), (1280, 720, False), (1920, 1080, False)))
    results = report["completedConfigurations"]
    artifact_root = ROOT / "forge-1.20.1" / "run"
    for index, (width, height, shaders) in enumerate(configs):
        summary = {}
        arms = [("baseline", base, BASELINE_SHA256), ("candidate", candidate, candidate_sha)]
        if index % 2:
            arms.reverse()
        evidence_paths = {}
        for name, jar, digest in arms:
            tag = f"{args.run_name}-{index}-{name}"
            cmd = ["--width", str(width), "--height", str(height),
                   "--rounds", "1" if args.screening else "3",
                   "--run-name", tag, "--shader-cache", str(args.shader_cache.resolve()),
                   "--java-home", str(args.java_home.resolve()),
                   "--input-mod-jar", str(jar), "--input-mod-sha256", digest]
            if not args.screening:
                cmd.append("--expanded-scenes")
            if not shaders:
                cmd.append("--without-shaders")
            # Each stage has its own deadline. Keep teardown in the same
            # process so timeouts unwind game processes before releasing the GPU.
            release_fps_benchmark.main(cmd)
            summary_path = artifact_root / (tag + "-evidence") / "summary.json"
            summary[name] = json.loads(summary_path.read_text(encoding="utf-8"))
            arm = summary[name]
            if (arm["resolution"] != f"{width}x{height}" or bool(arm["shader"]) != shaders
                    or arm["expandedScenes"] != (not args.screening)
                    or len(arm["rounds"]) != (1 if args.screening else 3)):
                raise ValueError(f"Unexpected benchmark configuration for {tag}")
            evidence_paths[name] = str(summary_path.relative_to(ROOT))
        pair = pair_report(summary["baseline"], summary["candidate"], candidate_sha)
        pair["armOrder"] = [key for key, _, _ in arms]
        pair["staticCaptureComparison"] = compare_static_captures(summary["baseline"], summary["candidate"])
        pair["summaries"] = evidence_paths
        results.append(pair)
        write_report(output_file, report)
    problems = evaluate(results)
    report["status"] = "FAIL" if problems else ("SCREEN_PASS" if args.screening else "PASS")
    report["performanceProblems"] = problems
    write_report(output_file, report)
    if problems:
        raise RuntimeError("Release performance gate failed: " + "; ".join(problems))


if __name__ == "__main__":
    main()
