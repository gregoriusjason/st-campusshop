"""Repeat the existing probe with and without JaCoCo. Output: target/latency-pairs.csv."""

import argparse
import csv
import math
import subprocess
import tempfile
from collections import defaultdict
from pathlib import Path
from statistics import median

ROOT = Path(__file__).resolve().parents[1]
TARGET = ROOT / "target"
READS_PER_RUN = 500
# Start with JaCoCo on in two pairs and off in the other two.
ORDER = [("on", "off"), ("off", "on"), ("off", "on"), ("on", "off")]


def p95(values):
    rank = math.ceil(0.95 * len(values))
    return sorted(values)[rank - 1]


def summarise(path):
    processes = defaultdict(list)
    batches = defaultdict(list)
    with path.open() as stream:
        for row in csv.DictReader(stream):
            key = (int(row["pair"]), row["jacoco"])
            batch = int(row["batch"])
            elapsed_ms = int(row["elapsed_ns"]) / 1_000_000
            processes[key].append(elapsed_ms)
            batches[(*key, batch)].append(elapsed_ms)

    deltas = []
    print("pair  p95 on (ms)  p95 off (ms)  difference (ms)")
    for pair in range(1, len(ORDER) + 1):
        on = p95(processes[pair, "on"])
        off = p95(processes[pair, "off"])
        difference = on - off
        deltas.append(difference)
        print(f"{pair:>4}  {on:>11.3f}  {off:>12.3f}  {difference:>+15.3f}")
    batch_p95s = [p95(samples) for samples in batches.values()]
    print(f"Median paired difference: {median(deltas):+.3f} ms")
    print(f"Batch p95 range: {min(batch_p95s):.3f} to {max(batch_p95s):.3f} ms")
    readings = [reading for group in processes.values() for reading in group]
    over_target = sum(reading > 50 for reading in readings)
    print(f"Maximum: {max(readings):.3f} ms; reads above 50 ms: {over_target}")


def run_probe(directory, pair, order, mode):
    coverage_on = mode == "on"
    samples_path = TARGET / "archive-read-latency.csv"
    agent_data = directory / f"coverage-{pair}-{order}.exec"
    skip_coverage = "false" if coverage_on else "true"
    command = [
        "./mvnw", "-B", "-ntp", "-Dtest=ArchiveLatencyProbe",
        f"-Djacoco.destFile={agent_data}",
        f"-Djacoco.skip={skip_coverage}",
        "test",
    ]
    # clear old samples first so we only read results from this run
    samples_path.unlink(missing_ok=True)
    run = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE,
                         stderr=subprocess.STDOUT, text=True, timeout=180)
    if run.returncode:
        raise RuntimeError(run.stdout[-4000:])
    recorded = agent_data.exists() and agent_data.stat().st_size > 0
    if recorded != coverage_on:
        raise RuntimeError(f"Unexpected JaCoCo recording state in pair {pair}, mode {mode}")
    with samples_path.open() as samples:
        rows = list(csv.DictReader(samples))
    if len(rows) != READS_PER_RUN or any(row["status"] != "200" for row in rows):
        raise RuntimeError(f"Incomplete or unsuccessful sample in pair {pair}, mode {mode}")
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--summarise", type=Path, help="analyse an existing paired observations CSV")
    args = parser.parse_args()
    if args.summarise:
        summarise(args.summarise)
        return
    TARGET.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=TARGET) as temporary:
        run_directory = Path(temporary)
        output = run_directory / "latency-pairs.csv"
        with output.open("w", newline="") as stream:
            writer = csv.writer(stream, lineterminator="\n")
            writer.writerow(["pair", "order", "jacoco", "batch", "request", "status", "elapsed_ns"])
            for pair, modes in enumerate(ORDER, 1):
                for order, mode in enumerate(modes, 1):
                    rows = run_probe(run_directory, pair, order, mode)
                    for row in rows:
                        writer.writerow([pair, order, mode, row["batch"], row["request"],
                                         row["status"], row["elapsed_ns"]])
                    print(f"Pair {pair}, {mode}: verified {READS_PER_RUN} reads", flush=True)
        output.replace(TARGET / "latency-pairs.csv")
    summarise(TARGET / "latency-pairs.csv")


if __name__ == "__main__":
    main()
