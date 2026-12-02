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
set -eu

action="${1:-}"
[ "$#" -gt 0 ] && shift

case "$action" in
  version) exec limactl --version ;;
  start) exec limactl start "--name=${1:?VM name}" --cpus=2 --memory=2 --disk=20 --tty=false template:ubuntu-24.04 ;;
  shell) exec limactl shell --workdir / "${1:?VM name}" sudo sh ;;
  delete) exec limactl delete --force "${1:?VM name}" ;;
  list) exec limactl list --format '{{.Name}}' ;;
  *) echo "Unknown action: ${action}" >&2; exit 2 ;;
esac
