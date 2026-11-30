"""Exercise the Windows launcher lock without starting services or touching project data."""

import base64
import os
import shutil
import subprocess
from pathlib import Path

import pytest


@pytest.mark.skipif(os.name != "nt", reason="Windows PowerShell launcher")
def test_concurrent_local_start_is_rejected_and_lock_is_released(tmp_path: Path):
    root = tmp_path / "isolated-project"
    scripts = root / "scripts"
    scripts.mkdir(parents=True)
    source = Path(__file__).resolve().parents[1] / "scripts" / "start_local.ps1"
    shutil.copyfile(source, scripts / "start_local.ps1")
    # The temporary project has no .venv, database, secrets, or running service.
    # If the lock ever fails open, the child will stop before launching anything.
    script = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$root = (Resolve-Path -LiteralPath $env:CODEX_TEST_PROJECT_ROOT).Path.TrimEnd('\').ToLowerInvariant()
$hash = [Security.Cryptography.SHA256]::Create()
try {
    $bytes = $hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($root))
    $name = 'Local\rag-customer-service-start-' + (-join ($bytes | ForEach-Object { $_.ToString('x2') }))
} finally { $hash.Dispose() }
$mutex = [Threading.Mutex]::new($false, $name)
if (-not $mutex.WaitOne(0)) { throw 'could not hold test mutex' }
try {
    $output = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $env:CODEX_TEST_START_SCRIPT 2>&1 | Out-String
    if ($LASTEXITCODE -ne 1 -or $output -notmatch '本项目正在启动') {
        throw 'concurrent launcher did not report the lock'
    }
} finally { $mutex.ReleaseMutex(); $mutex.Dispose() }

# A failing, uncontended launcher must release the lock in its finally block.
$output = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $env:CODEX_TEST_START_SCRIPT 2>&1 | Out-String
if ($LASTEXITCODE -ne 1 -or $output -notmatch '未找到本项目的 Python 环境') {
    throw 'isolated launcher did not stop at the missing environment check'
}
$check = [Threading.Mutex]::new($false, $name)
try {
    if (-not $check.WaitOne(0)) { throw 'launcher left the lock held after an error' }
    $check.ReleaseMutex()
} finally { $check.Dispose() }
"""
    env = {
        **os.environ,
        "CODEX_TEST_PROJECT_ROOT": str(root),
        "CODEX_TEST_START_SCRIPT": str(scripts / "start_local.ps1"),
    }
    encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
    completed = subprocess.run(
        ["powershell.exe", "-NoProfile", "-EncodedCommand", encoded],
        env=env,
        capture_output=True,
        timeout=20,
        check=False,
    )
    assert completed.returncode == 0, completed.stderr.decode("utf-8", errors="replace")
    assert not (root / "data").exists()
