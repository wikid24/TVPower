#!/usr/bin/env python3
"""Zero-dependency E2E smoke test for TV Power PC Server (Linux).

Exercises UDP discovery, 6-digit PIN pairing, V2 ChaCha20-Poly1305 AEAD
authentication, encrypted TCP commands (ping, audio, now-playing, apps,
mouse/keyboard), 28-byte HMAC-authenticated UDP pointer motion, and optional
/dev/uinput virtual Xbox 360 gamepad.

Modes:
  python3 e2e-smoke.py self-test [--bin /usr/bin/tvpower-server] [--expect-uinput]
  python3 e2e-smoke.py pair-req <host> [--offset N]
  python3 e2e-smoke.py run <host> <6-digit-pin|token> [--offset N] [--no-uinput]
"""

import hashlib
import hmac
import json
import os
import re
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

DISCOVERY_PORT = 47890
TCP_PORT = 47891
UDP_PORT = 47892

OP_PAIR_REQ = 0x01
OP_PAIR_VERIFY = 0x02
OP_AUTH_INIT = 0x04
OP_AUTH_PROOF = 0x05
OP_ENC_FRAME = 0x7E
OP_MOUSE_MOVE = 0x10
OP_KEY_TAP = 0x21
OP_RELEASE_ALL = 0x25
OP_LIST_APPS = 0x28
OP_GET_APP_ICON = 0x2A
OP_GET_AUDIO = 0x2C
OP_SET_AUDIO_VOLUME = 0x2E
OP_GET_NOW_PLAYING = 0x2F
OP_PING = 0x30
OP_GAMEPAD_ENABLE = 0x31

OP_PAIR_CHALLENGE = 0x81
OP_PAIR_OK = 0x82
OP_AUTH_OK = 0x84
OP_AUTH_CHALLENGE = 0x85
OP_APP_LIST_CHUNK = 0x91
OP_APP_ICON_CHUNK = 0x93
OP_AUDIO_STATE = 0x94
OP_NOW_PLAYING_STATE = 0x95
OP_GAMEPAD_STATUS = 0x96
OP_PONG = 0xB0


def _rotl32(v, c):
    return ((v << c) & 0xFFFFFFFF) | (v >> (32 - c))


def _qround(x, a, b, c, d):
    x[a] = (x[a] + x[b]) & 0xFFFFFFFF
    x[d] = _rotl32(x[d] ^ x[a], 16)
    x[c] = (x[c] + x[d]) & 0xFFFFFFFF
    x[b] = _rotl32(x[b] ^ x[c], 12)
    x[a] = (x[a] + x[b]) & 0xFFFFFFFF
    x[d] = _rotl32(x[d] ^ x[a], 8)
    x[c] = (x[c] + x[d]) & 0xFFFFFFFF
    x[b] = _rotl32(x[b] ^ x[c], 7)


def chacha20_block(key: bytes, counter: int, nonce: bytes) -> bytes:
    state = list(
        struct.unpack(
            "<4I8II3I", b"expand 32-byte k" + key + struct.pack("<I", counter) + nonce
        )
    )
    w = state[:]
    for _ in range(10):
        _qround(w, 0, 4, 8, 12)
        _qround(w, 1, 5, 9, 13)
        _qround(w, 2, 6, 10, 14)
        _qround(w, 3, 7, 11, 15)
        _qround(w, 0, 5, 10, 15)
        _qround(w, 1, 6, 11, 12)
        _qround(w, 2, 7, 8, 13)
        _qround(w, 3, 4, 9, 14)
    out = [(w[i] + state[i]) & 0xFFFFFFFF for i in range(16)]
    return struct.pack("<16I", *out)


def chacha20_xor(key: bytes, counter: int, nonce: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    off = 0
    ctr = counter
    while off < len(data):
        blk = chacha20_block(key, ctr, nonce)
        ctr = (ctr + 1) & 0xFFFFFFFF
        take = min(64, len(data) - off)
        for i in range(take):
            out[off + i] = data[off + i] ^ blk[i]
        off += take
    return bytes(out)


def poly1305_mac(otk: bytes, msg: bytes) -> bytes:
    r = int.from_bytes(otk[:16], "little") & 0x0FFFFFFC0FFFFFFC0FFFFFFC0FFFFFFF
    s = int.from_bytes(otk[16:32], "little")
    p = (1 << 130) - 5
    acc = 0
    for i in range(0, len(msg), 16):
        chunk = msg[i : i + 16]
        n = int.from_bytes(chunk + b"\x01", "little")
        acc = ((acc + n) * r) % p
    return ((acc + s) & ((1 << 128) - 1)).to_bytes(16, "little")


def _pad16(b: bytes) -> bytes:
    rem = len(b) % 16
    return b if rem == 0 else b + bytes(16 - rem)


def aead_seal(key: bytes, nonce: bytes, aad: bytes, plain: bytes) -> bytes:
    otk = chacha20_block(key, 0, nonce)[:32]
    ct = chacha20_xor(key, 1, nonce, plain)
    mac_data = _pad16(aad) + _pad16(ct) + struct.pack("<QQ", len(aad), len(ct))
    return ct + poly1305_mac(otk, mac_data)


def aead_open(key: bytes, nonce: bytes, aad: bytes, sealed: bytes) -> bytes:
    ct, tag = sealed[:-16], sealed[-16:]
    otk = chacha20_block(key, 0, nonce)[:32]
    mac_data = _pad16(aad) + _pad16(ct) + struct.pack("<QQ", len(aad), len(ct))
    expected = poly1305_mac(otk, mac_data)
    if not hmac.compare_digest(expected, tag):
        raise ValueError("AEAD tag mismatch")
    return chacha20_xor(key, 1, nonce, ct)


def hmac_sha256(key: bytes, *parts: bytes) -> bytes:
    m = hmac.new(key, digestmod=hashlib.sha256)
    for p in parts:
        m.update(p)
    return m.digest()


class SessionCipher:
    def __init__(self, token: str, cn: bytes, sn: bytes):
        tk = token.encode("utf-8")
        self.tx_key = hmac_sha256(tk, b"TVPOWER_C2S_KEY_V2", cn, sn)
        self.rx_key = hmac_sha256(tk, b"TVPOWER_S2C_KEY_V2", cn, sn)
        self.udp_mac_key = hmac_sha256(tk, b"TVPOWER_UDP_KEY_V2", cn, sn)
        self.tx_ctr = 1
        self.rx_ctr = 1

    def encrypt(self, op: int, payload: bytes) -> bytes:
        ctr = self.tx_ctr
        self.tx_ctr += 1
        aad = struct.pack(">Q", ctr)
        nonce = b"\x00\x00\x00\x00" + aad
        return aead_seal(self.tx_key, nonce, aad, bytes([op]) + payload)

    def decrypt(self, sealed: bytes):
        ctr = self.rx_ctr
        self.rx_ctr += 1
        aad = struct.pack(">Q", ctr)
        nonce = b"\x00\x00\x00\x00" + aad
        plain = aead_open(self.rx_key, nonce, aad, sealed)
        return plain[0], plain[1:]


def send_frame(sock, op, payload=b"", cipher=None):
    body = (
        (bytes([OP_ENC_FRAME]) + cipher.encrypt(op, payload))
        if cipher
        else (bytes([op]) + payload)
    )
    sock.sendall(struct.pack(">H", len(body)) + body)


def recv_exact(sock, n):
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError("Socket closed")
        buf.extend(chunk)
    return bytes(buf)


def recv_frame(sock, cipher=None):
    length = struct.unpack(">H", recv_exact(sock, 2))[0]
    body = recv_exact(sock, length)
    op, payload = body[0], body[1:]
    if cipher:
        assert op == OP_ENC_FRAME, f"Expected OP_ENC_FRAME, got 0x{op:02X}"
        return cipher.decrypt(payload)
    return op, payload


def wait_for_op(sock, wanted_op, cipher=None, timeout=6.0):
    sock.settimeout(timeout)
    deadline = time.time() + timeout
    while time.time() < deadline:
        op, payload = recv_frame(sock, cipher)
        if op == wanted_op:
            return payload
    raise TimeoutError(f"Timed out waiting for op 0x{wanted_op:02X}")


def pair_req(host: str):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(3.0)
    s.sendto(b"TVPOWER_PC_DISCOVER", (host, DISCOVERY_PORT))
    data, addr = s.recvfrom(512)
    s.close()
    text = data.decode("utf-8", errors="replace")
    print(f"[PASS] UDP Discovery from {addr}: {text}")
    expected_os = "|macos|" if sys.platform == "darwin" else "|linux|"
    assert text.startswith("TVPOWER_PC_HERE") and expected_os in text.lower()

    sock = socket.create_connection((host, TCP_PORT), timeout=5.0)
    send_frame(sock, OP_PAIR_REQ, b"E2ESmokeClient")
    op, payload = recv_frame(sock)
    sock.close()
    assert op == OP_PAIR_CHALLENGE, f"Expected OP_PAIR_CHALLENGE, got 0x{op:02X}: {payload}"
    print("[PASS] OP_PAIR_REQ -> OP_PAIR_CHALLENGE")


def run_full(host: str, pin_or_token: str, expect_uinput: bool = True, check_apps: bool = True):
    if len(pin_or_token) == 6 and pin_or_token.isdigit():
        sock = socket.create_connection((host, TCP_PORT), timeout=5.0)
        send_frame(sock, OP_PAIR_VERIFY, pin_or_token.encode("ascii") + b"E2ESmokeClient")
        op, payload = recv_frame(sock)
        sock.close()
        assert op == OP_PAIR_OK, f"Expected OP_PAIR_OK, got 0x{op:02X}: {payload}"
        token = payload[:-8].decode("ascii")
        print(f"[PASS] OP_PAIR_VERIFY -> OP_PAIR_OK (token len={len(token)})")
    else:
        token = pin_or_token

    sock = socket.create_connection((host, TCP_PORT), timeout=5.0)
    cn = os.urandom(16)
    send_frame(sock, OP_AUTH_INIT, cn)
    op, payload = recv_frame(sock)
    assert op == OP_AUTH_CHALLENGE and len(payload) == 16, f"Bad challenge: 0x{op:02X}"
    sn = payload
    proof = hmac_sha256(token.encode("utf-8"), b"TVPOWER_AUTH_V2", cn, sn)
    cipher = SessionCipher(token, cn, sn)
    send_frame(sock, OP_AUTH_PROOF, proof)
    op, payload = recv_frame(sock, cipher)
    assert op == OP_AUTH_OK, f"Expected OP_AUTH_OK, got 0x{op:02X}: {payload}"
    udp_key = payload[:8]
    caps = payload[8] if len(payload) > 8 else 0
    print(
        f"[PASS] V2 ChaCha20-Poly1305 Auth OK! caps=0x{caps:02X} "
        f"(repeat={bool(caps&1)} apps={bool(caps&2)} audio={bool(caps&4)} "
        f"np={bool(caps&8)} gamepad={bool(caps&16)} hold={bool(caps&32)} enc={bool(caps&64)})"
    )
    assert (caps & 0x40) != 0

    send_frame(sock, OP_PING, b"", cipher)
    wait_for_op(sock, OP_PONG, cipher)
    print("[PASS] Encrypted OP_PING -> OP_PONG")

    if caps & 0x04:
        send_frame(sock, OP_GET_AUDIO, b"", cipher)
        audio = json.loads(wait_for_op(sock, OP_AUDIO_STATE, cipher).decode("utf-8"))
        print(
            f"[PASS] OP_GET_AUDIO: v={audio['v']}% m={audio['m']} "
            f"active={audio['a']} sinks={len(audio['d'])}"
        )
        if audio["d"]:
            orig_vol, orig_mute = audio["v"], audio["m"]
            test_vol = 60 if orig_vol != 60 else 50
            send_frame(sock, OP_SET_AUDIO_VOLUME, bytes([test_vol, 0]), cipher)
            av = json.loads(wait_for_op(sock, OP_AUDIO_STATE, cipher).decode("utf-8"))
            if sys.platform == "darwin" and av["v"] == orig_vol:
                print(f"[INFO] macOS audio output is fixed-volume (read-only on runner: {orig_vol}%)")
            else:
                assert abs(av["v"] - test_vol) <= 2, f"Expected {test_vol}, got {av['v']}"
                send_frame(
                    sock, OP_SET_AUDIO_VOLUME, bytes([orig_vol, 1 if orig_mute else 2]), cipher
                )
                wait_for_op(sock, OP_AUDIO_STATE, cipher)
                print(f"[PASS] OP_SET_AUDIO_VOLUME ({test_vol}% -> restored {orig_vol}%)")

    if caps & 0x08:
        send_frame(sock, OP_GET_NOW_PLAYING, b"", cipher)
        np_json = json.loads(wait_for_op(sock, OP_NOW_PLAYING_STATE, cipher).decode("utf-8"))
        print(f"[PASS] OP_GET_NOW_PLAYING: {np_json}")

    send_frame(sock, OP_LIST_APPS, b"", cipher)
    chunks = bytearray()
    while True:
        chunk = wait_for_op(sock, OP_APP_LIST_CHUNK, cipher, timeout=8.0)
        flags, data = chunk[0], chunk[1:]
        chunks.extend(data)
        if flags & 0x01:
            break
    apps = json.loads(chunks.decode("utf-8"))
    print(f"[PASS] OP_LIST_APPS: {len(apps)} desktop apps")
    if check_apps and apps:
        found_icon = False
        for cand in apps[:20]:
            app_id = cand.get("id") or cand.get("i")
            send_frame(sock, OP_GET_APP_ICON, app_id.encode("utf-8"), cipher)
            ib = bytearray()
            while True:
                chunk = wait_for_op(sock, OP_APP_ICON_CHUNK, cipher, timeout=5.0)
                flags, data = chunk[0], chunk[1:]
                ib.extend(data)
                if flags & 0x01:
                    break
            if len(ib) > 0:
                is_png = ib.startswith(b"\x89PNG\r\n\x1a\n")
                print(f"[PASS] OP_GET_APP_ICON '{cand['n']}': {len(ib)} B (PNG={is_png})")
                assert is_png
                found_icon = True
                break
        if sys.platform == "darwin":
            assert found_icon, "Expected at least one macOS app icon PNG from OP_GET_APP_ICON"

    send_frame(sock, OP_MOUSE_MOVE, struct.pack(">hhbb", 2, 0, 0, 0), cipher)
    send_frame(sock, OP_MOUSE_MOVE, struct.pack(">hhbb", -2, 0, 0, 0), cipher)
    udp_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    for seq, (dx, dy) in [(1, (3, 0)), (2, (-3, 0))]:
        body = b"TP" + udp_key + struct.pack(">Ihhbb", seq, dx, dy, 0, 0)
        tag = hmac_sha256(cipher.udp_mac_key, body)[:8]
        udp_sock.sendto(body + tag, (host, UDP_PORT))
    send_frame(sock, OP_KEY_TAP, bytes([0x00, 0xE1]), cipher)
    send_frame(sock, OP_RELEASE_ALL, b"", cipher)
    print("[PASS] Encrypted TCP + Authenticated 28-byte UDP motion + key tap")

    if expect_uinput:
        send_frame(sock, OP_GAMEPAD_ENABLE, bytes([1]), cipher)
        gp_st = wait_for_op(sock, OP_GAMEPAD_STATUS, cipher)[0]
        assert gp_st == 1, f"Expected NATIVE_ACTIVE(1), got {gp_st}"
        gp_body = b"TG" + udp_key + struct.pack(">IHBBhhhh", 1, 0, 0, 0, 0, 0, 0, 0)
        gp_tag = hmac_sha256(cipher.udp_mac_key, gp_body)[:8]
        udp_sock.sendto(gp_body + gp_tag, (host, UDP_PORT))
        send_frame(sock, OP_GAMEPAD_ENABLE, bytes([0]), cipher)
        gp_off = wait_for_op(sock, OP_GAMEPAD_STATUS, cipher)[0]
        assert gp_off == 0, f"Expected INACTIVE(0), got {gp_off}"
        print("[PASS] Virtual Xbox 360 Gamepad (/dev/uinput) enable -> UDP report -> disable")

    udp_sock.close()
    sock.close()
    print(f"=== ALL E2E TESTS PASSED ON {host} ===")


def verify_discovery_and_local_pair_blocked(host: str):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(3.0)
    s.sendto(b"TVPOWER_PC_DISCOVER", (host, DISCOVERY_PORT))
    data, addr = s.recvfrom(512)
    s.close()
    text = data.decode("utf-8", errors="replace")
    print(f"[PASS] UDP Discovery from {addr}: {text}")
    expected_os = "|macos|" if sys.platform == "darwin" else "|linux|"
    assert text.startswith("TVPOWER_PC_HERE") and expected_os in text.lower(), (
        f"Expected {expected_os} in discovery reply: {text}"
    )

    sock = socket.create_connection((host, TCP_PORT), timeout=5.0)
    send_frame(sock, OP_PAIR_REQ, b"E2ESmokeClient")
    op, payload = recv_frame(sock)
    sock.close()
    assert op == 0x83 and b"Local pairing not permitted" in payload, (
        f"Expected local pairing rejection (0x83), got 0x{op:02X}: {payload}"
    )
    print("[PASS] Security check: local OP_PAIR_REQ properly rejected (0x83)")


def self_test(binary: str, expect_uinput: bool):
    with tempfile.TemporaryDirectory(prefix="tvpower-e2e-") as tmp_home:
        test_token = os.urandom(32).hex()
        is_root = hasattr(os, "geteuid") and os.geteuid() == 0
        if sys.platform == "darwin":
            token_dir = os.path.join(tmp_home, "Library", "Application Support", "TVPower")
            token_file = os.path.join(token_dir, "paired_tokens.txt")
        elif is_root:
            token_dir = "/var/lib/tvpower-server"
            token_file = os.path.join(token_dir, "tokens.txt")
        else:
            token_dir = os.path.join(tmp_home, ".config", "tvpower-server")
            token_file = os.path.join(token_dir, "tokens.txt")

        os.makedirs(token_dir, mode=0o700, exist_ok=True)
        v2_pins_file = os.path.join(token_dir, "tokens_v2.txt")
        prev_tokens = None
        prev_v2_pins = None
        if is_root and os.path.exists(token_file):
            with open(token_file, "r", encoding="utf-8") as f:
                prev_tokens = f.read()
        if is_root and os.path.exists(v2_pins_file):
            with open(v2_pins_file, "r", encoding="utf-8") as f:
                prev_v2_pins = f.read()

        proc = None
        try:
            with open(token_file, "w", encoding="utf-8") as f:
                f.write(test_token + "\n")
            os.chmod(token_file, 0o600)

            env = os.environ.copy()
            env["HOME"] = tmp_home
            env["XDG_CONFIG_HOME"] = os.path.join(tmp_home, ".config")
            proc = subprocess.Popen(
                [binary, "--headless"],
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
                env=env,
            )
            lines = []
            host_box = []
            ready_ev = threading.Event()

            def reader():
                assert proc is not None and proc.stdout is not None
                for line in proc.stdout:
                    lines.append(line.rstrip())
                    print(f"[server] {line.rstrip()}", flush=True)
                    if "listening on" in line.lower():
                        hm = re.search(r"listening on\s+(\d+\.\d+\.\d+\.\d+)", line, re.IGNORECASE)
                        if hm:
                            host_box.append(hm.group(1))
                        ready_ev.set()

            t = threading.Thread(target=reader, daemon=True)
            t.start()
            if not ready_ev.wait(timeout=8.0):
                raise RuntimeError("Server did not start listening. Output:\n" + "\n".join(lines))
            target_host = host_box[0] if host_box else "127.0.0.1"
            verify_discovery_and_local_pair_blocked(target_host)
            run_full(target_host, test_token, expect_uinput=expect_uinput, check_apps=True)
        finally:
            if proc is not None:
                proc.terminate()
                try:
                    proc.wait(timeout=5.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
            if is_root:
                if prev_tokens is not None:
                    with open(token_file, "w", encoding="utf-8") as f:
                        f.write(prev_tokens)
                    os.chmod(token_file, 0o600)
                elif os.path.exists(token_file):
                    os.remove(token_file)
                if prev_v2_pins is not None:
                    with open(v2_pins_file, "w", encoding="utf-8") as f:
                        f.write(prev_v2_pins)
                    os.chmod(v2_pins_file, 0o600)
                elif os.path.exists(v2_pins_file):
                    try:
                        os.remove(v2_pins_file)
                    except OSError:
                        pass


if __name__ == "__main__":
    if "--offset" in sys.argv:
        idx = sys.argv.index("--offset")
        off = int(sys.argv[idx + 1])
        DISCOVERY_PORT += off
        TCP_PORT += off
        UDP_PORT += off
    mode = sys.argv[1] if len(sys.argv) > 1 else "self-test"
    if mode == "self-test":
        binary = "/usr/bin/tvpower-server"
        if "--bin" in sys.argv:
            binary = sys.argv[sys.argv.index("--bin") + 1]
        self_test(binary, expect_uinput="--expect-uinput" in sys.argv)
    elif mode == "pair-req":
        pair_req(sys.argv[2])
    elif mode == "run":
        run_full(sys.argv[2], sys.argv[3], expect_uinput="--no-uinput" not in sys.argv)
    else:
        sys.exit(f"Unknown mode: {mode}")
