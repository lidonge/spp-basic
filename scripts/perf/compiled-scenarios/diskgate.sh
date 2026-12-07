#!/bin/bash
# usage: diskgate.sh <log> <tag>  -> logs nvme0n1 iostat (5 s) + top disk writers (pidstat -d 5 s)
{
echo "# $(date -Is) $2 iostat nvme0n1 (5 s):"
iostat -x -d nvme0n1 5 2 | awk '/nvme0n1/{l=$0} END{print "#   " l}'
echo "# $2 top writers (pidstat -d 5 s, kB_wr/s):"
pidstat -d 5 1 2>/dev/null | awk '$1=="Average:" && $5+0>100 {print}' | sort -k5 -nr | head -8 | while read a uid pid rd wr cc dl cmd; do echo "#   pid=$pid uid=$uid wr_kB/s=$wr cmd=$cmd $(ps -o args= -p $pid 2>/dev/null | cut -c1-90)"; done
} >> $1
