#!/usr/bin/env bash
# Run a pull request locally on its own database, then delete everything.
#
# Usage (Linux, macOS, Git Bash):
#   openaev-dev/review-pr.sh start <pr>   stop what runs on 8080/3001, build the pull request, start back and front
#   openaev-dev/review-pr.sh stop         stop back and front
#   openaev-dev/review-pr.sh clean <pr>   stop, then delete the database, indexes, queues, bucket and folder
#
# Needs the dev containers (see README) and openaev-api/src/main/resources/application-dev.properties.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# The main checkout, even when the script runs from another worktree.
MAIN_DIR="$(git -C "$ROOT_DIR" worktree list --porcelain | sed -n '1s/^worktree //p')"
WORKTREES="${OPENAEV_REVIEW_DIR:-$MAIN_DIR/../openaev-review}"
LOGS="$WORKTREES/logs"
DEV_PROPERTIES="$MAIN_DIR/openaev-api/src/main/resources/application-dev.properties"
ADMIN_EMAIL=admin@openaev.io
RUNTIME=$(command -v podman >/dev/null && echo podman || echo docker)

cmd=${1:-}
pr=${2:-}

usage() { echo "usage: $0 start <pr> | stop | clean <pr>"; exit 1; }

stop_port() {
  local port=$1
  if command -v lsof >/dev/null; then
    lsof -ti "tcp:$port" -sTCP:LISTEN | xargs -r kill
  else
    netstat -ano | awk -v p=":$port" '$2 ~ p"$" && $4 == "LISTENING" {print $5}' | sort -u |
      xargs -r -I{} taskkill //F //T //PID {} >/dev/null
  fi
}

stop_all() {
  stop_port 8080 || true
  stop_port 3001 || true
  echo "back and front stopped"
}

db_exec() { "$RUNTIME" exec openaev-dev-pgsql psql -U openaev -d postgres "$@"; }

start() {
  [ -n "$pr" ] || usage
  [ -f "$DEV_PROPERTIES" ] || { echo "missing $DEV_PROPERTIES (see README)"; exit 1; }
  local dir="$WORKTREES/pr-$pr" db="openaev_review_$pr" prefix="review$pr"

  stop_all
  "$RUNTIME" start openaev-dev-pgsql openaev-dev-elasticsearch openaev-dev-minio openaev-dev-rabbitmq >/dev/null
  until "$RUNTIME" exec openaev-dev-pgsql pg_isready -U openaev -q; do sleep 1; done

  git -C "$ROOT_DIR" fetch -q origin "pull/$pr/head"
  local commit
  commit=$(git -C "$ROOT_DIR" rev-parse FETCH_HEAD)
  if [ -d "$dir" ]; then
    git -C "$dir" checkout -q --detach "$commit"
  else
    git -C "$ROOT_DIR" worktree add -q --detach "$dir" "$commit"
  fi
  cp "$DEV_PROPERTIES" "$dir/openaev-api/src/main/resources/"

  db_exec -tAc "SELECT 1 FROM pg_database WHERE datname='$db'" | grep -q 1 ||
    db_exec -qc "CREATE DATABASE $db OWNER openaev;"

  echo "building back..."
  (cd "$dir" && mvn -q install -DskipTests -Pdev -pl openaev-api -am)

  mkdir -p "$LOGS"
  local password
  password=$(openssl rand -hex 12)
  (cd "$dir" && nohup java -jar openaev-api/target/openaev-api.jar --spring.profiles.active=dev \
    --spring.datasource.url="jdbc:postgresql://localhost:5432/$db" \
    --engine.index-prefix="$prefix" --openaev.rabbitmq.prefix="$prefix" --minio.bucket="$prefix" \
    --openaev.base-url=http://localhost:3001 --openaev.dev.frontend-url=http://localhost:3001/ \
    --openaev.admin.email="$ADMIN_EMAIL" --openaev.admin.password="$password" \
    --openbas.admin.email="$ADMIN_EMAIL" --openbas.admin.password="$password" \
    >"$LOGS/back-$pr.log" 2>&1 &)

  echo "installing and starting front..."
  (cd "$dir/openaev-front" && yarn install >/dev/null && git checkout -q -- package.json &&
    nohup yarn start >"$LOGS/front-$pr.log" 2>&1 &)

  echo "waiting for back..."
  until [ "$(curl -s -o /dev/null -w '%{http_code}' localhost:8080/api/settings)" != 000 ]; do
    if grep -q "Application run failed" "$LOGS/back-$pr.log"; then
      grep "Caused by" "$LOGS/back-$pr.log" | tail -2
      exit 1
    fi
    sleep 3
  done
  until [ "$(curl -s -o /dev/null -w '%{http_code}' localhost:3001)" = 200 ]; do sleep 2; done

  echo
  echo "ready: http://localhost:3001  login $ADMIN_EMAIL / $password"
  echo "logs:  $LOGS/back-$pr.log  $LOGS/front-$pr.log"
}

clean() {
  [ -n "$pr" ] || usage
  local prefix="review$pr"
  stop_all
  db_exec -qc "DROP DATABASE IF EXISTS openaev_review_$pr WITH (FORCE);"
  for index in $(curl -s "localhost:9200/_cat/indices/$prefix*?h=index"); do
    curl -s -X DELETE "localhost:9200/$index" >/dev/null
  done
  "$RUNTIME" exec openaev-dev-rabbitmq sh -c "
    rabbitmqctl -q list_queues name | grep '^$prefix' | xargs -r -n1 rabbitmqctl -q delete_queue
    rabbitmqctl -q list_exchanges name | grep '^$prefix' | xargs -r -I{} rabbitmqadmin delete exchange name={}" || true
  "$RUNTIME" exec openaev-dev-minio sh -c \
    "mc alias set local http://localhost:9000 \"\$MINIO_ROOT_USER\" \"\$MINIO_ROOT_PASSWORD\" >/dev/null && mc rb --force local/$prefix" || true
  git -C "$ROOT_DIR" worktree remove --force "$WORKTREES/pr-$pr" 2>/dev/null || true
  echo "pull request $pr cleaned"
}

case "$cmd" in
  start) start ;;
  stop) stop_all ;;
  clean) clean ;;
  *) usage ;;
esac
