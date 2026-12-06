#!/usr/bin/env bash
#
# Disposable lab, step by step: the loop the "Create lab" and "Destroy lab" injects
# automate (../tech-design.md §5), run by hand against a local platform with
# today's API. Lima on macOS and Linux; Multipass on Windows hosts with
# PROVIDER=multipass. Walkthrough: README.md next to this file.
#
#     ./lab.sh check                          prerequisites
#     ./lab.sh create demo 2                  2 Linux VMs: lab-demo-1, lab-demo-2
#     ./lab.sh install demo                   install the agent in each VM
#     ./lab.sh group demo                     tags and the dynamic asset group "Lab demo"
#     ./lab.sh wait demo                      one active endpoint per VM, tagged "lab"
#     ./lab.sh run demo <atomic testing id>   copy it, target the lab, tag it dry-run, launch
#     ./lab.sh results demo                   wait for the end, show where it ran
#     ./lab.sh destroy demo                   tag the endpoints lab-destroyed, delete the VMs
#     ./lab.sh status demo                    VMs, hostnames, machine-ids, agents
#     ./lab.sh all demo 2 <atomic testing id> create to results in a row
#

set -euo pipefail

PROVIDER="${PROVIDER:-lima}"
# The platform as this machine sees it, and as a lab VM sees the same platform.
OPENAEV_URL="${OPENAEV_URL:-http://localhost:8080}"
FRONT_URL="${FRONT_URL:-http://localhost:3001}"
case "$PROVIDER" in
  lima) GUEST_URL="${GUEST_URL:-http://host.lima.internal:8080}" ;;
  multipass) GUEST_URL="${GUEST_URL:-}" ;;
  *) echo "PROVIDER must be lima or multipass" >&2; exit 1 ;;
esac
TENANT="${TENANT:-2cffad3a-0001-4078-b0e2-ef74274022c3}"
MAX_VMS="${MAX_VMS:-3}"
STATE_DIR="${STATE_DIR:-$HOME/.oaev-lab}"
# The platform's database container, used only to mark destroyed agents inactive. Default: every running
# Postgres container (the update matches the lab's endpoint ids, which exist in one database only).
DB_CONTAINER="${DB_CONTAINER:-}"
# Falls back to OPENAEV_ADMIN_TOKEN in openaev-dev/.env (gitignored, per developer).
if [ -z "${TOKEN:-}" ]; then
  ENV_FILE="$(dirname "$0")/../../../../../openaev-dev/.env"
  [ -f "$ENV_FILE" ] && TOKEN="$(grep -E '^OPENAEV_ADMIN_TOKEN=' "$ENV_FILE" | tail -n1 | cut -d= -f2-)"
fi

AGENT_SERVICE=openaev-agent
PROOF_FILE=/tmp/oaev-proof.txt
TIMEOUT_SECONDS=600

die() { printf '\033[31m%s\033[0m\n' "$*" >&2; exit 1; }
title() { printf '\n\033[1m== %s\033[0m\n' "$*"; }
need_lab() { [ -n "${1:-}" ] || die "missing lab name"; }

# -- Provider: the four operations of LabProvider (tech design §5.3) --

vm_create() {
  case "$PROVIDER" in
    lima) limactl start --name="$1" --cpus=2 --memory=2 --disk=20 --tty=false template:ubuntu-24.04 ;;
    multipass) multipass launch 24.04 --name "$1" --cpus 2 --memory 2G --disk 20G ;;
  esac
}

# Runs the shell script read on stdin as root in a VM.
vm_root() {
  case "$PROVIDER" in
    lima) limactl shell --workdir / "$1" sudo sh ;;
    multipass) multipass exec "$1" -- sudo sh ;;
  esac
}

vm_delete() {
  case "$PROVIDER" in
    lima) limactl delete --force "$1" ;;
    multipass) multipass delete --purge "$1" ;;
  esac
}

vm_list() {
  case "$PROVIDER" in
    lima) limactl list --format '{{.Name}}' 2>/dev/null ;;
    multipass) multipass list --format csv | tail -n +2 | cut -d, -f1 ;;
  esac | grep "^$1" || true
}

lab_vms() { vm_list "lab-$1-"; }

# -- Platform API --

api() {
  local method="$1" path="$2" body="${3:-}" out
  if ! out="$(curl -sS --fail-with-body -X "$method" \
    -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
    ${body:+--data "$body"} "${OPENAEV_URL}/api/tenants/${TENANT}${path}")"; then
    printf '%s\n' "$out" >&2
    die "API call failed: $method $path"
  fi
  printf '%s' "$out"
}

# Creates the tag if needed, prints its id.
tag_id() {
  api POST /tags/upsert "$(jq -n --arg n "$1" --arg c "$2" '{tag_name: $n, tag_color: $c}')" | jq -r .tag_id
}

# Every endpoint whose hostname starts with lab-<lab>-, destroyed ones included.
lab_endpoints() {
  api POST /endpoints/search "$(jq -n --arg p "lab-$1-" '{page: 0, size: 100, filterGroup: {mode: "and",
    filters: [{id: "lab", key: "asset_hostname", mode: "or", operator: "starts_with", values: [$p]}]}}')" \
    | jq '.content'
}

# No API sets an agent's status, so this writes it in the dev database, as "Destroy lab" will in the
# backend (tech design §5.5). Without it, AgentInactivityMonitorJob marks them inactive only after 1 hour.
agents_inactive() {
  local ids="$1" cli list sql db updated done=0
  cli="$(command -v docker || command -v podman || true)"
  [ -n "$cli" ] || { echo "  skipped: no docker or podman; the agents turn inactive within the hour"; return 0; }
  list="$(printf "'%s'," $ids)"
  sql="UPDATE agents SET agent_status = 'INACTIVE', agent_updated_at = now()
    WHERE agent_status = 'ACTIVE' AND agent_asset IN (${list%,}) RETURNING agent_id"
  for db in ${DB_CONTAINER:-$("$cli" ps --format '{{.Names}} {{.Image}}' | awk '$2 ~ /postgres/ { print $1 }')}; do
    updated="$("$cli" exec "$db" sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -qtA -c "$1"' sh "$sql" \
      2>/dev/null | sed '/^$/d' || true)"
    [ -n "$updated" ] || continue
    printf '%s\n' "$updated" | sed "s/^/  agent /; s/\$/ inactive (database $db)/"
    done=1
  done
  [ "$done" = 1 ] || echo "  no active agent updated (already inactive, or set DB_CONTAINER to the platform's database)"
}

# -- State: what a step creates and a later step needs --

state_file() { echo "${STATE_DIR}/$1.env"; }
load_state() { [ -f "$(state_file "$1")" ] && . "$(state_file "$1")"; return 0; }
save_state() {
  mkdir -p "$STATE_DIR"
  printf 'VM_COUNT=%q\nGROUP_ID=%q\nTEST_ID=%q\n' "${VM_COUNT:-}" "${GROUP_ID:-}" "${TEST_ID:-}" > "$(state_file "$1")"
}

# -- Steps --

cmd_check() {
  local agent_url
  title "Prerequisites"
  command -v jq >/dev/null || die "jq is missing: brew install jq"
  case "$PROVIDER" in
    lima) command -v limactl >/dev/null || die "limactl is missing: brew install lima" ;;
    multipass) command -v multipass >/dev/null || die "multipass is missing: https://multipass.run" ;;
  esac
  [ -n "$GUEST_URL" ] || die "set GUEST_URL to the platform's URL as a $PROVIDER VM sees it"
  [ -n "${TOKEN:-}" ] || die "set TOKEN, or OPENAEV_ADMIN_TOKEN in openaev-dev/.env, to an admin API token"
  api GET /asset_groups >/dev/null
  # Each job tells the implant to download from and report to this URL: localhost would be the VM itself.
  agent_url="$(curl -sS -H "Authorization: Bearer ${TOKEN}" "${OPENAEV_URL}/api/settings" | jq -r '.platform_agent_url // empty')"
  [ "${agent_url%/}" = "${GUEST_URL%/}" ] \
    || die "the platform gives agents ${agent_url:-no URL}, lab VMs need ${GUEST_URL}: set openaev.agent-url=${GUEST_URL} (application-dev.properties) and restart the backend"
  echo "provider $PROVIDER, platform ${OPENAEV_URL} (VMs use ${GUEST_URL}), tenant ${TENANT}, max ${MAX_VMS} lab VMs: OK"
}

cmd_create() {
  local lab="$1" count="${2:-2}" running pids=() i vm
  need_lab "$lab"; load_state "$lab"
  [ -z "$(lab_vms "$lab")" ] || die "lab $lab already has VMs: ./lab.sh destroy $lab first"
  running="$(vm_list "lab-" | grep -c . || true)"
  [ $((running + count)) -le "$MAX_VMS" ] \
    || die "quota: $running lab VMs running + $count requested > MAX_VMS=$MAX_VMS"

  title "Creating $count VMs from the cloud image, in parallel (logs in $STATE_DIR)"
  mkdir -p "$STATE_DIR"
  for i in $(seq 1 "$count"); do
    vm="lab-$lab-$i"
    vm_create "$vm" > "$STATE_DIR/$vm.log" 2>&1 &
    pids+=("$!")
    echo "  $vm"
  done
  for i in "${!pids[@]}"; do
    wait "${pids[$i]}" || die "lab-$lab-$((i + 1)) failed: see $STATE_DIR/lab-$lab-$((i + 1)).log"
  done

  title "Setting each hostname to the VM name (the asset group matches on it)"
  for vm in $(lab_vms "$lab"); do
    printf 'hostnamectl set-hostname %s\ngrep -q " %s$" /etc/hosts || echo "127.0.1.1 %s" >> /etc/hosts\n' \
      "$vm" "$vm" "$vm" | vm_root "$vm"
  done
  VM_COUNT="$count"; save_state "$lab"
  cmd_status "$lab"
}

# The same installer a user copies from the platform's install page (Linux,
# system service), with the platform URL rewritten so the VMs reach it.
cmd_install() {
  local lab="$1" script vm
  need_lab "$lab"
  title "Downloading the Linux service installer from the platform"
  script="$(curl -fsS -H "Authorization: Bearer ${TOKEN}" \
    "${OPENAEV_URL}/api/tenants/${TENANT}/agent/installer/openaev/linux/service")" \
    || die "could not download the installer from ${OPENAEV_URL}: is the platform running?"
  for vm in $(lab_vms "$lab"); do
    title "Installing the agent in $vm"
    printf '%s\n' "$script" | sed "s#${OPENAEV_URL}#${GUEST_URL}#g" | vm_root "$vm"
  done
}

cmd_group() {
  local lab="$1" lab_tag destroyed_tag
  need_lab "$lab"; load_state "$lab"
  title "Tags lab, lab-destroyed, dry-run"
  lab_tag="$(tag_id lab '#2196f3')"
  destroyed_tag="$(tag_id lab-destroyed '#9e9e9e')"
  tag_id dry-run '#ff9800' >/dev/null

  title "Dynamic asset group \"Lab $lab\""
  GROUP_ID="$(api GET /asset_groups | jq -r --arg n "Lab $lab" 'map(select(.asset_group_name == $n))[0].asset_group_id // empty')"
  if [ -n "$GROUP_ID" ]; then
    echo "reused: $GROUP_ID"
  else
    GROUP_ID="$(api POST /asset_groups "$(jq -n --arg lab "$lab" --arg t "$lab_tag" --arg d "$destroyed_tag" '{
      asset_group_name: ("Lab " + $lab),
      asset_group_description: ("Disposable lab " + $lab + ": dry runs only"),
      asset_group_tags: [$t],
      asset_group_dynamic_filter: {mode: "and", filters: [
        {id: "lab-host", key: "asset_hostname", mode: "or", operator: "starts_with", values: [("lab-" + $lab + "-")]},
        {id: "lab-alive", key: "asset_tags", mode: "and", operator: "not_contains", values: [$d]}
      ]}}')" | jq -r .asset_group_id)"
    echo "created: $GROUP_ID"
  fi
  echo "rule: hostname starts with \"lab-$lab-\" and tags do not contain \"lab-destroyed\""
  echo "${FRONT_URL}/admin/asset_groups/${GROUP_ID}"
  save_state "$lab"
}

cmd_wait() {
  local lab="$1" expected destroyed_tag lab_tag ids active deadline
  need_lab "$lab"; load_state "$lab"
  [ -n "${GROUP_ID:-}" ] || die "no asset group for lab $lab: ./lab.sh group $lab first"
  expected="${VM_COUNT:-$(lab_vms "$lab" | grep -c .)}"
  destroyed_tag="$(tag_id lab-destroyed '#9e9e9e')"
  lab_tag="$(tag_id lab '#2196f3')"

  title "Waiting for $expected endpoints with an active agent (timeout ${TIMEOUT_SECONDS}s)"
  deadline=$((SECONDS + TIMEOUT_SECONDS))
  while :; do
    ids="$(lab_endpoints "$lab" | jq -r --arg d "$destroyed_tag" '.[]
      | select(((.asset_tags // []) | index($d)) | not)
      | select(any(.asset_agents[]?; .agent_active == true)) | .asset_id')"
    active="$(printf '%s' "$ids" | grep -c . || true)"
    echo "  $active / $expected"
    [ "$active" -ge "$expected" ] && break
    [ "$SECONDS" -lt "$deadline" ] || die "timeout: $active / $expected endpoints. ./lab.sh status $lab, then the agent logs"
    sleep 10
  done

  title "Tagging the lab endpoints \"lab\""
  api PUT /assets/bulk "$(printf '%s\n' "$ids" | jq -R . | jq -s --arg t "$lab_tag" \
    '{asset_ids_to_process: ., asset_tags_to_add: [$t]}')" >/dev/null

  title "Members of \"Lab $lab\""
  api POST "/asset_groups/${GROUP_ID}/assets/search" '{"page": 0, "size": 100}' \
    | jq -r '.content[] | "  \(.asset_name)  \(.asset_hostname // "")"'
}

cmd_run() {
  local lab="$1" source_id="${2:-}" dry_tag dup body
  need_lab "$lab"; [ -n "$source_id" ] || die "missing atomic testing id (the last part of its URL)"
  load_state "$lab"
  [ -n "${GROUP_ID:-}" ] || die "no asset group for lab $lab: ./lab.sh group $lab first"
  dry_tag="$(tag_id dry-run '#ff9800')"

  title "Copying the atomic testing: the original is not touched"
  dup="$(api POST "/atomic-testings/${source_id}/duplicate")"
  TEST_ID="$(printf '%s' "$dup" | jq -r .inject_id)"

  title "Targeting \"Lab $lab\" only, tagging it dry-run"
  body="$(jq -n --argjson d "$dup" --arg lab "$lab" --arg g "$GROUP_ID" --arg t "$dry_tag" '{
    inject_title: ("[dry-run] " + $d.inject_title + " (lab " + $lab + ")"),
    inject_description: $d.inject_description,
    inject_injector_contract: $d.inject_injector_contract.injector_contract_id,
    inject_content: $d.inject_content,
    inject_asset_groups: [$g], inject_assets: [], inject_teams: [],
    inject_tags: ((($d.inject_tags // []) + [$t]) | unique)}')"
  api PUT "/atomic-testings/${TEST_ID}" "$body" >/dev/null

  title "Launching"
  api POST "/atomic-testings/${TEST_ID}/launch" | jq -r '"status: \(.inject_status.status_name // "-")"'
  echo "${FRONT_URL}/admin/atomic_testings/${TEST_ID}"
  save_state "$lab"
}

cmd_results() {
  local lab="$1" status deadline vm
  need_lab "$lab"; load_state "$lab"
  [ -n "${TEST_ID:-}" ] || die "no atomic testing launched for lab $lab: ./lab.sh run $lab <id> first"

  title "Waiting for the end of the atomic testing (agents poll every 30 s)"
  deadline=$((SECONDS + TIMEOUT_SECONDS))
  while :; do
    status="$(api GET "/atomic-testings/${TEST_ID}" | jq -r '.inject_status.status_name // "-"')"
    echo "  $status"
    case "$status" in QUEUING|EXECUTING|PENDING|-) ;; *) break ;; esac
    [ "$SECONDS" -lt "$deadline" ] || die "timeout, status $status"
    sleep 10
  done

  title "Where it ran (proof file written by the test command)"
  for vm in $(lab_vms "$lab"); do
    printf '%-14s ' "$vm"
    printf 'cat %s 2>/dev/null || echo "(no proof file)"\n' "$PROOF_FILE" | vm_root "$vm"
  done
  echo "${FRONT_URL}/admin/atomic_testings/${TEST_ID}"
}

cmd_destroy() {
  local lab="$1" destroyed_tag ids vm
  need_lab "$lab"; load_state "$lab"
  destroyed_tag="$(tag_id lab-destroyed '#9e9e9e')"

  title "Tagging the lab endpoints \"lab-destroyed\": never deleted, their results stay"
  ids="$(lab_endpoints "$lab" | jq -r '.[].asset_id')"
  if [ -n "$ids" ]; then
    api PUT /assets/bulk "$(printf '%s\n' "$ids" | jq -R . | jq -s --arg t "$destroyed_tag" \
      '{asset_ids_to_process: ., asset_tags_to_add: [$t]}')" >/dev/null
    printf '%s\n' "$ids" | sed 's/^/  /'
    title "Marking their agents inactive: no heartbeat will ever come"
    agents_inactive "$ids"
  fi

  title "Deleting the VMs"
  for vm in $(lab_vms "$lab"); do
    vm_delete "$vm"
    echo "  $vm deleted"
  done
  TEST_ID=""; VM_COUNT=""; save_state "$lab"
}

cmd_status() {
  local lab="$1" vm
  need_lab "$lab"
  printf '\n%-14s %-14s %-34s %s\n' VM HOSTNAME MACHINE-ID AGENT
  for vm in $(lab_vms "$lab"); do
    printf '%s\n' "printf '%-14s %-14s %-34s %s\n' '$vm' \"\$(hostname)\" \"\$(cat /etc/machine-id)\" \
      \"\$(systemctl is-active ${AGENT_SERVICE} 2>/dev/null || true)\"" | vm_root "$vm"
  done
  echo
  echo "Each VM needs its own MACHINE-ID: two VMs with the same one are one endpoint (tech design §4.1)."
}

cmd_all() {
  cmd_check
  cmd_create "$1" "$2"
  cmd_install "$1"
  cmd_group "$1"
  cmd_wait "$1"
  cmd_run "$1" "$3"
  cmd_results "$1"
  echo
  echo "Show the results, then: ./lab.sh destroy $1"
}

case "${1:-}" in
  check) cmd_check ;;
  create) cmd_create "${2:-}" "${3:-2}" ;;
  install) cmd_install "${2:-}" ;;
  group) cmd_group "${2:-}" ;;
  wait) cmd_wait "${2:-}" ;;
  run) cmd_run "${2:-}" "${3:-}" ;;
  results) cmd_results "${2:-}" ;;
  destroy) cmd_destroy "${2:-}" ;;
  status) cmd_status "${2:-}" ;;
  all) cmd_all "${2:-}" "${3:-2}" "${4:-}" ;;
  *) sed -n '3,18p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
