#!/usr/bin/env python3
"""Real-GPU Minecraft FPS comparison: pinned Complementary + Oculus/Embeddium.

Run only from a disposable checkout on the reviewed native interactive
graphics worker. Inherit its restricted private desktop; never broker a
normal user's token or launch in service-only Session 0.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
import statistics
from pathlib import Path
import shutil
import subprocess
import sys
import time

from gpu_lane import exclusive_graphics_lane
from image_pixels import flattened_pixels
from benchmark_cleanup import owned_gradle_server_wrapper_pids
from shader_stack import prepare, install_pack
from visual_smoke import Rcon, fixture, free_port, scene_file

ROOT = Path(__file__).resolve().parents[1]
CASES = [(7, "no-mirror"), (8, "one-mirror"), (9, "nine-coplanar-mirrors")]
EXPANDED_CASES = CASES + [(4, "four-independent-planes"), (5, "moving-camera-and-entity")]
PASSES = {7: 0, 8: 1, 9: 1, 4: 4, 5: 1}


def prepare_actor_datapack(server_dir: Path) -> None:
    # Deterministic server-tick motion; no per-frame remote requests or player data.
    pack = server_dir / "fps-visual-world" / "datapacks" / "benchmark_actor"
    pack.mkdir(parents=True)
    (pack / "pack.mcmeta").write_text(json.dumps(
        {"pack": {"pack_format": 15, "description": "Disposable mirror benchmark actor"}}))
    tags = pack / "data" / "minecraft" / "tags" / "functions"
    tags.mkdir(parents=True)
    (tags / "tick.json").write_text(json.dumps({"values": ["mirror_bench:tick"]}))
    funcs = pack / "data" / "mirror_bench" / "functions"
    funcs.mkdir(parents=True)
    (funcs / "tick.mcfunction").write_text(
        "execute as @e[tag=mirror_bench_actor] run scoreboard players add @s mirr_bench 1\n"
        "execute as @e[tag=mirror_bench_actor,scores={mirr_bench=..19}] at @s run tp @s ~0.075 ~ ~\n"
        "execute as @e[tag=mirror_bench_actor,scores={mirr_bench=20..39}] at @s run tp @s ~-0.075 ~ ~\n"
        "scoreboard players set @e[tag=mirror_bench_actor,scores={mirr_bench=39..}] mirr_bench -1\n",
        encoding="utf-8",
    )


def start_private_graphics_client(command: list[str], work: Path, log_path: Path,
                                  java_home: str, gpu_profile: bool = False,
                                  coverage_scissor: bool = True,
                                  java_tool_options: str | None = None,
                                  launch_environment: dict[str, str] | None = None) -> subprocess.Popen:
    """Launch directly under the verified restricted Windows graphics worker.

    Never query an interactive user's WTS token or use CreateProcessAsUser.
    The Jenkins graphics worker already owns its private desktop.
    """
    if os.name != "nt" or os.environ.get("CI_GRAPHICS_AGENT") != "1":
        raise RuntimeError("Real GPU benchmark requires the reviewed native Windows graphics agent")
    if not Path(java_home, "bin", "java.exe").is_file():
        raise RuntimeError("Verified Java home is missing")
    env = os.environ.copy()
    if launch_environment and not set(launch_environment).issubset({"MOD_CLASSES", "MCP_MAPPINGS"}):
        raise ValueError("Unexpected protected visual launch environment")
    env.update(launch_environment or {})
    env["JAVA_HOME"] = java_home
    env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")
    env["JAVA_TOOL_OPTIONS"] = (java_tool_options if java_tool_options is not None else
        "-Dsimplymirrors.fpsBenchmark=true -Dsimplymirrors.fpsOffscreen=true" +
        (" -Dsimplymirrors.gpuProfile=true" if gpu_profile else "") +
        (" -Dsimplymirrors.coverageScissor=false" if not coverage_scissor else ""))
    with log_path.open("wb") as stream:
        return subprocess.Popen(command, cwd=work, env=env, stdout=stream,
                                stderr=subprocess.STDOUT,
                                creationflags=subprocess.CREATE_NO_WINDOW)


def stop_tree(pid: int):
    if pid:
        subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                       check=False)


def cleanup_owned_gradle_servers(work: Path, run_name: str):
    # The gracefully issued RCON 'stop' may leave cmd.exe/GradleWrapperMain
    # children alive. Kill ONLY the process trees tagged with this run's unique
    # Gradle -PvisualRunName property, then assert that none remain.
    stale = owned_gradle_server_wrapper_pids(work, run_name)
    for pid in stale:
        print("FPS_CLEANUP owned test wrapper PID=" + str(pid), flush=True)
        stop_tree(pid)
    remaining = owned_gradle_server_wrapper_pids(work, run_name)
    if remaining:
        raise RuntimeError("Benchmark-owned server wrappers leaked: " + str(remaining))


def client_join_diagnostics(client: Path, server: Path) -> str:
    # Detached Windows JVMs may not write to redirected stdout. Preserve each
    # game's own log and the benchmark mixin's bounded startup state transitions.
    sources = (
        ("client startup", client / "visual-evidence" / "startup-states.log"),
        ("client log", client / "logs" / "latest.log"),
        ("server log", server / "logs" / "latest.log"),
    )
    evidence = []
    for name, path in sources:
        try:
            with path.open("rb") as stream:
                stream.seek(max(0, path.stat().st_size - 4000))
                content = stream.read(4000).decode("utf-8", errors="replace").strip()
        except OSError:
            content = ""
        evidence.append(f"{name}: {content or '[not recorded]'}")
    return "\n".join(evidence)


def use_noninteractive_forge_warnings(client: Path) -> None:
    # Forge's native option logs warnings but still stops on ModLoadingException.
    # Apply symmetrically to both disposable binary arms, never a user config.
    config = client / "config"
    config.mkdir(exist_ok=True)
    with (config / "forge-client.toml").open("x", encoding="utf-8") as stream:
        stream.write("[client]\nshowLoadWarnings = false\n")


def binary_forge_loading_error(client: Path) -> bool:
    path = client / "visual-evidence" / "startup-states.log"
    try:
        with path.open("rb") as stream:
            stream.seek(max(0, path.stat().st_size - 4000))
            states = stream.read(4000).splitlines()
    except OSError:
        return False
    return bool(states and states[-1] ==
                b"quick-play screen=net.minecraftforge.client.gui.LoadingErrorScreen overlay=none")


def wait_result(path: Path, client_process: subprocess.Popen, client_log: Path, deadline_s: int):
    until = time.monotonic() + deadline_s
    while time.monotonic() < until:
        if path.is_file():
            return json.loads(path.read_text(encoding="utf-8"))
        exit_code = client_process.poll()
        if exit_code is not None:
            log = client_log.read_text(errors="replace")[-7000:] if client_log.exists() else ""
            raise RuntimeError(f"Client exited {exit_code} before {path.name}:\n{log}")
        time.sleep(.6)
    log = client_log.read_text(errors="replace")[-7000:] if client_log.exists() else ""
    raise TimeoutError(f"Timed out waiting for {path}:\n{log}")


def validate_frame_pass_cadence(result, expected_scene=None):
    """Reject fast-but-missing reflection frames, including sparse dropouts."""
    scene = result["scenario"]
    if expected_scene is not None and scene != expected_scene:
        raise AssertionError(f"Expected scene {expected_scene}, got {scene}")
    if scene % 10 not in PASSES:
        raise AssertionError(f"Unexpected FPS scene {scene}")
    samples = result["samples"]
    intervals = result["frameIntervalsNs"]
    passes = result["passesPerFrame"]
    if (samples < 30 or len(intervals) != samples or len(passes) != samples
            or any(type(x) is not int or x <= 0 for x in intervals)):
        raise AssertionError(f"Malformed per-frame FPS evidence: {scene}")
    expected = PASSES[scene % 10]
    for i, count in enumerate(passes):
        if type(count) is not int or count != expected:
            raise AssertionError(
                f"Scene {scene} frame {i} rendered {count!r} reflection passes; expected {expected}")
    if sum(passes) != result["reflectionPasses"]:
        raise AssertionError(f"Reflection total disagrees with frame evidence: {scene}")


def require_command(rcon: Rcon, command: str):
    reply = rcon.command(command)
    if any(e in reply for e in ["Unknown", "Incorrect", "too many blocks", "Too many blocks"]):
        raise RuntimeError(f"Fixture command failed: {command}: {reply}")
    return reply


def system_gpu(evidence: Path, stage: str):
    nvsmi = shutil.which("nvidia-smi")
    if not nvsmi:
        return
    p = subprocess.run([nvsmi,
                        "--query-gpu=name,driver_version,memory.used,utilization.gpu,temperature.gpu",
                        "--format=csv,noheader,nounits"],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                       timeout=20, check=False)
    (evidence / f"gpu-{stage}.txt").write_text(p.stdout or p.stderr,
                                                encoding="utf-8")


def binary_input(path: Path, expected_hash: str) -> tuple[Path, str]:
    path = path.resolve(strict=True)
    if not path.is_file() or path.suffix.lower() != ".jar" or path.name.endswith("-sources.jar"):
        raise ValueError("Input must be a production JAR")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if digest != expected_hash.lower():
        raise ValueError(f"Input JAR SHA-256 mismatch: {path.name}, got {digest}")
    return path, digest


def freeze_java_plan(plan_path: Path, run_dir: Path, module: Path, role: str) -> dict:
    """Keep role-specific Loom launch state before the next Gradle configuration.

    The dev-launcher regenerates project-local config paths with the next
    dependency graph. Snapshot its generated text/argfiles, never dependency
    bytes or ambient environment, so the shader client cannot mutate the
    shader-free server's launch options.
    """
    plan = json.loads(plan_path.read_text(encoding="utf-8"))
    args, options = plan.get("args"), plan.get("jvmArgs")
    if (plan.get("role") != role or Path(plan["launchDir"]).resolve() != run_dir.resolve()
            or plan.get("mainClass") != "dev.architectury.transformer.TransformerRuntime"
            or not all(isinstance(v, list) and all(type(x) is str for x in v)
                       for v in (args, options))
            or not isinstance(plan.get("environment"), dict)
            or not set(plan["environment"]).issubset({"MOD_CLASSES", "MCP_MAPPINGS"})):
        raise ValueError("Malformed Forge binary visual launch plan")
    java = Path(plan["java"]).resolve(strict=True)
    if java.name.lower() != "java.exe":
        raise ValueError("Expected exact Forge Java toolchain executable")
    classpath = Path(plan["classpathArgFile"]).resolve(strict=True)
    if options.count("@" + plan["classpathArgFile"]) != 1:
        raise ValueError("Missing exact Loom role classpath")
    scope = module.resolve()
    files = {classpath: run_dir / "loom-classpath.args"}
    project_text = (
        (".gradle/loom-cache/launch.cfg", "loom-launch.cfg"),
        (".gradle/loom-cache/forge_minecraft_classpath.txt", "forge-legacy-classpath.txt"),
        (".gradle/loom-cache/remapClasspath.txt", "loom-remap-classpath.txt"),
        (".gradle/loom-cache/log4j.xml", "loom-log4j.xml"),
        (".gradle/architectury/.main_class", "architectury-main.txt"),
        (".gradle/architectury/.properties", "architectury.properties"),
        (".gradle/architectury/.transforms", "architectury-transforms.txt"),
    )
    for relative, name in project_text:
        files[(module / relative).resolve(strict=True)] = run_dir / name
    if any(not a.is_relative_to(scope) or not a.is_file() or a.stat().st_size > 2 * 1024 * 1024
           for a in files):
        raise ValueError("Forge launch config escaped its owned module or size bound")

    def rewrite(text):
        for original, target in files.items():
            source_java = str(original).replace("\\", "\\\\")
            target_java = str(target).replace("\\", "\\\\")
            text = text.replace(source_java, target_java)
            text = text.replace(str(original), str(target))
            text = text.replace(original.as_posix(), target.as_posix())
        return text

    for source, target in files.items():
        # Loom and Architectury may write embedded Windows-native paths and
        # explicit text escapes; use byte-stable newline handling.
        with target.open("x", newline="", encoding="utf-8") as stream:
            stream.write(rewrite(source.read_bytes().decode("utf-8")))
    rewritten = [rewrite(arg) for arg in options]
    configured_heap = "-Xmx2048m" if role == "client" else "-Xmx1024m"
    if [arg for arg in rewritten if arg.startswith("-Xmx")] != [configured_heap]:
        raise ValueError("Forge visual launch changed the reviewed game heap")
    return {"command": [str(java), *rewritten, plan["mainClass"], *args],
            "environment": {k: rewrite(str(v)) for k, v in plan["environment"].items()}}


def paired_quick_play(command: list[str], port: int) -> list[str]:
    """Use Minecraft's own post-load join for the disposable Forge client."""
    if type(port) is not int or not 1 <= port <= 65535:
        raise ValueError("Invalid local benchmark port")
    if any(arg.startswith("--quickPlay") for arg in command):
        raise ValueError("Unexpected alternate Quick Play route in the frozen launch plan")
    return [*command, "--quickPlayMultiplayer", f"127.0.0.1:{port}"]


def prepare_binary_launch(base: list[str], root: Path, module: Path, run_dir: Path, evidence: Path,
                          env: dict[str, str], role: str, shader_stack: str) -> dict:
    plan = run_dir / "native-launch.json"
    task = ":forge-1.20.1:runVisual" + role.capitalize()
    log = evidence / f"gradle-{role}-prepare.log"
    with log.open("w", encoding="utf-8") as stream:
        prep = subprocess.Popen(
            base + [f"-PvisualExportLaunch={plan}", f"-PmirrorsShaderStack={shader_stack}", task],
            cwd=root, stdout=stream, stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW, env=env)
        try:
            code = prep.wait(timeout=600)
        except BaseException:
            stop_tree(prep.pid)
            raise
    if code != 0:
        raise RuntimeError("Forge launcher preparation failed: " + log.read_text(errors="replace")[-8000:])
    return freeze_java_plan(plan, run_dir, module, role)


def window_options(width: int, height: int) -> str:
    return (f"-Dsimplymirrors.fpsExpectedWidth={width} "
            f"-Dsimplymirrors.fpsExpectedHeight={height}")


def changed_pixels(delta) -> int:
    return sum(max(pixel) > 20 for pixel in flattened_pixels(delta))


def main(argv=None):
    with exclusive_graphics_lane():
        return run_benchmark(argv)


PROFILE_KEYS = ("cache", "reproject", "lod", "hybrid")
PROFILES = ((), ("cache", "reproject"), ("lod",), ("hybrid",), PROFILE_KEYS)


def profile_settings(enabled):
    # Missing keys would inherit the defaults of whichever binary is under test.
    return "".join(f"{key}={str(key in enabled).lower()}\n" for key in PROFILE_KEYS)


def run_benchmark(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", choices=["forge-1.20.1"], default="forge-1.20.1")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=720)
    parser.add_argument("--shader-cache", type=Path, required=True)
    parser.add_argument("--java-home", default=r"C:\Program Files\Java\jdk-21")
    parser.add_argument("--run-name", default="fps-" + str(int(time.time())))
    parser.add_argument("--rounds", type=int, default=1, help="1-5 alternating trial rounds")
    parser.add_argument("--profile-gpu", action="store_true", help="Enable asynchronous GPU timestamp stage profiling")
    parser.add_argument("--disable-coverage-scissor", action="store_true", help="Control run with coverage optimization disabled")
    parser.add_argument("--input-mod-jar", type=Path, help="Use a production binary instead of checkout runtime sources")
    parser.add_argument("--input-mod-sha256", help="Expected published/attested SHA-256 for the input JAR")
    parser.add_argument("--expanded-scenes", action="store_true", help="Include independent planes and moving camera/actor")
    parser.add_argument("--without-shaders", action="store_true", help="Probe the matching vanilla renderer fixture")
    parser.add_argument("--research-matrix", action="store_true",
                        help="Experimental binary screen with short windows and rotating nine-tile camera")
    parser.add_argument("--paired-yaw", choices=["release","reuse"],
                        help="1080p/r12 fixed-eye comparison using a production binary")
    args = parser.parse_args(argv)
    if args.paired_yaw and (args.research_matrix or args.expanded_scenes or not args.input_mod_jar
                            or (args.width,args.height)!=(1920,1080) or args.without_shaders):
        parser.error("Paired yaw requires a 1080p shader binary run with its own scene set")
    profiles = PROFILES
    if args.research_matrix:
        if not args.input_mod_jar or args.expanded_scenes:
            parser.error("Research matrix requires a candidate JAR and its own scene set")
        args.rounds = len(profiles)
    if bool(args.input_mod_jar) != bool(args.input_mod_sha256):
        parser.error("Supply both --input-mod-jar and --input-mod-sha256")
    cases = EXPANDED_CASES if args.expanded_scenes else CASES
    input_jar = binary_input(args.input_mod_jar, args.input_mod_sha256) if args.input_mod_jar else None
    if os.name != "nt" or os.environ.get("CI_GRAPHICS_AGENT") != "1":
        parser.error("Require the restricted native Windows graphics agent before starting any process")
    if not 1 <= args.rounds <= 5:
        parser.error("--rounds must be in [1, 5]")
    if not (640 <= args.width <= 2560 and 360 <= args.height <= 1440):
        parser.error("Unsupported benchmark viewport")
    if not __import__("re").fullmatch(r"fps-[a-z0-9-]+", args.run_name):
        parser.error("Benchmark run name must start with fps- and be alphanumeric/hyphen")
    root = ROOT
    module = root / args.target
    client = module / "run" / f"{args.run_name}-client"
    server_dir = module / "run" / f"{args.run_name}-server"
    evidence = module / "run" / f"{args.run_name}-evidence"
    for path in (client, server_dir, evidence):
        path.mkdir(parents=True, exist_ok=False)
    if not (root / "gradlew.bat").is_file():
        raise RuntimeError("Run from an isolated Simply Mirrors checkout")
    server = None
    client_process = None
    rcon = None
    success = False
    try:
        if args.research_matrix:
            (client / "reflection-research.flag").touch()
            (client / "config").mkdir(exist_ok=True)
        if args.paired_yaw:
            (client / "paired-yaw.flag").touch()
            if args.paired_yaw == "reuse":
                (client / "paired-reuse.flag").touch()
                (client / "config").mkdir(exist_ok=True)
                (client / "config" / "simplymirrors.properties").write_text(
                    profile_settings(("cache", "reproject")), encoding="ascii")
        pack = None
        if not args.without_shaders:
            _, pack = prepare(args.target, args.shader_cache.resolve())
            install_pack(client, pack, loader="forge")
        (client / "options.txt").write_text(
            f"renderDistance:{12 if args.paired_yaw else 4}\nmaxFps:260\nenableVsync:false\n"
            "pauseOnLostFocus:false\nfullscreen:false\n"
            "graphicsMode:0\n", encoding="utf-8")
        if input_jar is not None:
            use_noninteractive_forge_warnings(client)
        port = free_port()
        rcon_port = free_port()
        if args.expanded_scenes:
            prepare_actor_datapack(server_dir)
        (server_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        properties = {
            "server-ip": "127.0.0.1",
            "server-port": port,
            "enable-rcon": "true",
            "rcon.port": rcon_port,
            "rcon.password": "simply-mirrors-disposable-test",
            "online-mode": "false",
            "gamemode": "creative",
            "force-gamemode": "true",
            "allow-flight": "true",
            "spawn-protection": 0,
            "view-distance": 12 if args.paired_yaw else 4,
            "simulation-distance": 4,
            "level-name": "fps-visual-world",
            "level-type": "minecraft:flat",
            "max-players": 2,
            "max-tick-time": -1,
        }
        if args.paired_yaw:
            properties["level-seed"] = 270014
        (server_dir / "server.properties").write_text(
            "".join(f"{key}={value}\n" for key, value in properties.items()),
            encoding="utf-8")
        scene_file(client, -1)
        options = [
            f"-Ptarget={args.target}",
            "-PvisualTest", "-PreleaseBenchmark",
            "-PvisualMc=1.20.1",
            "-PvisualLoader=forge",
            f"-PvisualPort={port}",
            f"-PvisualRunName={args.run_name}",
            f"-PvisualWidth={args.width}",
            f"-PvisualHeight={args.height}",
            "--no-daemon", "--console=plain", "--max-workers=2",
            "-Dorg.gradle.jvmargs=-Xmx1024m",
        ]
        gradle = str(root / "gradlew.bat")
        base = [gradle] + options
        if input_jar is not None:
            base.append("-PvisualInputJar=" + str(input_jar[0]))
        server_log = evidence / "server.log"
        client_log = evidence / "client.log"
        env = os.environ.copy()
        env["JAVA_HOME"] = args.java_home
        env.setdefault("GRADLE_USER_HOME", r"D:\DevCaches\.gradle")
        env["PATH"] = str(Path(args.java_home) / "bin") + os.pathsep + env.get("PATH", "")
        shader_stack = "off" if args.without_shaders else str(args.shader_cache.resolve())
        server_plan = client_plan = None
        if input_jar is not None:
            # Gradle configures and validates each graph serially, then exits.
            # Only the two game JVMs run at the same time under the GPU lease.
            server_plan = prepare_binary_launch(base, root, module, server_dir, evidence, env, "server", "off")
            client_plan = prepare_binary_launch(base, root, module, client, evidence, env, "client", shader_stack)
            cleanup_owned_gradle_servers(root, args.run_name)
            recorded = {}
            for role, plan, directory in (("server", server_plan, server_dir), ("client", client_plan, client)):
                recorded[role] = {
                    "launcher": Path(plan["command"][0]).name,
                    "heap": [arg for arg in plan["command"] if arg.startswith("-Xmx")],
                    "environmentKeys": sorted(plan["environment"]),
                    "workingDirectory": directory.name,
                    "classpathArgSha256": hashlib.sha256((directory / "loom-classpath.args").read_bytes()).hexdigest(),
                }
            (evidence / "binary-launch.json").write_text(json.dumps(recorded, indent=2) + "\n", encoding="utf-8")
            print("FPS_STAGE binary launch plans ready; no Gradle runtime daemons", flush=True)
        server_command = (server_plan["command"] if server_plan else
                          base + ["-PmirrorsShaderStack=off", ":forge-1.20.1:runVisualServer"])
        server_env = {**env, **server_plan["environment"]} if server_plan else env
        with server_log.open("w", encoding="utf-8") as stream:
            server = subprocess.Popen(
                server_command, cwd=server_dir if server_plan else root, stdout=stream,
                stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW, env=server_env)
        print("FPS_STAGE server starting", flush=True)
        until = time.monotonic() + 600
        while time.monotonic() < until:
            if server.poll() is not None:
                raise RuntimeError("Server exited:\n" + server_log.read_text(errors="replace")[-9000:])
            try:
                rcon = Rcon(rcon_port)
                break
            except (OSError, ConnectionError):
                time.sleep(.7)
        if rcon is None:
            raise TimeoutError("Dedicated server did not start:\n" +
                               server_log.read_text(errors="replace")[-6000:])
        for command in [
                "gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                "time set noon", "weather clear", "setworldspawn 0 65 -4",
                "forceload add -16 -16 16 16",
                "fill -12 53 -12 12 53 12 stone",
        ]:
            require_command(rcon, command)
        for command in fixture(0, enclosed=True):
            if "simply_mirrors:mirror" in command:
                command = command.replace("simply_mirrors:mirror[facing=north]",
                                          "white_concrete")
            require_command(rcon, command)
        if args.expanded_scenes:
            require_command(rcon, "scoreboard objectives add mirr_bench dummy")
        system_gpu(evidence, "before")
        jvm = ("-Dsimplymirrors.fpsBenchmark=true -Dsimplymirrors.fpsOffscreen=true "
               + window_options(args.width, args.height)
               + (" -Dsimplymirrors.fpsWithoutShaders=true" if args.without_shaders else "")
               + (" -Dsimplymirrors.gpuProfile=true" if args.profile_gpu else "")
               + (" -Dsimplymirrors.coverageScissor=false" if args.disable_coverage_scissor else ""))
        if client_plan:
            client_command = paired_quick_play(client_plan["command"], port)
            jvm += " -Dsimplymirrors.benchmarkQuickPlay=true"
        else:
            client_command = base + ["-PmirrorsShaderStack=" + shader_stack, ":forge-1.20.1:runVisualClient"]
        client_process = start_private_graphics_client(
            client_command, client if client_plan else root, client_log, args.java_home,
            args.profile_gpu, not args.disable_coverage_scissor, java_tool_options=jvm,
            launch_environment=client_plan["environment"] if client_plan else None)
        print("FPS_STAGE client launched private-GPU PID=" + str(client_process.pid), flush=True)
        # RCON accepts the teleport only after an actual client has joined.
        joined = False
        until = time.monotonic() + 600
        while time.monotonic() < until:
            if client_process.poll() is not None:
                raise RuntimeError("Client exited before joining the local test server:\n" +
                                   client_join_diagnostics(client, server_dir))
            if client_plan and binary_forge_loading_error(client):
                raise RuntimeError("Forge stopped loading the binary benchmark client:\n" +
                                   client_join_diagnostics(client, server_dir))
            response = rcon.command("tp @a 0.5 65 -3.5 0 0")
            if "Teleported" in response:
                joined = True
                break
            time.sleep(1)
        if not joined:
            raise TimeoutError("Minecraft graphical client did not join the local server:\n" +
                               client_join_diagnostics(client, server_dir))
        if input_jar is not None:
            # Diagnostic snapshot before the timed windows, not a claim about
            # per-process VRAM or total peak usage. A protected host still
            # enforces the real combined Job Object throughout.
            try:
                import psutil
                footprint = {}
                for role, game in (("server", server), ("client", client_process)):
                    memory = psutil.Process(game.pid).memory_info()
                    footprint[role] = {"workingSetBytes": memory.rss,
                                       "privateCommitBytes": getattr(memory, "private", None)}
                (evidence / "game-process-memory-at-join.json").write_text(
                    json.dumps(footprint, indent=2) + "\n", encoding="utf-8")
            except Exception as exc:  # Observation is optional; do not mask the renderer gate.
                print("FPS_DIAGNOSTIC_PROCESS_MEMORY_UNAVAILABLE " + type(exc).__name__, flush=True)
        results = []
        for round_index in range(args.rounds):
            if args.research_matrix:
                profile = profiles[round_index]
                (client / "config" / "simplymirrors.properties").write_text(
                    profile_settings(profile), encoding="ascii")
                print("RESEARCH_PROFILE", profile, flush=True)
            order = cases if round_index % 2 == 0 else list(reversed(cases))
            for kind, label in order:
                number = (round_index + int(args.expanded_scenes)) * 10 + kind
                # Restore an equivalent white surface, then install this trial's mirror
                # topology. The camera is constant and the shader never reloads.
                for x in range(-1, 2):
                    for y in range(65, 68):
                        require_command(rcon, f"setblock {x} {y} 0 white_concrete")
                if args.expanded_scenes:
                    require_command(rcon, "setblock 1 66 -1 air")
                    require_command(rcon, "kill @e[tag=mirror_bench_actor]")
                if kind == 4:
                    require_command(rcon, "setblock -1 66 0 simply_mirrors:mirror[facing=north]")
                    require_command(rcon, "setblock 1 66 -1 simply_mirrors:mirror[facing=north]")
                if kind == 8:
                    require_command(rcon, "setblock 0 66 0 simply_mirrors:mirror[facing=north]")
                elif kind in (5, 9):
                    for x in range(-1, 2):
                        for y in range(65, 68):
                            require_command(rcon, f"setblock {x} {y} 0 simply_mirrors:mirror[facing=north]")
                if kind == 5:
                    require_command(rcon, 'summon minecraft:armor_stand -1 65 -6 {Tags:["mirror_bench_actor"],NoGravity:1b,ShowArms:1b,Invulnerable:1b}')
                    first = require_command(rcon, "data get entity @e[tag=mirror_bench_actor,limit=1] Pos")
                    time.sleep(0.37)
                    second = require_command(rcon, "data get entity @e[tag=mirror_bench_actor,limit=1] Pos")
                    if first == second or "data:" not in first or "data:" not in second:
                        raise RuntimeError("Fixture actor did not move under the installed tick function")
                scene_file(client, number)
                print(f"FPS_STAGE round={round_index} measuring {label}", flush=True)
                result = wait_result(client / "fps-evidence" / f"scene-{number}.json",
                                     client_process, client_log, 240)
                validate_frame_pass_cadence(result, number)
                if result["shaderActive"] is args.without_shaders or result["windowIconified"] or result["glError"] != 0:
                    raise RuntimeError("Invalid game/shader/GL measurement " + str(result))
                if result["resolution"] != f"{args.width}x{args.height}":
                    raise RuntimeError("Unexpected framebuffer dimensions: " + result["resolution"])
                if "NVIDIA" not in result["glVendor"]:
                    raise RuntimeError("Hardware GPU not confirmed: " + result["glVendor"])
                if input_jar is not None and input_jar[0].stem not in result["rendererSource"]:
                    raise RuntimeError("Loaded MirrorRenderer did not originate from the remapped input JAR")
                if args.paired_yaw=="reuse" and kind in (8,9):
                    counter="staticHits" if kind==8 else "turnHits"
                    if result[counter]<=0 or result["hybridFrames"]!=0:
                        raise AssertionError(f"Unexpected optimization activation for {label}")
                result["label"] = label
                result["round"] = round_index
                results.append(result)
                system_gpu(evidence, f"{label}-round-{round_index}")
                print(f"FPS_RESULT round={round_index} {label} avgFPS={result['averageFps']:.2f} "
                      f"p95ms={result['p95FrameMs']:.2f} passes={result['reflectionPasses']}",
                      flush=True)
        scene_file(client, 6)
        until = time.monotonic() + 90
        while time.monotonic() < until and client_process.poll() is None:
            time.sleep(.5)
        if client_process.poll() != 0:
            raise RuntimeError("Client did not exit cleanly after measurement")
        # A/B comparisons use same-round baselines, not a single cold first trial.
        # Validate the actual framebuffer contents, not just completed render passes.
        from PIL import Image, ImageChops
        from visual_smoke import image_check
        checks = {}
        for round_index in range(args.rounds):
            offset = (round_index + int(args.expanded_scenes)) * 10
            base_image = client / "fps-evidence" / f"scene-{offset+7}.png"
            one_image = client / "fps-evidence" / f"scene-{offset+8}.png"
            nine_image = client / "fps-evidence" / f"scene-{offset+9}.png"
            nine_colors = image_check(nine_image, shaders=not args.without_shaders)
            with Image.open(base_image) as original, Image.open(one_image) as reflection:
                a = original.convert("RGB")
                b = reflection.convert("RGB")
                if a.size != b.size:
                    raise AssertionError("Single-mirror image resolution changed")
                region = (int(a.width*.35), int(a.height*.25),
                          int(a.width*.65), int(a.height*.75))
                difference = ImageChops.difference(a.crop(region), b.crop(region))
                changed = changed_pixels(difference)
                if changed < 1500:
                    raise AssertionError("One mirror did not change enough actual framebuffer pixels: " + str(changed))
            checks[str(round_index)] = {"singleMirrorChangedPixels": changed,
                                        "nineMirrorColorMarkers": nine_colors}
            if args.research_matrix:
                # The wall remains green even if the entity renderer uses a wrong viewport.
                # Compare the player against the full-resolution first round.
                from PIL import ImageStat
                with Image.open(client / "fps-evidence" / "scene-8.png") as reference:
                    box = tuple(round(v * extent) for v, extent in zip(
                        (625/1280,345/720,655/1280,418/720), (a.width,a.height,a.width,a.height)))
                    delta = ImageChops.difference(reference.convert("RGB").crop(box), b.crop(box))
                    player_error = sum(ImageStat.Stat(delta).mean) / 3
                    if player_error > 8:
                        raise AssertionError(f"Player changed in single mirror, round {round_index}: {player_error:.2f}")
                    checks[str(round_index)]["playerMeanError"] = round(player_error, 3)
            if args.expanded_scenes:
                moving_image = client / "fps-evidence" / f"scene-{offset+5}.png"
                checks[str(round_index)]["movingMirrorColorMarkers"] = image_check(
                    moving_image, shaders=not args.without_shaders)
                other_planes_image = client / "fps-evidence" / f"scene-{offset+4}.png"
                with Image.open(base_image) as original, Image.open(other_planes_image) as reflection:
                    if original.size != reflection.size:
                        raise AssertionError("Independent-plane image resolution changed")
                    delta = ImageChops.difference(original.convert("RGB"), reflection.convert("RGB"))
                    w, h = delta.size
                    halves = [(w//5, h//3, w//2, 2*h//3), (w//2, h//3, 4*w//5, 2*h//3)]
                    changes = [changed_pixels(delta.crop(box)) for box in halves]
                    if min(changes) < 250:
                        raise AssertionError("Independent planes did not visibly reflect on both sides")
                checks[str(round_index)]["independentPlaneChangedPixels"] = changes
        rounds = []
        by_label = {label: [] for _,label in cases}
        for round_index in range(args.rounds):
            members = {r["label"]: r for r in results if r["round"] == round_index}
            baseline = members["no-mirror"]["averageFps"]
            deltas = {label: round(100 * (members[label]["averageFps"] / baseline - 1), 2)
                      for _, label in cases}
            rounds.append({"round": round_index, "fpsChangePct": deltas})
            for _, label in cases:
                by_label[label].append(members[label])
        comparison = {
            label: {
                "medianAvgFps": round(statistics.median(r["averageFps"] for r in trials), 3),
                "medianP50FrameMs": round(statistics.median(r["p50FrameMs"] for r in trials), 3),
                "medianP99FrameMs": round(statistics.median(r["p99FrameMs"] for r in trials), 3),
                "medianP95FrameMs": round(statistics.median(r["p95FrameMs"] for r in trials), 3),
                "fpsChangePctVsPairedBaseline": round(statistics.median(
                    rr["fpsChangePct"][label] for rr in rounds), 2),
                "trialAvgFps": [r["averageFps"] for r in trials],
                "samples": [r["samples"] for r in trials],
                "reflectionPasses": [r["reflectionPasses"] for r in trials],
                "scissorCoverageCounters": [r["scissorCoverageCounters"] for r in trials],
            } for label, trials in by_label.items()
        }
        summary = {
            "minecraft": "1.20.1",
            "expandedScenes": args.expanded_scenes,
            "nativeGpu": {"vendor": results[0]["glVendor"], "renderer": results[0]["glRenderer"]},
            "loader": "Forge",
            "shader": pack.name if pack else None,
            "shaderSha256": hashlib.sha256(pack.read_bytes()).hexdigest() if pack else None,
            "inputJar": input_jar[0].name if input_jar else None,
            "inputJarSha256": input_jar[1] if input_jar else None,
            "modBranch": subprocess.check_output(["git", "rev-parse", "HEAD"],
                                                   cwd=root, text=True).strip(),
            "resolution": f"{args.width}x{args.height}",
            "coverageScissorEnabled": not args.disable_coverage_scissor,
            "stages": comparison,
            "rounds": rounds,
            "imageChecks": checks,
            "rendererSources": sorted({r["rendererSource"] for r in results}),
            "observedHeapBytes": [r["heapUsedBytes"] for r in results],
            "rawData": [str((client / "fps-evidence" / f"scene-{r['scenario']}.json").relative_to(root))
                        for r in results],
            "capturePaths": [str((client / "fps-evidence" / f"scene-{r['scenario']}.png").relative_to(root))
                             for r in results],
        }
        if args.research_matrix:
            summary["researchMatrix"] = [
                {**{key: r[key] for key in ("round","scenario","label","samples","averageFps","p95FrameMs",
                    "p99FrameMs","staticHits","turnHits","hybridFrames","glError")},
                 "options": profiles[r["round"]]} for r in results]
        if args.paired_yaw:
            summary["pairedYaw"] = args.paired_yaw
        (evidence / "summary.json").write_text(json.dumps(summary, indent=2) + "\n",
                                                encoding="utf-8")
        success = True
    except BaseException as failure:
        (evidence / "failure.txt").write_text(repr(failure) + "\n", encoding="utf-8")
        print("SIMPLY_MIRRORS_REAL_GPU_FPS_FAIL " + repr(failure), flush=True)
        raise
    finally:
        if rcon is not None:
            try:
                rcon.command("stop")
            except (OSError, RuntimeError):
                pass
            rcon.close()
        if server is not None:
            try:
                server.wait(timeout=35)
            except subprocess.TimeoutExpired:
                stop_tree(server.pid)
                try:
                    server.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    raise RuntimeError("Benchmark-owned server process did not stop")
        if client_process is not None and client_process.poll() is None:
            stop_tree(client_process.pid)
            try:
                client_process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                raise RuntimeError("Benchmark-owned client process did not stop")
        if not success:
            system_gpu(evidence, "failed")
        cleanup_owned_gradle_servers(root, args.run_name)
        if success:
            print("SIMPLY_MIRRORS_REAL_GPU_FPS_PASS " + json.dumps(comparison), flush=True)

if __name__ == "__main__":
    main()
