#!/bin/sh
#
# What LimaLabProvider runs on macOS and Linux: one Lima operation per call. lima-vm.ps1 is its twin
# for Windows hosts: keep the two in step.
#
#     lima-vm.sh version          Lima's version (is it installed?)
#     lima-vm.sh start <vm>       create and start an Ubuntu 24.04 VM from its cloud image
#     lima-vm.sh shell <vm>       run the script read on stdin as root in the VM
#     lima-vm.sh delete <vm>      delete the VM
#     lima-vm.sh list             the names of the VMs, one per line
#
# Lab VMs do not forward their guest ports to the host: the vulnerable services a VM provisions stay
# reachable only from inside it (by the agent), so they never clash with the platform's own ports and
# are not exposed on the host. On Apple Silicon the VM runs amd64 images (e.g. Vulhub) at near-native
# speed with Rosetta, over the vz hypervisor.
set -eu

action="${1:-}"
[ "$#" -gt 0 ] && shift

case "$action" in
  version) exec limactl --version ;;
  start)
    name="${1:?VM name}"
    set -- "--name=${name}" --cpus=2 --memory=2 --disk=20 --tty=false \
      --set '.portForwards = [{"guestPortRange": [1, 65535], "ignore": true}]'
    if [ "$(uname -s)" = "Darwin" ] && [ "$(uname -m)" = "arm64" ]; then
      set -- "$@" --vm-type=vz --rosetta
    fi
    exec limactl start "$@" template:ubuntu-24.04
    ;;
  shell) exec limactl shell --workdir / "${1:?VM name}" sudo sh ;;
  delete) exec limactl delete --force "${1:?VM name}" ;;
  list) exec limactl list --format '{{.Name}}' ;;
  *) echo "Unknown action: ${action}" >&2; exit 2 ;;
esac
