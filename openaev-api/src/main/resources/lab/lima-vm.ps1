# What LimaLabProvider runs on Windows hosts: one Lima operation per call. lima-vm.sh is its twin for
# macOS and Linux: keep the two in step.
#
# Lab VMs do not forward their guest ports to the host: the vulnerable services a VM provisions stay
# reachable only from inside it (by the agent), so they never clash with the platform's own ports and
# are not exposed on the host. Rosetta is macOS-only, so it is set only in the .sh twin.
#
#     lima-vm.ps1 version          Lima's version (is it installed?)
#     lima-vm.ps1 start <vm>       create and start an Ubuntu 24.04 VM from its cloud image
#     lima-vm.ps1 shell <vm>       run the script read on stdin as root in the VM
#     lima-vm.ps1 delete <vm>      delete the VM
#     lima-vm.ps1 list             the names of the VMs, one per line
#
param(
    [Parameter(Position = 0)][string]$Action = '',
    [Parameter(Position = 1)][string]$Vm = ''
)

# Lima writes its logs on stderr: they are output, not errors.
$ErrorActionPreference = 'Continue'

function Require-Vm {
    if ([string]::IsNullOrEmpty($Vm)) {
        [Console]::Error.WriteLine('Missing VM name')
        exit 2
    }
}

try {
    switch ($Action) {
        'version' { & limactl --version }
        'start' {
            Require-Vm
            $patch = '.portForwards = [{"guestPortRange": [1, 65535], "ignore": true}]'
            & limactl start "--name=$Vm" --cpus=2 --memory=2 --disk=20 --tty=false --set $patch template:ubuntu-24.04
        }
        'shell' {
            Require-Vm
            # The installer is a shell script: the VM needs LF line endings and UTF-8 without a byte order mark.
            $script = [Console]::In.ReadToEnd().Replace("`r`n", "`n")
            $OutputEncoding = New-Object System.Text.UTF8Encoding($false)
            $script | & limactl shell --workdir / $Vm sudo sh
        }
        'delete' {
            Require-Vm
            & limactl delete --force $Vm
        }
        'list' { & limactl list --format '{{.Name}}' }
        default {
            [Console]::Error.WriteLine("Unknown action: $Action")
            exit 2
        }
    }
    exit $LASTEXITCODE
} catch {
    # Lima is not installed (the command was not found), or PowerShell could not run it.
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
}
