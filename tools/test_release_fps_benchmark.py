"""Offline regression coverage for Windows real-GPU benchmark teardown.

No Minecraft, GPU, network or live processes are used in these tests.
"""
import hashlib
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch, call

import release_fps_benchmark


class NativeGraphicsSecurityTests(unittest.TestCase):
    def test_benchmark_never_uses_user_session_token_broker(self):
        text=(Path(__file__).parent / "release_fps_benchmark.py").read_text(encoding="utf-8")
        self.assertIn("start_private_graphics_client(", text)
        self.assertIn('os.environ.get("CI_GRAPHICS_AGENT") != "1"', text)
        self.assertIn("subprocess.Popen(command", text)
        for unsafe in ("WTSQueryUserToken(", "CreateProcessAsUserW(", 'winsta0\\\\default',
                       "def new_interactive_client("):
            self.assertNotIn(unsafe, text)

    def test_benchmark_fails_closed_without_native_graphics_agent(self):
        from unittest.mock import patch
        with patch.dict(release_fps_benchmark.os.environ, {"CI_GRAPHICS_AGENT": "0"}):
            with self.assertRaisesRegex(RuntimeError, "reviewed native Windows graphics agent"):
                release_fps_benchmark.start_private_graphics_client(
                    ["gradlew"], Path.cwd(), Path("fake.log"), "fake-java")


class ReleaseFixtureTests(unittest.TestCase):
    def test_profiles_override_all_renderer_defaults(self):
        keys = ("cache", "reproject", "lod", "hybrid")
        expected = ("0000", "1100", "0010", "0001", "1111")
        self.assertEqual(len(expected), len(release_fps_benchmark.PROFILES))
        for profile, flags in zip(release_fps_benchmark.PROFILES, expected):
            with self.subTest(profile=profile):
                lines = release_fps_benchmark.profile_settings(profile).splitlines()
                self.assertEqual(lines, [key + ("=true" if flag == "1" else "=false")
                                         for key, flag in zip(keys, flags)])

    def test_benchmark_holds_gpu_lane_through_failure(self):
        with (patch.object(release_fps_benchmark, "exclusive_graphics_lane") as lock,
              patch.object(release_fps_benchmark, "run_benchmark") as run):
            def fail(argv):
                lock.return_value.__enter__.assert_called_once()
                lock.return_value.__exit__.assert_not_called()
                raise RuntimeError("simulated failure")
            run.side_effect = fail
            with self.assertRaisesRegex(RuntimeError, "simulated failure"):
                release_fps_benchmark.main()
            lock.return_value.__exit__.assert_called_once()

    def test_changed_pixels_works_with_new_pillow_api_only(self):
        delta = SimpleNamespace(get_flattened_data=lambda: [(20, 0, 0), (0, 21, 0), (0, 0, 255)])
        self.assertEqual(2, release_fps_benchmark.changed_pixels(delta))

    def test_probes_size_private_framebuffer_and_publish_complete_json(self):
        options = release_fps_benchmark.window_options(1920, 1080).split()
        self.assertEqual(["-Dsimplymirrors.fpsExpectedWidth=1920",
                          "-Dsimplymirrors.fpsExpectedHeight=1080"], options)
        for fixture in ("1.20.1", "release-1.20.1"):
            with self.subTest(fixture=fixture):
                source = (release_fps_benchmark.ROOT / "visual-tests" / fixture /
                          "java/com/nstut/simplymirrors/visualsupport/FpsBenchmarkProbe.java")
                code = source.read_text(encoding="utf-8")
                for option in options:
                    self.assertIn('Integer.getInteger("' + option.split("=")[0][2:] + '"', code)
                self.assertIn("GLFW.GLFW_DECORATED, GLFW.GLFW_FALSE", code)
                self.assertIn("GLFW.glfwSetWindowSize(handle, nativeWidth, nativeHeight)", code)
                self.assertIn(".json.pending", code)
                self.assertLess(code.index("Files.write(pending,"),
                                code.index("Files.move(pending, result, StandardCopyOption.ATOMIC_MOVE"))


class PairedQuickPlayTests(unittest.TestCase):
    def test_frozen_client_joins_only_the_assigned_loopback_port(self):
        plan = ["java.exe", "-Xmx2048m", "TransformerRuntime", "--width", "1280"]
        self.assertEqual(plan + ["--quickPlayMultiplayer", "127.0.0.1:45001"],
                         release_fps_benchmark.paired_quick_play(plan, 45001))
        self.assertEqual("1280", plan[-1])

    def test_rejects_conflicting_route_or_invalid_port(self):
        with self.assertRaisesRegex(ValueError, "alternate Quick Play"):
            release_fps_benchmark.paired_quick_play(["java.exe", "--quickPlayRealms", "123"], 45001)
        for port in (True, 0, 65536):
            with self.assertRaisesRegex(ValueError, "Invalid local benchmark port"):
                release_fps_benchmark.paired_quick_play(["java.exe"], port)


class JoinDiagnosticsTests(unittest.TestCase):
    def test_read_bounded_game_log_tails_without_console_output(self):
        with tempfile.TemporaryDirectory() as temp:
            client, server = Path(temp, "client"), Path(temp, "server")
            (client / "visual-evidence").mkdir(parents=True)
            (client / "visual-evidence" / "startup-states.log").write_text(
                "startup screen=TitleScreen overlay=none\n", encoding="utf-8")
            (server / "logs").mkdir(parents=True)
            (server / "logs" / "latest.log").write_text(
                "old-marker" + "x" * 6000 + "server finished startup", encoding="utf-8")
            result = release_fps_benchmark.client_join_diagnostics(client, server)
            self.assertIn("startup screen=TitleScreen overlay=none", result)
            self.assertIn("server finished startup", result)
            self.assertIn("client log: [not recorded]", result)
            self.assertNotIn("old-marker", result)


class ForgeStartupTests(unittest.TestCase):
    def test_foreground_loading_error_is_not_confused_with_the_loading_overlay(self):
        with tempfile.TemporaryDirectory() as root:
            client = Path(root)
            self.assertFalse(release_fps_benchmark.binary_forge_loading_error(client))
            log = client / "visual-evidence" / "startup-states.log"
            log.parent.mkdir()
            start = "quick-play screen=net.minecraftforge.client.gui.LoadingErrorScreen overlay="
            log.write_text(start + "net.minecraftforge.client.loading.ForgeLoadingOverlay\n")
            self.assertFalse(release_fps_benchmark.binary_forge_loading_error(client))
            log.write_text(start + "none\n")
            self.assertTrue(release_fps_benchmark.binary_forge_loading_error(client))
            log.write_text(start + "none\nquick-play screen=none overlay=none\n")
            self.assertFalse(release_fps_benchmark.binary_forge_loading_error(client))

    def test_binary_shim_has_forge_1201_pack_metadata(self):
        shim = release_fps_benchmark.ROOT / "visual-tests/binary-forge-resources/pack.mcmeta"
        pack = json.loads(shim.read_text(encoding="utf-8"))["pack"]
        self.assertEqual(15, pack["pack_format"])
        self.assertTrue(pack["description"])


class BinaryInputTests(unittest.TestCase):
    def test_accepts_exact_attested_input_and_rejects_mismatch(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp, "simply-mirrors.jar")
            path.write_bytes(b"input production mod")
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            self.assertEqual((path.resolve(), digest), release_fps_benchmark.binary_input(path, digest.upper()))
            path.write_bytes(b"different bytes")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                release_fps_benchmark.binary_input(path, digest)

    def test_rejects_source_jar_even_when_hash_matches(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp, "simply-mirrors-sources.jar")
            path.write_bytes(b"source code")
            with self.assertRaisesRegex(ValueError, "production JAR"):
                release_fps_benchmark.binary_input(path, hashlib.sha256(path.read_bytes()).hexdigest())


class NativeLaunchPlanTests(unittest.TestCase):
    def fixture(self, root, role="server"):
        module = root / "forge-1.20.1"
        run = module / "run" / role
        run.mkdir(parents=True)
        java = root / "java.exe"
        java.touch()
        generated = module / ".gradle"
        classpath = generated / "generatedClasspath.args"
        properties = generated / "architectury/.properties"
        config = generated / "loom-cache/launch.cfg"
        legacy = generated / "loom-cache/forge_minecraft_classpath.txt"
        paths = {classpath: "-classpath\nrelease.jar\n",
                 properties: "architectury.classpath=release.jar\n",
                 config: "legacyClassPath.file=" + str(legacy) + "\n",
                 legacy: "release.jar",
                 generated / "loom-cache/remapClasspath.txt": "",
                 generated / "loom-cache/log4j.xml": "",
                 generated / "architectury/.main_class": "",
                 generated / "architectury/.transforms": ""}
        for path, value in paths.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(value, encoding="utf-8")
        manifest = {
            "role": role, "java": str(java), "launchDir": str(run),
            "mainClass": "dev.architectury.transformer.TransformerRuntime",
            "args": ["nogui"], "environment": {"MOD_CLASSES": "verified classes"},
            "jvmArgs": ["@" + str(classpath), "-Xmx1024m", "-Dfabric.dli.config=" + str(config),
                        "-Darchitectury.properties=" + str(properties)],
            "classpathArgFile": str(classpath),
        }
        return module, run, manifest

    def test_direct_java_uses_frozen_role_files_and_keeps_heap(self):
        with tempfile.TemporaryDirectory() as temp:
            module, run, manifest = self.fixture(Path(temp))
            plan = run / "native-launch.json"
            plan.write_text(json.dumps(manifest))
            launch = release_fps_benchmark.freeze_java_plan(plan, run, module, "server")
            self.assertIn("-Xmx1024m", launch["command"])
            self.assertIn("@" + str(run / "loom-classpath.args"), launch["command"])
            self.assertIn("-Dfabric.dli.config=" + str(run / "loom-launch.cfg"), launch["command"])
            self.assertIn(str(run / "forge-legacy-classpath.txt"), (run / "loom-launch.cfg").read_text())
            self.assertEqual({"MOD_CLASSES": "verified classes"}, launch["environment"])

    def test_main_writes_both_receipts_before_starting_server(self):
        class LaunchReached(Exception):
            pass

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "gradlew.bat").touch()
            jar = root / "attested-production.jar"
            jar.write_bytes(b"production")
            digest = hashlib.sha256(jar.read_bytes()).hexdigest()
            run = root / "forge-1.20.1" / "run"
            tag = "fps-entrypoint-regression"
            calls = []

            def prepare(base, checkout, module, work, evidence, env, role, stack):
                calls.append((role, work.name, stack))
                (work / "loom-classpath.args").write_bytes(role.encode())
                return {"command": [str(root / "java.exe"), "-Xmx1024m" if role == "server" else "-Xmx2048m"],
                        "environment": {"MOD_CLASSES": role}}

            def start(command, *, cwd, env, **kwargs):
                self.assertEqual(run / f"{tag}-server", cwd)
                self.assertEqual([str(root / "java.exe"), "-Xmx1024m"], command)
                self.assertEqual("server", env["MOD_CLASSES"])
                self.assertEqual([("server", f"{tag}-server", "off"),
                                  ("client", f"{tag}-client", "off")], calls)
                self.assertEqual("[client]\nshowLoadWarnings = false\n",
                                 (run / f"{tag}-client/config/forge-client.toml").read_text())
                self.assertFalse((run / f"{tag}-server/config/forge-client.toml").exists())
                receipt = json.loads((run / f"{tag}-evidence/binary-launch.json").read_text())
                self.assertEqual({"server", "client"}, set(receipt))
                for role, heap in (("server", "-Xmx1024m"), ("client", "-Xmx2048m")):
                    self.assertEqual(f"{tag}-{role}", receipt[role]["workingDirectory"])
                    self.assertEqual([heap], receipt[role]["heap"])
                    self.assertEqual(hashlib.sha256(role.encode()).hexdigest(),
                                     receipt[role]["classpathArgSha256"])
                raise LaunchReached("server process boundary")

            fake_os = SimpleNamespace(name="nt", environ=dict(os.environ, CI_GRAPHICS_AGENT="1"),
                                      pathsep=os.pathsep)
            argv = ["release_fps_benchmark.py", "--run-name", tag, "--shader-cache", temp,
                    "--without-shaders", "--input-mod-jar", str(jar), "--input-mod-sha256", digest]
            with (patch.object(release_fps_benchmark, "ROOT", root),
                  patch.object(release_fps_benchmark, "os", fake_os),
                  patch("sys.argv", argv),
                  patch.object(release_fps_benchmark, "free_port", side_effect=[25565, 25575]),
                  patch.object(release_fps_benchmark, "prepare_binary_launch", side_effect=prepare),
                  patch.object(release_fps_benchmark, "cleanup_owned_gradle_servers"),
                  patch.object(release_fps_benchmark, "system_gpu"),
                  patch.object(release_fps_benchmark.subprocess, "CREATE_NO_WINDOW", 0, create=True),
                  patch.object(release_fps_benchmark.subprocess, "Popen", side_effect=start),
                  self.assertRaisesRegex(LaunchReached, "server process boundary")):
                release_fps_benchmark.run_benchmark()

    def test_rejects_ambient_environment_in_exported_plan(self):
        with tempfile.TemporaryDirectory() as temp:
            module, run, manifest = self.fixture(Path(temp))
            manifest["environment"]["UNREVIEWED_ENVIRONMENT"] = "value"
            plan = run / "native-launch.json"
            plan.write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "Malformed"):
                release_fps_benchmark.freeze_java_plan(plan, run, module, "server")


class FramePassCadenceTests(unittest.TestCase):
    def evidence(self, scene, passes):
        return {"scenario": scene, "samples": len(passes),
                "frameIntervalsNs": [16_000_000] * len(passes),
                "passesPerFrame": passes, "reflectionPasses": sum(passes)}

    def test_baseline_requires_zero_per_frame(self):
        release_fps_benchmark.validate_frame_pass_cadence(self.evidence(7, [0] * 40))
        with self.assertRaisesRegex(AssertionError, "frame 19"):
            release_fps_benchmark.validate_frame_pass_cadence(
                self.evidence(7, [0] * 19 + [1] + [0] * 20))

    def test_each_mirror_frame_requires_one_pass(self):
        for scene in (8, 9, 18, 29):
            release_fps_benchmark.validate_frame_pass_cadence(self.evidence(scene, [1] * 40))
            for corrupt in ([1] * 17 + [0] + [1] * 22,
                            [1] * 17 + [2] + [1] * 22):
                with self.assertRaisesRegex(AssertionError, "frame 17"):
                    release_fps_benchmark.validate_frame_pass_cadence(self.evidence(scene, corrupt))

    def test_independent_planes_require_four_passes_per_frame(self):
        release_fps_benchmark.validate_frame_pass_cadence(self.evidence(14, [4] * 40))
        with self.assertRaisesRegex(AssertionError, "expected 4"):
            release_fps_benchmark.validate_frame_pass_cadence(self.evidence(14, [2] * 40))
        release_fps_benchmark.validate_frame_pass_cadence(self.evidence(15, [1] * 40))

    def test_bad_samples_and_aggregate_cannot_pass(self):
        data = self.evidence(8, [1] * 40)
        data["samples"] = 39
        with self.assertRaisesRegex(AssertionError, "Malformed"):
            release_fps_benchmark.validate_frame_pass_cadence(data)
        data = self.evidence(8, [1] * 40)
        data["reflectionPasses"] += 1
        with self.assertRaisesRegex(AssertionError, "total disagrees"):
            release_fps_benchmark.validate_frame_pass_cadence(data)


class OwnedGradleWrapperCleanupTests(unittest.TestCase):
    @patch.object(release_fps_benchmark.subprocess, "run")
    def test_lookup_scopes_exact_run_directory_name_and_gradle_wrapper(self, run):
        run.return_value = SimpleNamespace(returncode=0, stdout="4132\n5801\n",
                                           stderr="")
        root = Path(r"D:\Workspaces\_work\simply-mirrors-real-gpu-fps-20261105")
        found = release_fps_benchmark.owned_gradle_server_wrapper_pids(root, "fps-unique-03")
        self.assertEqual([4132, 5801], found)
        args = run.call_args.args[0]
        self.assertEqual("powershell.exe", args[0].lower())
        powershell = args[-1]
        self.assertIn("GradleWrapperMain", powershell)
        self.assertIn("-PvisualRunName=fps-unique-03", powershell)
        self.assertIn("$_." + "Name -eq 'java.exe'", powershell)
        self.assertIn("simply-mirrors-real-gpu-fps-20261105", powershell)

    @patch("release_fps_benchmark.stop_tree")
    @patch("release_fps_benchmark.owned_gradle_server_wrapper_pids",
           side_effect=[[4132, 5801], []])
    def test_cleanup_kills_only_scoped_wrappers_and_rechecks(self, lookup, terminate):
        release_fps_benchmark.cleanup_owned_gradle_servers(Path("D:/isolated"), "fps-a")
        self.assertEqual([call(4132), call(5801)], terminate.call_args_list)
        self.assertEqual(2, lookup.call_count)

    @patch("release_fps_benchmark.stop_tree")
    @patch("release_fps_benchmark.owned_gradle_server_wrapper_pids",
           side_effect=[[4132], [4132]])
    def test_cleanup_fails_when_owned_wrapper_remains(self, lookup, terminate):
        with self.assertRaisesRegex(RuntimeError, "server wrappers leaked"):
            release_fps_benchmark.cleanup_owned_gradle_servers(Path("D:/isolated"), "fps-a")
        terminate.assert_called_once_with(4132)

    @patch.object(release_fps_benchmark.subprocess, "run")
    def test_process_enumeration_failure_does_not_claim_clean_exit(self, run):
        run.return_value = SimpleNamespace(returncode=1, stdout="",
                                           stderr="WMI not available")
        with self.assertRaisesRegex(RuntimeError, "Failed to enumerate"):
            release_fps_benchmark.owned_gradle_server_wrapper_pids(
                Path("D:/isolated"), "fps-a")


if __name__ == "__main__":
    unittest.main()
