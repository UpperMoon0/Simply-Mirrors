from pathlib import Path
import unittest

from benchmark_cleanup import wrapper_pattern


class BenchmarkCleanupTests(unittest.TestCase):
    def test_only_matching_wrapper_and_task(self):
        pattern = wrapper_pattern(Path(r"D:\mod work\mirrors"), "fps-a")
        cmd = (r'java.exe -classpath "D:\mod work\mirrors\gradle\wrapper\gradle-wrapper.jar" '
               'org.gradle.wrapper.GradleWrapperMain -Ptarget=forge-1.20.1 '
               '-PvisualRunName=fps-a :forge-1.20.1:runVisualServer')
        self.assertRegex(cmd, pattern)
        self.assertRegex(cmd.replace("Server", "Client").replace("mirrors", "Mirrors"), pattern)
        for old, new in (("fps-a", "fps-ab"), ("fps-a", "fps-A"),
                         ("mirrors", "mirrors-old"), ("runVisualServer", "build"),
                         ("-PvisualRunName", "-Pother=-PvisualRunName")):
            with self.subTest(new=new):
                self.assertNotRegex(cmd.replace(old, new), pattern)
    def test_visual_jobs_use_their_actual_task_prefix(self):
        root = Path(r"D:\work\mirrors")
        for name, prefix in (("visual", ":fabric-1.21.1:"), ("shader", "")):
            pattern = wrapper_pattern(root, name, prefix)
            cmd = (r'java -classpath "D:\work\mirrors\gradle\wrapper\gradle-wrapper.jar" '
                   'org.gradle.wrapper.GradleWrapperMain '
                   f'-PvisualRunName={name} {prefix}runVisualClient')
            self.assertRegex(cmd, pattern)
            self.assertNotRegex(cmd, wrapper_pattern(root, name))
            self.assertNotRegex(cmd.replace(name, name+"-other"), pattern)
