"""Scope orphan cleanup to the checked-in wrapper and exact benchmark arguments."""
from pathlib import Path, PureWindowsPath
import re
import subprocess


def wrapper_pattern(work: Path, run_name: str) -> str:
    if not re.fullmatch(r"fps-[a-z0-9-]+", run_name):
        raise ValueError("Invalid benchmark run name")
    jar = PureWindowsPath(work) / "gradle/wrapper/gradle-wrapper.jar"
    # The batch wrapper quotes its classpath. Permit equivalent unquoted
    # paths and doubled separators from APP_HOME, but no sibling directories.
    path = re.escape(str(jar)).replace(r"\-", "-").replace(r"\\", r"[\\/]+")
    tag = "-PvisualRunName=" + run_name
    return (r'(?i)(?:^|\s)-classpath\s+(?:"' + path + r'"|' + path + r')\s+'
            r'org\.gradle\.wrapper\.GradleWrapperMain\s+(?-i:'
            r'(?=(?:.*\s)?"?' + tag + r'"?(?:\s|$))'
            r'(?:.*\s)?"?:forge-1\.20\.1:runVisual(?:Server|Client)"?(?:\s|$))')


def owned_gradle_server_wrapper_pids(work: Path, run_name: str) -> list[int]:
    pattern = wrapper_pattern(work, run_name).replace("'", "''")
    script = (
        "$ErrorActionPreference='Stop';"
        "Get-CimInstance Win32_Process | Where-Object {"
        "$_.Name -eq 'java.exe' -and $_.CommandLine -and "
        "$_.CommandLine -cmatch '" + pattern + "'"
        "} | Select-Object -ExpandProperty ProcessId"
    )
    found = subprocess.run(
        ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
        capture_output=True, text=True, timeout=35, check=False)
    if found.returncode != 0:
        raise RuntimeError("Failed to enumerate only benchmark-owned server wrappers: "
                           + found.stderr[-1500:])
    return [int(line) for line in found.stdout.splitlines() if line.strip().isdigit()]
