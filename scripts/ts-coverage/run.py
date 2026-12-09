#!/usr/bin/env python3
"""Run one fresh JVM per unit and combine the two emitters' TSV results."""

import argparse
import concurrent.futures
from collections import Counter
import pathlib
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=pathlib.Path, help="Shaded Basic CLI jar")
    parser.add_argument("units", type=pathlib.Path, help="TSV with a label and absolute source path per unit")
    parser.add_argument("output", type=pathlib.Path, help="Directory for TSV output and per-unit logs")
    parser.add_argument("--jobs", type=int, default=6)
    args = parser.parse_args()
    args.output = args.output.resolve()
    args.output.mkdir(parents=True, exist_ok=True)
    classes = args.output / "classes"
    classes.mkdir(exist_ok=True)
    source = pathlib.Path(__file__).resolve().parent / "TsCoverageScan.java"
    subprocess.run(["javac", "-cp", str(args.jar), "-d", str(classes), str(source)], check=True)
    units = [line.split("\t", 1) for line in args.units.read_text().splitlines() if line.strip()]

    def scan(item):
        index, (label, path) = item
        tsv = args.output / f"{index}.tsv"
        tsv.unlink(missing_ok=True)
        with (args.output / f"{index}.log").open("w") as log:
            cmd = [
                "java", "-XX:ActiveProcessorCount=2", "-Xmx1400m", "-cp", f"{classes}:{args.jar}",
                "com.servpp.sdk.basic.TsCoverageScan", label, path, str(tsv),
            ]
            try:
                completed = subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, timeout=600)
                error = f"exit {completed.returncode}" if completed.returncode else ""
            except subprocess.TimeoutExpired:
                error = "timeout after 600 seconds"
        if error or not tsv.exists():
            return f"{label}\tboth\tJVM_FAIL\t1\t{error or 'missing output'}\n"
        return tsv.read_text()

    counts = Counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.jobs) as executor:
        with (args.output / "out.tsv").open("w") as aggregate:
            for result in executor.map(scan, enumerate(units)):
                aggregate.write(result)
                aggregate.flush()
                for line in result.splitlines():
                    _, target, status, *_ = line.split("\t")
                    if status in {"OK", "COMPILE_FAIL", "JVM_FAIL"}:
                        counts[target, status] += 1
    print(f"{len(units)} units, {counts['both', 'COMPILE_FAIL']} native compilation failures")
    for target in ("ts-nest", "spring-mybatis"):
        print(f"{target}: {counts[target, 'OK']} zero-diagnostic units")
    if counts["both", "JVM_FAIL"]:
        raise SystemExit(f"{counts['both', 'JVM_FAIL']} JVM failures. See per-unit logs.")


if __name__ == "__main__":
    main()
