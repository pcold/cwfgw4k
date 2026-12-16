#!/usr/bin/env bash
# Start one Castlewood FG instance for verification. Idempotent only when nothing is already up.
set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "$script_dir/../../../.." && pwd)"
state_dir="/tmp/cwfgw4k-verify"
evidence_dir="$state_dir/evidence"
mkdir -p "$state_dir" "$evidence_dir"

if [ -f "$state_dir/app.pid" ]; then
    pid="$(cat "$state_dir/app.pid")"
    if kill -0 "$pid" 2>/dev/null; then
        echo "Refusing to start a second app. pid $pid is still running. Run doctor.sh, or cleanup.sh first."
        exit 1
    fi
fi

if curl -fsS --max-time 2 http://127.0.0.1:8080/api/v1/health >/dev/null 2>&1; then
    echo "Refusing to start. http://127.0.0.1:8080/api/v1/health already answers. This repo binds one Postgres on 5432 and one app on 8080."
    exit 1
fi

if [ -x /usr/local/jdk-25/bin/java ]; then
    export JAVA_HOME=/usr/local/jdk-25
    export PATH="$JAVA_HOME/bin:$PATH"
fi

java_line="$(java -version 2>&1 | head -n 1 || true)"
case "$java_line" in
    *'"25'*) ;;
    *)
        echo "JDK 25 is required. java -version printed: $java_line"
        exit 1
        ;;
esac

if ! command -v docker >/dev/null 2>&1; then
    echo "docker is not on PATH. ./gradlew seed starts Postgres with docker compose."
    exit 1
fi

cd "$repo_root"

created_dev=0
if [ ! -f dev.properties ]; then
    cp dev.properties.example dev.properties
    created_dev=1
fi

python3 - <<'PY'
import pathlib, secrets
path = pathlib.Path("dev.properties")
text = path.read_text()
def fill(key, value):
    global text
    lines = text.splitlines()
    found = False
    out = []
    for line in lines:
        if line.startswith(key + "="):
            found = True
            if line.split("=", 1)[1] == "":
                line = key + "=" + value
            out.append(line)
        else:
            out.append(line)
    if not found:
        out.append(key + "=" + value)
    text = "\n".join(out) + "\n"
fill("AUTH_SESSION_SECRET", secrets.token_hex(32))
fill("AUTH_ADMIN_USERNAME", "verify-admin")
fill("AUTH_ADMIN_PASSWORD", secrets.token_hex(16))
path.write_text(text)
PY

if [ "$created_dev" -eq 1 ]; then
    touch "$state_dir/created-dev-properties"
fi

echo "Seeding the docker-compose Postgres. This drops that compose project's volume."
./gradlew seed --console=plain
touch "$state_dir/started-compose"

echo "Starting ./gradlew run. Logging to $state_dir/run.log"
# nohup so the app keeps listening after this script exits. A background job without it dies with the shell.
nohup ./gradlew run --console=plain >"$state_dir/run.log" 2>&1 < /dev/null &
echo $! >"$state_dir/app.pid"
disown || true

deadline=$((SECONDS + 900))
until curl -fsS --max-time 2 http://127.0.0.1:8080/api/v1/health 2>/dev/null | grep -q '"database":"connected"'; do
    if [ "$SECONDS" -ge "$deadline" ]; then
        echo "The app did not report database connected within 15 minutes. Last log lines:"
        tail -n 50 "$state_dir/run.log" || true
        exit 1
    fi
    if ! kill -0 "$(cat "$state_dir/app.pid")" 2>/dev/null; then
        echo "gradlew run exited before the app was ready. Last log lines:"
        tail -n 50 "$state_dir/run.log" || true
        exit 1
    fi
    sleep 3
done

echo "Ready. Health:"
curl -fsS http://127.0.0.1:8080/api/v1/health
echo
echo "Evidence directory: $evidence_dir"
