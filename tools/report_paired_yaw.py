"""Audit completed 1080p release and reuse trials, retaining rejected pairs."""
from pathlib import Path
import argparse
import json
import statistics as stats
from PIL import Image, ImageChops, ImageStat
from release_fps_benchmark import CASES, validate_frame_pass_cadence
from tail_crop_ci import assert_stable_pair, fps_values, UnstableBenchmarkError

BASE = "45d185f271f39b6145901373f573cd7ab2485b88ba175e681921b9138f43888e"
RUNS = Path(__file__).resolve().parents[1] / "forge-1.20.1" / "run"


def change(old, new):
    return round(100 * (new / old - 1), 3)


def image_delta(paths, scene):
    # Same regions and 32px sliding windows as tail_crop_ci. Keep the numbers
    # even when an image fails so that a local artifact remains diagnosable.
    images = []
    for path in paths:
        with Image.open(path / f"scene-{scene}.png") as im:
            if im.size != (1920, 1080):
                raise ValueError("Wrong capture size")
            images.append(im.convert("RGB"))
    bounds = (576, 216, 1344, 864) if scene == 8 else (384, 108, 1536, 972)
    diff = ImageChops.difference(*images).crop(bounds)
    mean = sum(ImageStat.Stat(diff).mean)/3
    peak = max(sum(ImageStat.Stat(diff.crop((x,y,x+32,y+32))).mean)/3
               for y in range(0, diff.height-31, 16) for x in range(0, diff.width-31, 16))
    return dict(mean=round(mean, 5), peak32=round(peak, 5), passed=mean < 1 and peak < 5)


def load_run(tag, digest):
    if not tag.startswith("fps-") or any(c not in "abcdefghijklmnopqrstuvwxyz0123456789-" for c in tag):
        raise ValueError("Invalid run name")
    evidence = RUNS / (tag + "-evidence")
    client = RUNS / (tag + "-client")
    raw = client / "fps-evidence"
    data = json.loads((evidence / "summary.json").read_text())
    mode = data["pairedYaw"]
    if mode not in ("release","reuse") or data["inputJarSha256"] != (BASE if mode=="release" else digest):
        raise ValueError("Unexpected input binary")
    if data["resolution"] != "1920x1080" or not data["shaderSha256"] or len(data["rounds"]) != 1:
        raise ValueError("Expected one 1080p shader round")
    if mode == "reuse" and (client/"config/simplymirrors.properties").read_text().splitlines() != [
            "cache=true","reproject=true","lod=false","hybrid=false"]:
        raise ValueError("Unexpected profile")
    env = {k:data[k] for k in ("resolution","nativeGpu","modBranch","minecraft","loader","shader","shaderSha256")}
    results = {}
    for number, name in CASES:
        row = json.loads((raw / f"scene-{number}.json").read_text())
        validate_frame_pass_cadence(row, number)
        if row["glError"] or row["windowIconified"] or not row["shaderActive"]:
            raise ValueError("Invalid renderer state")
        if mode == "reuse" and number != 7:
            if row["hybridFrames"] or row["turnHits" if number==9 else "staticHits"] <= 0:
                raise ValueError("Reuse inactive or wrong profile")
        results[name] = {k:row[k] for k in ("samples","averageFps","p50FrameMs","p95FrameMs",
            "p99FrameMs","staticHits","turnHits","hybridFrames","glError","reflectionPasses") if k in row}
        stage = data["stages"][name]
        if any(row[k] != stage[m] for k, m in (
                ("averageFps", "medianAvgFps"), ("p95FrameMs", "medianP95FrameMs"),
                ("p99FrameMs", "medianP99FrameMs"), ("p50FrameMs", "medianP50FrameMs"))):
            raise ValueError("Scene and summary differ")
    return env, mode, raw, data, results


def audit(tags, digest):
    if len(tags)%2 or not tags or len(set(tags))!=len(tags) or digest==BASE:
        raise ValueError("Expected distinct, ordered pairs")
    accepted, pairs = [], []
    environment = None
    for i in range(0,len(tags),2):
        arms = {}
        for tag in tags[i:i+2]:
            env, mode, raw, summary, results = load_run(tag,digest)
            environment = environment or env
            if env != environment:
                raise ValueError("Environment changed")
            arms[mode] = (raw,summary,results)
        if list(arms) != (["release","reuse"] if i%4==0 else ["reuse","release"]):
            raise ValueError("Expected alternating release/reuse pairs")
        a, b = arms["release"], arms["reuse"]
        images = {name:image_delta([a[0],b[0]],number) for number,name in CASES if number!=7}
        difference = {name:{k:change(a[2][name][k],b[2][name][k])
                             for k in ("averageFps","p95FrameMs","p99FrameMs")} for _,name in CASES}
        bad_images = [name for name, image in images.items() if not image["passed"]]
        reason = "Image mismatch: " + ", ".join(bad_images) if bad_images else None
        try:
            assert_stable_pair(a[1],b[1],accepted)
        except UnstableBenchmarkError as exc:
            reason = f"{reason}. {exc}" if reason else str(exc)
        if not reason:
            accepted.append(dict(control=fps_values(a[1]),trial=fps_values(b[1])))
        pairs.append(dict(order=list(arms), release=a[2], reuse=b[2], changePct=difference,
                          instability=reason, images=images))
    stable = [pair for pair in pairs if not pair["instability"]]
    if not stable:
        return dict(environment=environment, releaseSha256=BASE, candidateSha256=digest,
                    stablePairs=0, pairs=pairs, stableMedians={})
    medians = {}
    for _, name in CASES:
        medians[name] = {}
        for key in ("averageFps","p95FrameMs","p99FrameMs"):
            release, reuse = (stats.median(p[arm][name][key] for p in stable)
                              for arm in ("release","reuse"))
            medians[name][key] = dict(release=release,reuse=reuse,
                changePct=change(release,reuse),
                medianPairChangePct=stats.median(p["changePct"][name][key] for p in stable))
    return dict(environment=environment,releaseSha256=BASE,candidateSha256=digest,
                stablePairs=len(stable),pairs=pairs,stableMedians=medians)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("digest")
    parser.add_argument("tags",nargs="+")
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    result=audit(args.tags,args.digest)
    args.output.write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
    for pair in result["pairs"]:
        print(pair["instability"],pair["changePct"],pair["images"])
    if any(not img["passed"] for pair in result["pairs"] for img in pair["images"].values()):
        raise SystemExit("Image mismatch. Inspect captures before interpreting throughput.")
    if result["stablePairs"] < 3:
        raise SystemExit("Insufficient stable pairs for qualification.")
