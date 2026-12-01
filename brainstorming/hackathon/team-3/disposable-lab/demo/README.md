# Demo: a disposable lab, step by step

The loop the "Create lab" and "Destroy lab" injects automate ([tech design §5](../tech-design.md)), run by
hand with [`lab.sh`](./lab.sh) against a local platform and today's API: create Linux VMs, install the agent,
target them with an asset group, run an atomic testing as a dry run, destroy the VMs, keep the results.

It is the hackathon's safety net (§9: if the injector is not ready, the demo runs this) and the reference
Dev B's injector reproduces, one step per command.

## Prerequisites

- **Mac or Linux**: Lima and jq (`brew install lima jq`). **Windows**: Multipass, jq, Git Bash or WSL, and
  `PROVIDER=multipass GUEST_URL=http://<host address on the Multipass network>:8080` (not tested yet).
- The platform running locally: backend on `http://localhost:8080`, front on `http://localhost:3001`.
- **The URL the platform gives agents**, set to the one the VMs reach, in
  `openaev-api/src/main/resources/application-dev.properties`, then restart the backend:

  ```properties
  openaev.agent-url=http://host.lima.internal:8080
  ```

  Every job tells the implant where to download itself and where to report: by default `openaev.base-url`,
  `http://localhost:8080`, which inside a VM is the VM itself. Without it the implant file is empty and the
  atomic testing stays **Pending**. `./lab.sh check` verifies it. Agents running in Docker (the
  `linux-oaev-agent` of `openaev-dev`) cannot resolve `host.lima.internal`: stop them during the demo, or
  remove the line afterwards.
- `OPENAEV_ADMIN_TOKEN` set in `openaev-dev/.env`, or `TOKEN=<admin token>` in the environment.
- **The test to run**, created once in the platform: Atomic testing > Create > **Command line** inject,
  executor `sh`, no target, command:

  ```sh
  echo "ran on $(hostname) at $(date +%T)" >> /tmp/oaev-proof.txt
  ```

  Its id is the last part of its URL (`/admin/atomic_testings/<id>`). The demo never changes it: it runs a
  copy.

```bash
cd brainstorming/hackathon/team-3/disposable-lab/demo
./lab.sh check
```

The first VM creation downloads the Ubuntu 24.04 image (about 600 MB). Run `./lab.sh create warmup 1` then
`./lab.sh destroy warmup` before the demo, so the image is cached.

## The demo (about 6 minutes)

Keep three windows open: the terminal, the platform on **Assets > Endpoints**, and the platform on **Asset
groups**.

### 1. The pitch (30 s)

"I wrote a new test. I don't want to run it on a real machine: our Agent Lab lost a VM to an `rm -rf /`
inject. And the shared lab is busy. I want my own machines, for 10 minutes."

### 2. Create the lab (1 min)

```bash
./lab.sh create demo 2
```

Two Ubuntu VMs start in parallel, from the cloud image (about 1 minute on an M4, image cached):

```
VM             HOSTNAME       MACHINE-ID                         AGENT
lab-demo-1     lab-demo-1     686495d7b253478d9b7aef8c905fb959   inactive
lab-demo-2     lab-demo-2     6d3004a98f424a26afb69ff70eafad7d   inactive
```

Point at the **MACHINE-ID** column: two different values. VMs cloned from one another would share it and
become one endpoint in OpenAEV (tech design §4.1): that is why every lab VM is created, never cloned.

A third `./lab.sh create other 2` is refused: `MAX_VMS=3` is the lab quota.

### 3. Install the agent (1 min)

```bash
./lab.sh install demo
```

The platform's own Linux installer, the one on its install page, with the platform URL rewritten to
`http://host.lima.internal:8080` so the VMs reach the Mac.

### 4. Target the lab (30 s)

```bash
./lab.sh group demo
./lab.sh wait demo
```

- `group` creates the tags `lab`, `lab-destroyed`, `dry-run` and the dynamic asset group **Lab demo**:
  hostname starts with `lab-demo-` **and** not tagged `lab-destroyed`. Show its rule in the platform.
- `wait` waits for one endpoint with an active agent per VM, tags them `lab`, and lists the group's members.
  In the platform: `lab-demo-1` and `lab-demo-2` appear in Assets > Endpoints with the tag `lab`, and in the
  group.

Nobody picked endpoints by hand: the group finds the lab's machines by their names.

### 5. Run the test as a dry run (1–2 min)

```bash
./lab.sh run demo <atomic testing id>
./lab.sh results demo
```

- `run` copies the atomic testing, renames the copy `[dry-run] … (lab demo)`, tags it `dry-run`, targets the
  asset group **Lab demo** only, and launches it. Open the link it prints.
- `results` waits for the end (the agents ask for work every 30 seconds), then reads the proof file in each
  VM:

  ```
  lab-demo-1     ran on lab-demo-1 at 10:42:17
  lab-demo-2     ran on lab-demo-2 at 10:42:31
  ```

In the platform: one result per lab endpoint, and the tag `dry-run` on the atomic testing. The original
atomic testing is untouched and has no result (tech design §5.6: a dry run is never read as a real result).

### 6. Destroy the lab (30 s)

```bash
./lab.sh destroy demo
limactl list
```

The VMs are gone. In the platform:

- the results of `[dry-run] …` are still there;
- `lab-demo-1` and `lab-demo-2` are still in Assets > Endpoints, tagged `lab-destroyed`, their agents
  **inactive**: **deleting them would delete the results** (tech design §5.5). No API sets an agent's
  status, so `destroy` writes it in the platform's database, through `docker` or `podman`: in every running
  Postgres container, or in `DB_CONTAINER` when set (the update matches the lab's endpoint ids only, and
  prints the container it changed). Without it, the platform marks them inactive one hour after their last
  heartbeat;
- the asset group **Lab demo** is empty again: the next `create demo` fills it with the new VMs only.

### 7. Close (30 s)

"This is the loop. In the hackathon, it becomes two injects, Create lab and Destroy lab, in a scenario.
Then it moves to the XTM Composer catalog, then to cloud VMs and the GOAD lab" (tech design §6, §7).

## In one command

```bash
./lab.sh all demo 2 <atomic testing id>   # check, create, install, group, wait, run, results
./lab.sh destroy demo
```

## Useful commands

```bash
./lab.sh status demo     # VMs, hostnames, machine-ids, agent state
limactl list             # Lima's own view
limactl shell lab-demo-1 # a shell in a lab VM
ls ~/.oaev-lab           # what each lab created (asset group id, atomic testing id), and the VM logs
```

| Variable | Default | Use |
|---|---|---|
| `PROVIDER` | `lima` | `multipass` on Windows hosts |
| `OPENAEV_URL` | `http://localhost:8080` | The platform, as this machine sees it |
| `GUEST_URL` | `http://host.lima.internal:8080` (Lima) | The platform, as a lab VM sees it |
| `FRONT_URL` | `http://localhost:3001` | For the links the script prints |
| `TENANT` | the default tenant | Where the lab's endpoints, group and test live |
| `MAX_VMS` | `3` | Lab VMs allowed on this machine |
| `TOKEN` | `OPENAEV_ADMIN_TOKEN` from `openaev-dev/.env` | Admin API token |
| `DB_CONTAINER` | every running Postgres container | The platform's database, where `destroy` marks agents inactive |
