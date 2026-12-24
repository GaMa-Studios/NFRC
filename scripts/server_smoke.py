#!/usr/bin/env python3
"""Launch the ModDevGradle dedicated server, wait for readiness, then stop it."""

from __future__ import annotations

import os
import queue
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
STARTUP_TIMEOUT_SECONDS = 240
SHUTDOWN_TIMEOUT_SECONDS = 45


def main() -> int:
    # ModDevGradle's default server run directory is normally "run".
    # Seed common run-directory locations so the test never waits for an
    # interactive EULA prompt regardless of a future run-directory change.
    for directory in (
        ROOT / "run",
        ROOT / "run" / "server",
        ROOT / "runs",
        ROOT / "runs" / "server",
        ROOT,
    ):
        directory.mkdir(parents=True, exist_ok=True)
        (directory / "eula.txt").write_text(
            "# Accepted automatically for the disposable CI test server.\neula=true\n",
            encoding="utf-8",
        )

    command = (
        ["cmd", "/c", "gradle.bat", "runServer", "--no-daemon", "--console=plain"]
        if os.name == "nt"
        else ["gradle", "runServer", "--no-daemon", "--console=plain"]
    )
    print(f"Starting disposable NeoForge server: {' '.join(command)}", flush=True)

    process = subprocess.Popen(
        command,
        cwd=ROOT,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
    )

    lines: queue.Queue[str | None] = queue.Queue()

    def read_output() -> None:
        assert process.stdout is not None
        for output_line in process.stdout:
            lines.put(output_line)
        lines.put(None)

    reader = threading.Thread(target=read_output, daemon=True)
    reader.start()

    deadline = time.monotonic() + STARTUP_TIMEOUT_SECONDS
    ready = False
    saw_eula_error = False

    try:
        while time.monotonic() < deadline:
            if process.poll() is not None and lines.empty():
                break
            try:
                line = lines.get(timeout=0.5)
            except queue.Empty:
                continue
            if line is None:
                break

            print(line, end="", flush=True)
            lowered = line.lower()
            if "you need to agree to the eula" in lowered:
                saw_eula_error = True
                break
            if "done (" in lowered and "for help" in lowered:
                ready = True
                break

        if not ready:
            if saw_eula_error:
                print("Server refused to start because the EULA was not accepted.", file=sys.stderr)
            else:
                print(
                    f"Server did not reach the ready state within {STARTUP_TIMEOUT_SECONDS}s.",
                    file=sys.stderr,
                )
            return 1

        print("Dedicated server reached the ready state; sending stop command.", flush=True)
        assert process.stdin is not None
        process.stdin.write("stop\n")
        process.stdin.flush()

        try:
            exit_code = process.wait(timeout=SHUTDOWN_TIMEOUT_SECONDS)
        except subprocess.TimeoutExpired:
            print("Server did not stop cleanly after the stop command.", file=sys.stderr)
            return 1

        if exit_code != 0:
            print(f"Gradle/server process exited with code {exit_code}.", file=sys.stderr)
            return exit_code

        print("Dedicated server startup and graceful shutdown passed.", flush=True)
        return 0
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == "__main__":
    raise SystemExit(main())
