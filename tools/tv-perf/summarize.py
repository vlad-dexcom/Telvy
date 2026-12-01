#!/usr/bin/env python3
"""tv-performance §3.3: summarises tools/tv-perf/perf.sh output directories.

Usage: tools/tv-perf/summarize.py <out-dir>...

Pools the `dumpsys gfxinfo` frame-time HISTOGRAM and counters of every run (<scenario>.<run>.txt) per scenario and
prints jank % (frames that missed their deadline), p50/p90/p99 frame time (ms) and the median cold start (ms).
"""
import glob
import os
import re
import statistics
import sys


def parse(path):
    text = open(path).read()
    histogram = re.search(r"^HISTOGRAM: (.*)$", text, re.M).group(1)
    hist = {int(k[:-2]): int(v) for k, v in (item.split("=") for item in histogram.split())}
    total = int(re.search(r"Total frames rendered: (\d+)", text).group(1))
    janky = int(re.search(r"Janky frames: (\d+)", text).group(1))
    return hist, total, janky


def percentile(hist, q):
    count = sum(hist.values())
    seen = 0
    for bucket in sorted(hist):
        seen += hist[bucket]
        if seen >= q * count:
            return bucket
    return None


def main(dirs):
    print("| build | scenario | runs | frames | jank % | p50 | p90 | p99 |")
    print("|---|---|---|---|---|---|---|---|")
    for directory in dirs:
        label = os.path.basename(os.path.normpath(directory))
        scenarios = {}
        for path in sorted(glob.glob(os.path.join(directory, "*.[0-9]*.txt"))):
            scenarios.setdefault(os.path.basename(path).split(".")[0], []).append(parse(path))
        for scenario, runs in scenarios.items():
            pooled = {}
            for hist, _, _ in runs:
                for bucket, count in hist.items():
                    pooled[bucket] = pooled.get(bucket, 0) + count
            total = sum(r[1] for r in runs)
            janky = sum(r[2] for r in runs)
            jank = 100.0 * janky / total if total else 0.0
            print(
                f"| {label} | {scenario} | {len(runs)} | {total} | {jank:.1f} | "
                f"{percentile(pooled, .5)} | {percentile(pooled, .9)} | {percentile(pooled, .99)} |"
            )
        cold = os.path.join(directory, "cold.txt")
        if os.path.exists(cold):
            times = [int(t) for t in re.findall(r"TotalTime: (\d+)", open(cold).read())]
            if times:
                print(f"| {label} | cold start (median ms) | {len(times)} | | {statistics.median(times):.0f} | | | |")


if __name__ == "__main__":
    main(sys.argv[1:])
