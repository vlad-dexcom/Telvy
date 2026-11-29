#!/usr/bin/env python3
"""Prints init/index byte ranges (inclusive, as in DASH SegmentBase) and sizes of the fixture media as JSON."""
import json
import os
import sys


def mp4_ranges(data):
    pos, init_end, sidx = 0, None, None
    while pos < len(data):
        size = int.from_bytes(data[pos:pos + 4], "big")
        kind = data[pos + 4:pos + 8].decode("latin-1")
        if kind == "moov":
            init_end = pos + size - 1
        elif kind == "sidx" and sidx is None:
            sidx = (pos, pos + size - 1)
        pos += size
    return (0, init_end), sidx


def ebml_id(data, pos):
    first, length = data[pos], 1
    while not first & (0x80 >> (length - 1)):
        length += 1
    return int.from_bytes(data[pos:pos + length], "big"), pos + length


def ebml_size(data, pos):
    first, length = data[pos], 1
    while not first & (0x80 >> (length - 1)):
        length += 1
    value = first & (0xFF >> length)
    for b in data[pos + 1:pos + length]:
        value = (value << 8) | b
    return value, pos + length


def webm_ranges(data):
    _, pos = ebml_id(data, 0)  # EBML header
    size, pos = ebml_size(data, pos)
    pos += size
    segment_id, pos = ebml_id(data, pos)
    assert segment_id == 0x18538067
    _, pos = ebml_size(data, pos)
    # Everything before the Cues (SeekHead, Info, Tracks, Tags, Void) is the init segment, so the init and index
    # ranges are contiguous like YouTube's WebM formats.
    init_end, cues = None, None
    while pos < len(data):
        start = pos
        element, pos = ebml_id(data, pos)
        size, pos = ebml_size(data, pos)
        if element == 0x1C53BB6B:  # Cues
            init_end = start - 1
            cues = (start, pos + size - 1)
        elif element == 0x1F43B675:  # Cluster
            break
        pos += size
    return (0, init_end), cues


def main(directory):
    result = {}
    for name in sorted(os.listdir(directory)):
        path = os.path.join(directory, name)
        data = open(path, "rb").read()
        if name.endswith((".mp4", ".m4a")):
            init, index = mp4_ranges(data)
        elif name.endswith(".webm"):
            init, index = webm_ranges(data)
        else:
            continue
        assert init[1] is not None and index is not None, name
        result[name] = {"init": list(init), "index": list(index), "size": len(data)}
    json.dump(result, sys.stdout, indent=2, sort_keys=True)
    print()


if __name__ == "__main__":
    main(sys.argv[1])
