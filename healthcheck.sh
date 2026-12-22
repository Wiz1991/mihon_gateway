silent_checks="${TMPDIR:-/tmp}/silent-checks"

if curl --silent --max-time 5 --json '{}' "http://127.0.0.1:$GRPC_PORT/grpc.health.v1.Health/Check" |
    grep --quiet '"SERVING"'; then
    : > "$silent_checks"
    exit 0
fi

echo >> "$silent_checks"
if [ "$(wc -l < "$silent_checks")" -ge 10 ]; then
    : > "$silent_checks"
    pkill -KILL -f /lib/mihon_gateway-
fi
exit 1
