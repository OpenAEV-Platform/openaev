# Set by BuildKit to the target platform's architecture (amd64, arm64); selects the tini and
# runtime base stages.
ARG TARGETARCH

# tini comes from its release as a static binary, checksum-pinned, so the app stage takes it
# without apt. BuildKit builds only the stage of the target architecture.
FROM scratch AS tini-amd64
ADD --checksum=sha256:c5b0666b4cb676901f90dfcb37106783c5fe2077b04590973b885950611b30ee --chmod=755 \
    https://github.com/krallin/tini/releases/download/v0.19.0/tini-static-amd64 /tini

FROM scratch AS tini-arm64
ADD --checksum=sha256:eae1d3aa50c48fb23b8cbdf4e369d0910dfc538566bfd09df89a774aa84a48b9 --chmod=755 \
    https://github.com/krallin/tini/releases/download/v0.19.0/tini-static-arm64 /tini

FROM tini-${TARGETARCH} AS tini

FROM node:24.22.3-alpine3.24 AS front-builder

WORKDIR /opt/openaev-build/openaev-front
COPY openaev-front/packages ./packages
COPY openaev-front/patches ./patches
COPY openaev-front/package.json openaev-front/yarn.lock openaev-front/.yarnrc.yml ./
RUN npm install -g corepack
RUN yarn install
COPY openaev-front /opt/openaev-build/openaev-front
# The front imports the docs links map from ../docs/links.json
COPY docs/links.json /opt/openaev-build/docs/links.json
RUN yarn build

FROM maven:3.10.0-eclipse-temurin-21-noble AS api-builder

WORKDIR /opt/openaev-build/openaev
COPY openaev-build-services ./openaev-build-services
COPY openaev-maven-plugin ./openaev-maven-plugin
COPY openaev-model ./openaev-model
COPY openaev-es8-client ./openaev-es8-client
COPY openaev-es9-client ./openaev-es9-client
COPY openaev-opensearch-client ./openaev-opensearch-client
COPY openaev-framework ./openaev-framework
COPY openaev-api ./openaev-api
COPY openaev-maven-plugin ./openaev-maven-plugin
COPY openaev-ocsf ./openaev-ocsf
# Read by the docs-links goal, which generates the backend docs link constants
COPY docs/links.json ./docs/links.json
COPY pom.xml ./pom.xml
COPY --from=front-builder /opt/openaev-build/openaev-front/builder/prod/build ./openaev-front/builder/prod/build
# The docs links are checked in CI, not in the image build (no docs toolchain here)
RUN mvn install -DskipTests -Pdev -Dopenaev.docs.check.skip=true

# Runtime base per architecture: eclipse-temurin 21.0.13.1_2-jre-noble has no arm64 image yet
# (adoptium/containers#1146), so arm64 stays on 21.0.13_9 meanwhile.
# TODO: once the arm64 image of 21.0.13.1_2 is published, go back to a single FROM for app.
FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:897ec01ae1350622de0d5393a48a4ffffee8fe1609f248f4389578b919eaf9f5 AS app-base-amd64
FROM eclipse-temurin:21.0.13_9-jre-noble@sha256:b4f9d2a0bc273417cf5219b7b832bbf0493ed500b7b57d5001d9f83374659060 AS app-base-arm64

FROM app-base-${TARGETARCH} AS app

# Fixed world-readable browser path so any runtime UID finds the Chromium bundle (reporting)
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright

# apt retries transient mirror failures ("Temporary failure resolving", exit 100) instead of
# failing the build on the first one; every apt call below, Playwright's included, reads it.
RUN printf 'Acquire::Retries "5";\nAcquire::http::Timeout "30";\nAcquire::https::Timeout "30";\n' \
    > /etc/apt/apt.conf.d/80-retries

# A Canonical DNS outage on the runner ("Could not resolve 'archive.ubuntu.com'", or
# 'security.ubuntu.com' / 'ports.ubuntu.com') outlasts apt's retries. From the second attempt on,
# the apt steps below read the same Ubuntu archive from a public mirror on another domain.
# Packages stay verified against Ubuntu's archive keys (no trusted=yes), and the original sources
# are restored after each step, so the image ships with the official sources.
COPY --chmod=755 <<'EOF' /usr/local/sbin/apt-fallback-mirror
#!/bin/sh
# Usage: apt-fallback-mirror on | off
set -eu
for sources in /etc/apt/sources.list.d/ubuntu.sources /etc/apt/sources.list; do
  [ -f "$sources" ] || continue
  case "$1" in
    on)
      [ -f "$sources.orig" ] || cp "$sources" "$sources.orig"
      sed -i -E \
        -e 's#https?://(archive|security)\.ubuntu\.com/ubuntu/?#http://mirrors.edge.kernel.org/ubuntu/#g' \
        -e 's#https?://ports\.ubuntu\.com/ubuntu-ports/?#http://mirrors.ocf.berkeley.edu/ubuntu-ports/#g' \
        "$sources"
      ;;
    off)
      if [ -f "$sources.orig" ]; then mv "$sources.orig" "$sources"; fi
      ;;
    *) echo "usage: apt-fallback-mirror on|off" >&2; exit 2 ;;
  esac
done
EOF

# Upgrade the base image's packages: it lags behind Ubuntu updates between two rebuilds.
# A mirror outage that outlasts apt's own retries gets two more attempts, 60 s apart, on the
# fallback mirror. --error-on=any: apt-get update otherwise exits 0 when every index fetch fails,
# and the upgrade would then run on no package lists and upgrade nothing.
# libatomic1: the Node runtime bundled with Playwright needs it to start.
RUN set -eu; \
    for attempt in 1 2 3; do \
      DEBIAN_FRONTEND=noninteractive apt-get update -q --error-on=any \
        && DEBIAN_FRONTEND=noninteractive apt-get upgrade -qq -y \
        && DEBIAN_FRONTEND=noninteractive apt-get install -qq -y --no-install-recommends libatomic1 \
        && break; \
      if [ "$attempt" -eq 3 ]; then apt-fallback-mirror off; exit 1; fi; \
      echo "apt-get failed (attempt $attempt of 3), next attempt on the fallback mirror"; \
      apt-fallback-mirror on; sleep 60; \
    done; \
    apt-fallback-mirror off; \
    rm -rf /var/lib/apt/lists/*
COPY --from=tini /tini /usr/bin/tini
COPY --from=api-builder /opt/openaev-build/openaev/openaev-api/target/openaev-api.jar ./
# Install Chromium and its system libraries for server-side report rendering. The boot jar uses
# the ZIP layout, so PropertiesLauncher can run the embedded Playwright CLI (Spring Boot 3.x
# loader). Dev machines need nothing: Playwright auto-downloads the browser on first use.
# The runtime image lacks Chromium's libraries, so apt is needed here: a mirror outage that
# outlasts apt's own retries gets two more attempts, 60 s apart, on the fallback mirror
# (Playwright's --with-deps runs apt-get update and install, which read the same sources).
RUN set -eu; \
    for attempt in 1 2 3; do \
      DEBIAN_FRONTEND=noninteractive java -Dloader.main=com.microsoft.playwright.CLI -jar openaev-api.jar install --with-deps chromium && break; \
      if [ "$attempt" -eq 3 ]; then apt-fallback-mirror off; exit 1; fi; \
      echo "playwright install --with-deps failed (attempt $attempt of 3), next attempt on the fallback mirror"; \
      apt-fallback-mirror on; sleep 60; \
    done; \
    apt-fallback-mirror off; \
    rm -f /usr/local/sbin/apt-fallback-mirror; \
    rm -rf /var/lib/apt/lists/*; \
    chmod -R a+rX /ms-playwright
# The renderer uses only the Chromium installed above. Without this, Playwright.create() runs
# Playwright's bare "install" at the first report, which downloads every browser (Firefox and
# WebKit included) and fails the render on a platform without Internet access. Set after the
# install step on purpose: the image must never be built without its Chromium.
ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1

# Set by CI to the built commit, exposed in the platform settings
ARG OPENAEV_COMMIT
ENV OPENAEV_COMMIT=${OPENAEV_COMMIT}
# Set by CI to the built commit on every build but a release tag: the version sent to XTM One
# becomes <version>-dev.<sha7>, so a rolling upgrade is a version change there
ARG OPENAEV_BUILD_COMMIT
ENV OPENAEV_BUILD_COMMIT=${OPENAEV_BUILD_COMMIT}

ENTRYPOINT ["/usr/bin/tini", "--"]
# -XX:-UseBASE64Intrinsics mitigates CVE-2026-114938 until the base image ships a fixed JDK
# (21.0.13.1 or later); remove it with that bump. Not -XX:UseAVX=2: the JVM fails on arm64 with it.
CMD ["java", "-XX:-UseBASE64Intrinsics", "-jar", "openaev-api.jar"]
