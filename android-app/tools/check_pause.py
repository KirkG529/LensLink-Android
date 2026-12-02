"""Verify the live pause/resume wire sequence and decode its picture. Requires PyAV."""
import argparse
import hashlib
import json
import socket
import time

import av
from probe import packet, send_control


def connect(host):
    sock = socket.create_connection((host, 9979), timeout=8)
    stream = sock.makefile("rb")
    try:
        kind, _, _, data = packet(stream)
        assert kind == 1 and not json.loads(data).get("standby"), "Start the camera before running this check"
    except BaseException:
        stream.close()
        sock.close()
        raise
    return sock, stream


def expect(stream, predicate, seconds=12):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        entry = packet(stream)
        if predicate(entry):
            return entry
    raise AssertionError("Timed out waiting for the requested stream state")


def check_picture(data, config):
    decoder = av.CodecContext.create(config["codec"], "r")
    frames = decoder.decode(av.Packet(data)) + decoder.decode(None)
    assert len(frames) == 1
    frame = frames[0]
    width, height = frame.width, frame.height
    assert (width, height) == (config["width"], config["height"])
    y, u, v = frame.reformat(format="yuv420p").planes
    luma = bytes(y)
    def value(x, row):
        return luma[row * y.line_size + x]

    short = min(width, height)
    left_bar = width // 2 - short // 22 // 2 - short // 14 // 2
    right_bar = width - left_bar
    assert min(value(left_bar, height // 2), value(right_bar, height // 2)) > 195, "Missing pause glyph"
    assert value(width // 2, height // 2) < 145, "Missing dark gap between the bars"
    for plane in (u, v):
        content = bytes(plane)
        samples = [content[row * plane.line_size + x] for row in range(0, plane.height, 16)
                   for x in range(0, plane.width, 16)]
        assert max(abs(sample - 128) for sample in samples) < 8, "Hold is not grayscale"


def run(host, codec=None, resolution=None, change_format=False):
    sock, stream = connect(host)
    try:
        config = json.loads(expect(stream, lambda p: p[0] == 2)[3])
        if codec or resolution:
            changes = {k: v for k, v in (("codec", codec), ("resolution", resolution)) if v}
            send_control(sock, dict(cmd="set_format", **changes))
            config = json.loads(expect(stream, lambda p: p[0] == 2)[3])
            assert not codec or config["codec"] == codec
            assert not resolution or resolution == ("4K" if config["height"] == 2160 else f'{config["height"]}p')
        expect(stream, lambda p: p[0] == 3 and p[1] & 1)
        expect(stream, lambda p: p[0] == 3 and not p[1] & 1)
        send_control(sock, {"cmd": "pause_stream"})
        expect(stream, lambda p: p[0] == 8 and json.loads(p[3]).get("paused"))
        times, first_hash, audio = [], None, 0
        deadline = time.monotonic() + 14
        while len(times) < 3 and time.monotonic() < deadline:
            kind, flags, pts, data = packet(stream)
            if kind == 10:
                audio += 1
            if kind != 3:
                continue
            assert flags & 1
            digest = hashlib.sha256(data).digest()
            if first_hash is None:
                first_hash = digest
                check_picture(data, config)
            assert first_hash == digest, "Live picture leaked through pause"
            times.append(pts)
        assert len(times) == 3 and audio > 5, "Missing held frames or playable audio"
        intervals = [(b - a) / 1e9 for a, b in zip(times, times[1:])]
        assert all(.7 < interval < 1.6 for interval in intervals), intervals
        stream.close()
        sock.close()
        time.sleep(.35)
        sock, stream = connect(host)
        expect(stream, lambda p: p[0] == 2)
        kind, flags, pts, data = expect(stream, lambda p: p[0] == 3)
        assert flags & 1 and hashlib.sha256(data).digest() == first_hash
        if change_format:
            original = "4K" if config["height"] == 2160 else str(config["height"]) + "p"
            for size in ("720p" if original != "720p" else "1080p", original):
                send_control(sock, {"cmd": "set_format", "resolution": size})
                fmt = json.loads(expect(stream, lambda p: p[0] == 2)[3])
                assert fmt["height"] == (2160 if size == "4K" else int(size[:-1]))
                expect(stream, lambda p: p[0] == 8 and json.loads(p[3]).get("pauseReason") == "user")
                _, flags, pts, data = expect(stream, lambda p: p[0] == 3)
                assert flags & 1
                check_picture(data, fmt)
        send_control(sock, {"cmd": "resume_stream"})
        expect(stream, lambda p: p[0] == 8 and not json.loads(p[3]).get("paused"))
        first = expect(stream, lambda p: p[0] == 3)
        assert first[1] & 1 and first[2] > pts and hashlib.sha256(first[3]).digest() != first_hash
        expect(stream, lambda p: p[0] == 3 and not p[1] & 1)
        send_control(sock, {"cmd": "pause_stream"})
        send_control(sock, {"cmd": "resume_stream"})
        expect(stream, lambda p: p[0] == 8 and json.loads(p[3]).get("paused"))
        expect(stream, lambda p: p[0] == 8 and not json.loads(p[3]).get("paused"))
        expect(stream, lambda p: p[0] == 3 and p[1] & 1)
        expect(stream, lambda p: p[0] == 3 and not p[1] & 1)
        print(json.dumps(dict(rapid_resume=True, paused_format_change=change_format, codec=config["codec"], width=config["width"], height=config["height"],
                              hold_intervals=intervals, audio_packets=audio, reconnect=True, resume_key=True)))
    finally:
        if sock.fileno() != -1:
            try:
                send_control(sock, {"cmd": "resume_stream"})
            except OSError:
                pass
        stream.close()
        sock.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--codec", choices=("h264", "hevc"))
    parser.add_argument("--resolution")
    parser.add_argument("--change-format", action="store_true", help="Switch resolution while held and restore it")
    args = parser.parse_args()
    run(args.host, args.codec, args.resolution, args.change_format)
