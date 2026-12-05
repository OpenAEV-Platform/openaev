# Prerequisites Ubuntu

This page lists the tools to install on Ubuntu before you [build OpenAEV from source](build-from-source.md).

## Backend

### Java 21, Maven and Git

Install OpenJDK 21, Maven and Git with `apt-get`:

```bash
sudo apt-get update && sudo apt-get install git openjdk-21-jdk maven
```

Verify the installation:

```bash
java -version
mvn -version
```

Both commands must report Java 21. Use Maven 3.9 or later: the `apt` package (3.8.x on Ubuntu 24.04) may be
too old. In that case, install Maven from [maven.apache.org](https://maven.apache.org/download.cgi).

### Docker

Development services (PostgreSQL, Elasticsearch, RabbitMQ, Silo) run in containers. Install Docker Engine and the Compose plugin with the official guide: [Install Docker Engine on Ubuntu](https://docs.docker.com/engine/install/ubuntu/).

Verify the installation:

```bash
docker compose version
```

## Frontend

### Node.js

The frontend requires Node.js 24.11.0 or later. Install it with [nvm](https://github.com/nvm-sh/nvm/blob/master/README.md#installing-and-updating):

```bash
nvm install 24
nvm alias default 24
```

### Yarn

OpenAEV uses Yarn 4, pinned in `openaev-front/package.json`. Install Corepack, which fetches that version when you run `yarn`:

```bash
npm install -g corepack
corepack enable
```

## Disposable labs (optional)

A disposable lab runs an Atomic Test on VMs created for the run and deleted at its end. It is a preview feature
(`LAB`), for development only, and drives the VMs with [Lima](https://lima-vm.io/). Install Lima only if you work
on this feature. On Linux, Lima runs its VMs with QEMU and KVM:

```bash
sudo apt-get install qemu-system qemu-utils
sudo usermod -aG kvm "$USER"
```

Log out and back in for the `kvm` group to apply. Then install Lima from its latest release (see the
[Lima installation guide](https://lima-vm.io/docs/installation/)):

```bash
VERSION=$(curl -fsSL https://api.github.com/repos/lima-vm/lima/releases/latest | jq -r .tag_name)
curl -fsSL "https://github.com/lima-vm/lima/releases/download/${VERSION}/lima-${VERSION:1}-$(uname -s)-$(uname -m).tar.gz" | sudo tar Cxzvm /usr/local
```

Verify the installation:

```bash
limactl --version
```

Then enable the feature in `openaev-api/src/main/resources/application-dev.properties`, with the address the VMs
use to reach the platform:

```properties
openaev.enabled-dev-features=LAB
openaev.agent-url=http://host.lima.internal:8080
```

The first disposable VM downloads the Ubuntu 24.04 image (about 600 MB). The feature is tested with Lima 2.3.

## What's next?

- [Build from source](build-from-source.md) -- Start the services, then build and run OpenAEV
- [Platform development](platform.md) -- Day-to-day backend and frontend workflow
- [Prerequisites macOS](environment-macos.md) -- macOS setup instructions
- [Prerequisites Windows](environment-windows.md) -- Windows setup instructions
