#!/usr/bin/env python3
"""Summarise async-profiler collapsed stacks restricted to benchmark threads (stacks containing CdBench/Bench)."""
import sys, collections
f = sys.argv[1]; pat = sys.argv[2] if len(sys.argv) > 2 else "com/servpp"; n = int(sys.argv[3]) if len(sys.argv) > 3 else 40
must = sys.argv[4] if len(sys.argv) > 4 else "Bench"
selfc = collections.Counter(); incl = collections.Counter(); total = 0; allt = 0
for line in open(f):
    stack, _, c = line.rstrip().rpartition(" ")
    c = int(c); allt += c
    if must not in stack: continue
    total += c
    frames = stack.split(";")
    selfc[frames[-1]] += c
    for fr in set(frames):
        if pat in fr: incl[fr] += c
print("ALL", allt, "BENCH", total)
print("--- self")
for fr, c in selfc.most_common(n): print(f"{100*c/total:5.1f}% {fr[:170]}")
print("--- inclusive", pat)
for fr, c in incl.most_common(n): print(f"{100*c/total:5.1f}% {fr[:170]}")
