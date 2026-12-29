#!/usr/bin/env python3
"""Launch the ModDevGradle dedicated server, verify readiness, and stop it via RCON."""

from __future__ import annotations

import os
import queue
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
STARTUP_TIMEOUT_SECONDS = 240
RCON_TIMEOUT_SECONDS = 30
SHUTDOWN_TIMEOUT_SECONDS = 45
RCON_PASSWORD = "nfrc-ci-smoke-password"
RCON_PORT = 25575


def receive_exact(connection: socket.socket, size: int) -> bytes:
    chunks = bytearray()
    while len(chunks) < size:
        chunk = connection.recv(size - len(chunks))
        if not chunk:
            raise ConnectionError("RCON connection closed while reading a packet")
        chunks.extend(chunk)
    return bytes(chunks)


def receive_packet(connection: socket.socket) -> tuple[int, int, str]:
    packet_length = struct.unpack("<i", receive_exact(connection, 4))[0]
    payload = receive_exact(connection, packet_length)
    request_id, packet_type = struct.unpack("<ii", payload[:8])
    body = payload[8:-2].decode("utf-8", errors="replace")
    return request_id, packet_type, body


def send_packet(connection: socket.socket, request_id: int, packet_type: int, body: str) -> None:
    encoded_body = body.encode("utf-8") + b"\x00\x00"
    payload = struct.pack("<ii", request_id, packet_type) + encoded_body
    connection.sendall(struct.pack("<i", len(payload)) + payload)


def stop_via_rcon() -> None:
    deadline = time.monotonic() + RCON_TIMEOUT_SECONDS
    last_error: Exception | None = None

    while time.monotonic() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", RCON_PORT), timeout=2) as connection:
                connection.settimeout(3)
                send_packet(connection, 1, 3, RCON_PASSWORD)
                request_id, _packet_type, _body = receive_packet(connection)
                if request_id == -1:
                    raise PermissionError("RCON authentication was rejected")
                if request_id != 1:
                    raise ConnectionError(f"Unexpected RCON auth response id: {request_id}")

                send_packet(connection, 2, 2, "stop")
                response_id, _packet_type, response_body = receive_packet(connection)
                if response_id != 2:
                    raise ConnectionError(f"Unexpected RCON command response id: {response_id}")
                print(f"RCON stop command accepted: {response_body}", flush=True)
                return
        except (OSError, ConnectionError, PermissionError) as error:
            last_error = error
            time.sleep(1)

    raise TimeoutError(f"RCON did not become available: {last_error}")


def main() -> int:
    # ModDevGradle's default server run directory is normally "run".
    # Seed likely run directories with EULA and RCON settings.
    run_directories = (
        ROOT / "run",
        ROOT / "run" / "server",
        ROOT / "runs",
        ROOT / "runs" / "server",
        ROOT,
    )
    for directory in run_directories:
        directory.mkdir(parents=True, exist_ok=True)
        (directory / "eula.txt").write_text(
            "# Accepted automatically for the disposable CI test server.\neula=true\n",
            encoding="utf-8",
        )
        (directory / "server.properties").write_text(
            "enable-rcon=true\n"
            f"rcon.password={RCON_PASSWORD}\n"
            f"rcon.port={RCON_PORT}\n"
            "broadcast-rcon-to-ops=false\n"
            "server-port=25565\n"
            "online-mode=false\n",
            encoding="utf-8",
        )

    transformer_jars = list((ROOT / "build" / "libs").glob("nfrc-transformer*.jar"))
    if len(transformer_jars) != 1:
        print(f"Expected one NFRC transformer companion JAR, found {len(transformer_jars)}.", file=sys.stderr)
        return 1
    mods_directory = ROOT / "run" / "mods"
    mods_directory.mkdir(parents=True, exist_ok=True)
    for stale_jar in mods_directory.glob("nfrc-transformer*.jar"):
        stale_jar.unlink()
    shutil.copy2(transformer_jars[0], mods_directory / "nfrc-transformer.jar")

    command = (
        ["cmd", "/c", "gradle.bat", "runServer", "--no-daemon", "--console=plain"]
        if os.name == "nt"
        else ["gradle", "runServer", "--no-daemon", "--console=plain"]
    )
    print(f"Starting disposable NeoForge server: {' '.join(command)}", flush=True)

    environment = os.environ.copy()
    environment["NFRC_TEST_DAMAGE"] = "1"
    environment["NFRC_TEST_SPATIAL"] = "1"
    native_library_directory = ROOT / "target" / "release"
    existing_java_tool_options = environment.get("JAVA_TOOL_OPTIONS", "").strip()
    environment["JAVA_TOOL_OPTIONS"] = (
        f"{existing_java_tool_options} -Djava.library.path={native_library_directory}".strip()
    )

    process = subprocess.Popen(
        command,
        cwd=ROOT,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
        env=environment,
    )

    lines: queue.Queue[str | None] = queue.Queue()

    def read_output() -> None:
        assert process.stdout is not None
        for output_line in process.stdout:
            lines.put(output_line)
        lines.put(None)

    threading.Thread(target=read_output, daemon=True).start()

    deadline = time.monotonic() + STARTUP_TIMEOUT_SECONDS
    ready = False
    runtime_test_deadline: float | None = None
    saw_eula_error = False
    saw_coremod_probe = False
    saw_coremod_duplicate = False
    saw_living_entity_transform = False
    saw_damage_fix_applied = False
    saw_damage_runtime_test = False
    saw_damage_fix_skipped = False
    saw_serverlevel_spatial_test = False
    saw_spatial_manager_test = False
    saw_spatial_lifecycle_test = False
    saw_chunk_lifecycle_test = False
    saw_runtime_id_reuse_test = False

    try:
        while time.monotonic() < deadline:
            if ready and saw_damage_runtime_test and saw_serverlevel_spatial_test and saw_spatial_manager_test and saw_spatial_lifecycle_test and saw_chunk_lifecycle_test and saw_runtime_id_reuse_test:
                break
            if runtime_test_deadline is not None and time.monotonic() >= runtime_test_deadline:
                break
            if process.poll() is not None and lines.empty():
                break
            try:
                line = lines.get(timeout=0.5)
            except queue.Empty:
                continue
            if line is None:
                break

            print(line, end="", flush=True)
            if "[NFRC-TRANSFORM-SERVICE]" in line:
                saw_coremod_probe = True
            if "[NFRC-TRANSFORM-SERVICE-DUPLICATE]" in line:
                saw_coremod_duplicate = True
            if "[NFRC-LIVING-ENTITY-TRANSFORM]" in line:
                saw_living_entity_transform = True
            if "[NFRC-DAMAGE-FIX] applied:" in line:
                saw_damage_fix_applied = True
            if "[NFRC-DAMAGE-RUNTIME-TEST] exception=propagated exceptionStack=0 cancelled=129 stackSize=0 nested=true" in line:
                saw_damage_runtime_test = True
            if "[NFRC-DAMAGE-FIX-SKIPPED]" in line:
                saw_damage_fix_skipped = True
            if "[NFRC-SERVERLEVEL-SPATIAL-TEST] capture=true moveRefresh=true removalRefresh=true" in line:
                saw_serverlevel_spatial_test = True
            if "[NFRC-SERVERLEVEL-SPATIAL-MANAGER-TEST] dimensions=" in line and "unloadReload=true" in line:
                saw_spatial_manager_test = True
            if "[NFRC-SERVERLEVEL-SPATIAL-LIFECYCLE-TEST]" in line and "joinRefresh=true" in line and "leaveRefresh=true" in line and "dimensionTransfer=true" in line and "transferVisibilityTicks=" in line:
                saw_spatial_lifecycle_test = True
            if "[NFRC-SERVERLEVEL-CHUNK-LIFECYCLE-TEST]" in line and "unloadRefresh=true" in line and "reloadRefresh=true" in line and "sameUuid=true" in line:
                saw_chunk_lifecycle_test = True
            if "[NFRC-SERVERLEVEL-RUNTIME-ID-REUSE-TEST]" in line and "sameRuntimeId=true" in line and "staleCandidateRejected=true" in line and "currentCandidateResolved=true" in line:
                saw_runtime_id_reuse_test = True

            lowered = line.lower()
            if "you need to agree to the eula" in lowered:
                saw_eula_error = True
                break
            if "done (" in lowered and "for help" in lowered and not ready:
                ready = True
                runtime_test_deadline = time.monotonic() + 90

        if not ready:
            if saw_eula_error:
                print("Server refused to start because the EULA was not accepted.", file=sys.stderr)
            else:
                print(
                    f"Server did not reach the ready state within {STARTUP_TIMEOUT_SECONDS}s.",
                    file=sys.stderr,
                )
            return 1

        if not saw_coremod_probe:
            print("NFRC ITransformationService provider was not discovered before server readiness.", file=sys.stderr)
            return 1
        if saw_coremod_duplicate:
            print("NFRC ITransformationService provider was initialized more than once.", file=sys.stderr)
            return 1
        if not saw_living_entity_transform:
            print("NFRC LivingEntity transformer was not invoked before server readiness.", file=sys.stderr)
            return 1
        if saw_damage_fix_skipped or not saw_damage_fix_applied:
            print("NFRC DamageContainer fix was skipped instead of being applied.", file=sys.stderr)
            return 1
        if not saw_damage_runtime_test:
            print("NFRC cancelled-damage runtime regression test did not report an empty stack.", file=sys.stderr)
            return 1
        if not saw_serverlevel_spatial_test:
            print("NFRC ServerLevel spatial snapshot lifecycle test did not complete.", file=sys.stderr)
            return 1
        if not saw_spatial_manager_test:
            print("NFRC per-dimension spatial index manager test did not complete.", file=sys.stderr)
            return 1
        if not saw_spatial_lifecycle_test:
            print("NFRC entity join/leave lifecycle refresh test did not complete.", file=sys.stderr)
            return 1
        if not saw_chunk_lifecycle_test:
            print("NFRC real chunk unload/reload lifecycle test did not complete.", file=sys.stderr)
            return 1
        if not saw_runtime_id_reuse_test:
            print("NFRC runtime entity ID reuse guard test did not complete.", file=sys.stderr)
            return 1

        print("Dedicated server reached the ready state; bytecode fix, damage regression, snapshot lifecycle, entity lifecycle, dimension transfer, real chunk unload/reload, runtime ID reuse guard, and per-dimension manager tests passed; stopping it via RCON.", flush=True)
        stop_via_rcon()

        shutdown_deadline = time.monotonic() + SHUTDOWN_TIMEOUT_SECONDS
        saw_spatial_manager_shutdown = False
        while time.monotonic() < shutdown_deadline:
            # Drain through the reader thread's EOF sentinel. process.poll() can become
            # non-null before the reader has enqueued the final buffered stdout lines.
            try:
                line = lines.get(timeout=0.25)
            except queue.Empty:
                continue
            if line is None:
                break
            print(line, end="", flush=True)
            if "[NFRC-SPATIAL-MANAGER-SHUTDOWN]" in line and "remaining=0" in line and (match := re.search(r"levelUnloadClosed=(\d+)", line)) and int(match.group(1)) >= 4:
                saw_spatial_manager_shutdown = True

        try:
            exit_code = process.wait(timeout=max(1.0, shutdown_deadline - time.monotonic()))
        except subprocess.TimeoutExpired:
            print("Server did not shut down after the RCON stop command.", file=sys.stderr)
            return 1

        if not saw_spatial_manager_shutdown:
            print("NFRC spatial index manager did not confirm zero native indexes at server shutdown.", file=sys.stderr)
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
