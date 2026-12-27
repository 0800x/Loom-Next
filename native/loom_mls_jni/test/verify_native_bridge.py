#!/usr/bin/env python3
"""Exercise the same real original OpenMLS core through direct C ABI and JNI.
No network, no mock crypto; all keys/devices/messages are disposable test data.
Outputs only pass/fail labels, never requests, state, keys or tokens.
"""
import argparse
import ctypes
import json
import struct
import subprocess
from pathlib import Path


class Output(ctypes.Structure):
    _fields_ = [("data", ctypes.c_void_p), ("len", ctypes.c_size_t)]


class CBridge:
    def __init__(self, path):
        self.lib = ctypes.CDLL(str(path))
        self.lib.loom_mls_request.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
        self.lib.loom_mls_request.restype = ctypes.POINTER(Output)
        self.lib.loom_mls_release.argtypes = [ctypes.POINTER(Output)]
        self.lib.loom_mls_release.restype = None

    def request(self, data):
        raw = ctypes.create_string_buffer(data)
        output = self.lib.loom_mls_request(raw, len(data))
        try:
            assert output and output.contents.data and 0 < output.contents.len <= 16 * 1024 * 1024
            return json.loads(ctypes.string_at(output.contents.data, output.contents.len))
        finally:
            ctypes.memset(raw, 0, len(raw))
            if output:
                self.lib.loom_mls_release(output)


class JniBridge:
    def __init__(self, library_dir, classes):
        self.process = subprocess.Popen(
            ["java", "-Xcheck:jni", "-Xmx384m", "-Djava.library.path=" + str(library_dir),
             "-cp", str(classes), "io.loom.next.mls.NativeMlsBridgeDriver"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE)

    def request(self, data):
        self.process.stdin.write(struct.pack(">I", len(data)) + data)
        self.process.stdin.flush()
        head = self.process.stdout.read(4)
        assert len(head) == 4, "JNI driver closed unexpectedly"
        length, = struct.unpack(">I", head)
        assert 0 < length <= 16 * 1024 * 1024
        raw = self.process.stdout.read(length)
        assert len(raw) == length
        return json.loads(raw)

    def close(self):
        self.process.stdin.close()
        assert self.process.wait(timeout=15) == 0, "JNI driver failed"


class Device:
    def __init__(self, bridge, name, key):
        self.bridge = bridge
        self.device = list(name.encode("ascii"))
        self.key = [key] * 32
        self.state = []
        self.generation = 0

    def execute(self, operation, *, success=True, group=None, extra=None,
                mutate=None):
        request = {"operation": operation, "device": self.device,
                   "key": self.key, "generation": self.generation,
                   "state": self.state, "group": list(group.encode()) if group else []}
        if extra:
            request.update(extra)
        if mutate:
            mutate(request)
        result = self.bridge.request(json.dumps(request, separators=(",", ":")).encode())
        if not success:
            assert result.get("error") and "state" not in result and "generation" not in result, operation
            return result
        assert "error" not in result and result["generation"] == self.generation + 1 and result["state"], operation
        self.generation, self.state = result["generation"], result["state"]
        return result["result"]


def run_flow(bridge, peer_bridge=None):
    """Use C on Alice and JNI on Bob when provided; state never crosses devices."""
    bad_json = bridge.request(b"{broken")
    assert bad_json.get("error") and "state" not in bad_json
    alice = Device(bridge, "dev_fixture_alice", 17)
    bob = Device(peer_bridge or bridge, "dev_fixture_bob", 23)
    group = "mls_fixture_group"
    a_pin = alice.execute("new")["pin"]
    b_pin = bob.execute("new")["pin"]
    assert a_pin["device_id"] == alice.device and len(a_pin["signature_key"]) == 32
    assert b_pin["device_id"] == bob.device and len(b_pin["signature_key"]) == 32
    assert a_pin["signature_key"] != b_pin["signature_key"]
    package = bob.execute("keyPackage")
    assert package["pin"] == b_pin and package["bytes"]
    assert alice.execute("create", group=group)["epoch"] == 0
    alice.execute("add", group=group, success=False, extra={"packages": [[package["bytes"], a_pin]]})
    add = alice.execute("add", group=group, extra={"packages": [[package["bytes"], b_pin]]})
    assert add["epoch"] == 1 and add["commit"] and add["welcome"]
    alice.execute("acceptPending", group=group, success=False, extra={"pins": [a_pin]})
    assert alice.execute("acceptPending", group=group, extra={"pins": [a_pin, b_pin]})["epoch"] == 1
    bob.execute("join", group=group, success=False,
                extra={"bytes": add["welcome"], "pins": [a_pin]})
    assert bob.execute("join", group=group, extra={"bytes": add["welcome"], "pins": [a_pin, b_pin]})["epoch"] == 1

    plaintext = list('{"text":"سلام MLS 🌱"}'.encode())
    encrypted = alice.execute("encrypt", group=group, extra={"bytes": plaintext})
    assert encrypted["epoch"] == 1 and encrypted["bytes"] != plaintext
    tampered = encrypted["bytes"][:]
    tampered[-1] ^= 1
    bob.execute("receive", group=group, success=False, extra={"bytes": tampered, "pins": [a_pin, b_pin]})
    message = bob.execute("receive", group=group, extra={"bytes": encrypted["bytes"], "pins": [a_pin, b_pin]})
    assert message["Application"]["sender"] == alice.device and message["Application"]["plaintext"] == plaintext
    bob.execute("receive", group=group, success=False, extra={"bytes": encrypted["bytes"], "pins": [a_pin, b_pin]})
    # Explicit restart restore: same encrypted state and key works through a
    # fresh client wrapper; altered wrapping key/device/generation/state cannot.
    reopened = Device(peer_bridge or bridge, "dev_fixture_bob", 23)
    reopened.state, reopened.generation = bob.state[:], bob.generation
    reopened.execute("pin", success=False, mutate=lambda r: r.update(key=[24] * 32))
    reopened.execute("pin", success=False, mutate=lambda r: r.update(generation=r["generation"] - 1))
    reopened.execute("pin", success=False, mutate=lambda r: r.update(device=list(b"other")))
    def tamper_state(r):
        r["state"] = r["state"][:]
        r["state"][-1] ^= 1
    reopened.execute("pin", success=False, mutate=tamper_state)
    assert reopened.execute("pin")["pin"] == b_pin
    back = reopened.execute("encrypt", group=group, extra={"bytes": list(b'{"text":"reply"}')})
    reply = alice.execute("receive", group=group, extra={"bytes": back["bytes"], "pins": [a_pin, b_pin]})
    assert reply["Application"]["sender"] == bob.device
    assert reply["Application"]["plaintext"] == list(b'{"text":"reply"}')

    removed = alice.execute("remove", group=group, extra={"remove": [bob.device]})
    assert removed["epoch"] == 2
    assert alice.execute("acceptPending", group=group, extra={"pins": [a_pin]})["epoch"] == 2
    # Removed recipient can process its own removal Commit from the old inbox,
    # but must not be able to encrypt or decrypt subsequent application.
    leave = reopened.execute("receive", group=group, extra={"bytes": removed["commit"], "pins": [a_pin]})
    assert leave["Commit"]["epoch"] == 2 and leave["Commit"]["active"] is False
    later = alice.execute("encrypt", group=group, extra={"bytes": list(b'{"text":"after removal"}')})
    assert later["epoch"] == 2
    reopened.execute("receive", group=group, success=False, extra={"bytes": later["bytes"], "pins": [a_pin]})
    reopened.execute("encrypt", group=group, success=False, extra={"bytes": list(b"not authorized")})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--library-dir", required=True, type=Path)
    parser.add_argument("--classes", required=True, type=Path)
    args = parser.parse_args()
    directory = args.library_dir.resolve()
    c = CBridge(directory / "libloom_mls.so")
    run_flow(c)
    print("Direct C ABI: real OpenMLS create/add/join/message/restart/remove PASS")
    jni = JniBridge(directory, args.classes.resolve())
    try:
        run_flow(jni)
        print("JNI: real OpenMLS create/add/join/message/restart/remove PASS")
        run_flow(c, jni)
        print("C ABI -> JNI and JNI -> C ABI encrypted group interoperability PASS")
    finally:
        jni.close()


if __name__ == "__main__":
    main()
