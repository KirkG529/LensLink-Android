"""Check LensLink camera packets without storing microphone or camera contents."""
from collections import Counter, deque
import argparse
import json
import socket
import struct
import time

HEADER = struct.Struct(">4sBBHQI")

def packet(stream):
    header = stream.read(HEADER.size)
    if len(header) != HEADER.size:
        raise ValueError("Truncated header")
    magic, version, kind, flags, pts, size = HEADER.unpack(header)
    if magic != b"OBSC" or version != 1 or size > 16 * 1024 * 1024:
        raise ValueError("Invalid LensLink header")
    data = stream.read(size)
    if len(data) != size:
        raise ValueError("Truncated payload")
    return kind, flags, pts, data

def percentile(histogram, fraction):
    threshold = sum(histogram.values()) * fraction
    cumulative = 0
    for value, count in sorted(histogram.items()):
        cumulative += count
        if cumulative >= threshold:
            return value

def send_control(sock, body):
    data = json.dumps(body).encode()
    sock.sendall(HEADER.pack(b"OBSC", 1, 7, 0, 0, len(data)) + data)

def probe(host, seconds, mode, requested=None):
    with socket.create_connection((host, 9979), timeout=8) as sock, sock.makefile("rb") as reader:
        kind, _, _, body = packet(reader)
        assert kind == 1, "HELLO must be first"
        hello = json.loads(body)
        assert hello["protocol"] == 1
        counts = {}
        keyframes = 0
        previous = {}
        first = {}
        total_bytes = Counter()
        ages_ms = {kind: Counter() for kind in (3, 9, 10)}
        clock_samples = deque(maxlen=30)
        offset = None
        next_sync = 0
        sent = set()
        clock_ok = False
        config = None
        if hello.get("standby") and hello.get("armed"):
            send_control(sock, {"cmd": "start_stream"})
        if requested:
            send_control(sock, dict(cmd="set_format", **requested))
            deadline = time.monotonic() + 12
            while time.monotonic() < deadline:
                kind, _, _, data = packet(reader)
                if kind != 2:
                    continue
                cfg = json.loads(data)
                name = "4K" if cfg.get("height") == 2160 else str(cfg.get("height")) + "p"
                if all((name if k == "resolution" else cfg.get(k)) == v for k, v in requested.items()):
                    config = cfg
                    break
            else:
                raise AssertionError("Device did not confirm requested format")
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            now = time.perf_counter_ns()
            if now >= next_sync:
                sock.sendall(HEADER.pack(b"OBSC", 1, 5, 0, now, 0))
                sent.add(now)
                next_sync = now + 1_000_000_000
            kind, flags, pts, data = packet(reader)
            received = time.perf_counter_ns()
            counts[kind] = counts.get(kind, 0) + 1
            if kind == 6:
                clock, = struct.unpack(">Q", data)
                assert clock in sent, "Unexpected TIMESYNC echo"
                sent.remove(clock)
                clock_ok = True
                clock_samples.append((received - clock, pts - (clock + received) // 2))
                offset = min(clock_samples)[1]
            elif kind == 2:
                config = json.loads(data)
            elif kind in (3, 9, 10):
                assert pts >= previous.get(kind, 0), "Backwards timestamp"
                previous[kind] = pts
                first.setdefault(kind, pts)
                total_bytes[kind] += len(data)
                if offset is not None:
                    ages_ms[kind][round((received - pts + offset) / 1e6)] += 1
                if kind == 3:
                    assert config and data.startswith((b"\0\0\1", b"\0\0\0\1"))
                    keyframes += bool(flags & 1)
                else:
                    assert len(data) and len(data) % (4 if kind == 10 else 2) == 0
        metrics = {}
        if counts.get(3, 0) > 1 and previous[3] > first[3]:
            span = (previous[3] - first[3]) / 1e9
            metrics["video_fps"] = round((counts[3] - 1) / span, 2)
            metrics["video_mbps"] = round(total_bytes[3] * 8 / span / 1e6, 2)
        if clock_samples:
            metrics["best_recent_clock_rtt_ms"] = round(min(clock_samples)[0] / 1e6, 2)
        for kind, name in [(3, "video"), (9, "reference"), (10, "audio")]:
            if ages_ms[kind]:
                metrics[name + "_capture_to_receiver_ms"] = {
                    "p50": percentile(ages_ms[kind], .5), "p95": percentile(ages_ms[kind], .95)
                }
        print(json.dumps(dict(hello=hello, config=config, packets=counts, keyframes=keyframes,
                              clock_ok=clock_ok, metrics=metrics)))
        assert clock_ok and config and keyframes and counts.get(3, 0) > 1
        if mode != "off":
            assert counts.get(10 if mode == "mic" else 9, 0) > 1, "Missing audio"

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--seconds", type=float, default=5)
    parser.add_argument("--audio", choices=("mic", "reference", "off"), default="mic")
    parser.add_argument("--resolution", help="Camera format label, for example 1080p or 4K")
    parser.add_argument("--fps", type=int)
    parser.add_argument("--codec", choices=("h264", "hevc"))
    args = parser.parse_args()
    requested = {k: v for k, v in vars(args).items() if k in ("resolution", "fps", "codec") and v is not None}
    probe(args.host, args.seconds, args.audio, requested)
