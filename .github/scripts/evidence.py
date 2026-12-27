import subprocess, sys
for row in open(sys.argv[1], encoding="utf-8").read().splitlines():
    name, line = row.split("\t")
    done = subprocess.run(line, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=60)
    print(f"## {name}\n   {line}\n   output={[l.strip() for l in done.stdout.splitlines() if l.strip()]} exit={done.returncode}")
