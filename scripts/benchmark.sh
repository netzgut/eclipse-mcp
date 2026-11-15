#!/usr/bin/env bash
# Times the tool calls that scale with the size of the workspace, against a running Eclipse.
#
# Runs on the machine where Eclipse runs. It reads the URL and the token from the handout file
# ~/.eclipse-mcp/<label>.json and prints one line per call: tool, run, seconds, outcome, first line of the answer.
# refresh and build are the milliseconds the server spent refreshing from disk and waiting for the build.
# Workspace changes the server saw during a call follow its line, indented.
# Each call runs --runs times; the first run pays for cold caches.
#
# Read calls change nothing. --edits adds organize_imports on the package, which changes files, and a rename of
# the method there and back. Commit or stash your work first.
#
# Example:
#   scripts/benchmark.sh --label myworkspace \
#     --type com.example.OrderService \
#     --method 'com.example.OrderService#place(Order)' \
#     --package /shop/src/main/java/com/example \
#     --file /shop/src/main/java/com/example/OrderService.java
#
# Works with bash 3.2, as shipped with macOS. Needs curl.
set -euo pipefail

usage() {
    sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
    exit "${1:-0}"
}

fail() {
    echo "error: $*" >&2
    exit 1
}

label=""
url=""
type=""
method=""
package=""
file=""
pattern="*Test"
runs=2
edits=false

while [ $# -gt 0 ]; do
    case "$1" in
        --label) label="$2"; shift 2 ;;
        --url) url="$2"; shift 2 ;;
        --type) type="$2"; shift 2 ;;
        --method) method="$2"; shift 2 ;;
        --package) package="$2"; shift 2 ;;
        --file) file="$2"; shift 2 ;;
        --pattern) pattern="$2"; shift 2 ;;
        --runs) runs="$2"; shift 2 ;;
        --edits) edits=true; shift ;;
        -h|--help) usage 0 ;;
        *) echo "Unknown argument: $1" >&2; usage 1 ;;
    esac
done

[ -n "$label" ] || fail "--label is required: the workspace label from Preferences > MCP Server"
command -v curl > /dev/null || fail "curl is not installed"
handout="$HOME/.eclipse-mcp/$label.json"
[ -r "$handout" ] || fail "no handout file $handout; is the server enabled for this workspace?"

# The handout is pretty-printed JSON written by the plugin: one "key": value per line
json_value() {
    sed -n "s/^ *\"$1\": *\"\{0,1\}\([^\",]*\)\"\{0,1\},\{0,1\}$/\1/p" "$handout" | head -1
}
token=$(json_value token)
[ -n "$token" ] || fail "no token in $handout"
if [ -z "$url" ]; then
    url=$(json_value url)
fi
[ -n "$url" ] || fail "no url in $handout"

# Escapes a value for a JSON string
escape() {
    printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'
}

# A phase of the server's timings in the result's _meta, in milliseconds; "-" when absent
millis() {
    local value
    value=$(printf '%s' "$1" | sed -n "s/.*\"$2\": *\([0-9]*\).*/\1/p" | head -1)
    printf '%s' "${value:--}"
}

# Sends one tools/call and prints the timing line
call() {
    local tool="$1" arguments="$2" run="$3"
    local body output status seconds answer outcome text refresh build
    body=$(printf '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":%s,"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{}}}}' "$tool" "$arguments")
    output=$(curl -sS --max-time 1900 -o - -w '\n%{http_code} %{time_total}' "$url" \
        -H "Authorization: Bearer $token" \
        -H "Content-Type: application/json" \
        -H "Accept: application/json, text/event-stream" \
        -H "MCP-Protocol-Version: 2026-07-28" \
        -H "Mcp-Method: tools/call" \
        -H "Mcp-Name: $tool" \
        --data-binary "$body") || { printf '%-20s %3s %9s  %s\n' "$tool" "$run" "-" "curl failed"; return; }

    status=$(printf '%s\n' "$output" | tail -1 | cut -d' ' -f1)
    seconds=$(printf '%s\n' "$output" | tail -1 | cut -d' ' -f2)
    answer=$(printf '%s\n' "$output" | sed '$d')
    # An event stream ends with the result in its last data line
    if printf '%s' "$answer" | grep -q '^data:'; then
        answer=$(printf '%s\n' "$answer" | grep '^data:' | tail -1 | sed 's/^data: *//')
    fi

    outcome="ok"
    if [ "$status" != "200" ]; then
        outcome="HTTP $status"
    elif printf '%s' "$answer" | grep -q '"error": *{'; then
        outcome="error"
    elif printf '%s' "$answer" | grep -q '"isError": *true'; then
        outcome="refused"
    fi
    text=$(printf '%s' "$answer" | sed -n 's/.*"text": *"\([^"]*\).*/\1/p' | sed 's/\\n.*//' | cut -c1-60)
    refresh=$(millis "$answer" refreshMillis)
    build=$(millis "$answer" buildMillis)
    printf '%-20s %3s %9s %8s %8s  %-8s %s\n' "$tool" "$run" "$seconds" "$refresh" "$build" "$outcome" "$text"
    changes "$answer"
}

# Prints the workspace changes the server saw during the call, one per line, when there were any
changes() {
    local count list
    count=$(millis "$1" changeCount)
    [ "$count" != "-" ] || return 0
    echo "    $count workspace changes during the call, the first of them:"
    list=$(printf '%s' "$1" | sed -n 's/.*"changes": *\[\([^]]*\)\].*/\1/p' | head -1)
    printf '%s\n' "$list" | tr ',' '\n' | sed 's/^ *"//; s/"$//; s/^/      /'
}

# Runs a call --runs times
measure() {
    local i=1
    while [ "$i" -le "$runs" ]; do
        call "$1" "$2" "$i"
        i=$((i + 1))
    done
}

echo "Benchmark against $url, $runs runs per call, $(date '+%Y-%m-%d %H:%M:%S')"
printf '%-20s %3s %9s %8s %8s  %-8s %s\n' "tool" "run" "seconds" "refresh" "build" "outcome" "answer"

measure get_problems '{"severity":"error"}'
measure find_types "{\"pattern\":\"$(escape "$pattern")\"}"
if [ -n "$file" ]; then
    measure get_outline "{\"path\":\"$(escape "$file")\"}"
fi
if [ -n "$type" ]; then
    measure find_references "{\"symbol\":\"$(escape "$type")\"}"
    measure get_type_hierarchy "{\"symbol\":\"$(escape "$type")\"}"
fi
if [ -n "$method" ]; then
    measure get_definition "{\"symbol\":\"$(escape "$method")\"}"
    measure get_call_hierarchy "{\"symbol\":\"$(escape "$method")\",\"depth\":3}"
fi

if [ "$edits" = true ]; then
    if [ -n "$package" ]; then
        measure organize_imports "{\"path\":\"$(escape "$package")\"}"
    fi
    if [ -n "$method" ]; then
        # com.x.Foo#bar(String) is renamed to barBenchmark and back, once per run
        owner="${method%%#*}"
        member="${method#*#}"
        name="${member%%(*}"
        parameters="${member#"$name"}"
        i=1
        while [ "$i" -le "$runs" ]; do
            call rename_symbol "{\"symbol\":\"$(escape "$method")\",\"newName\":\"${name}Benchmark\"}" "$i"
            call rename_symbol "{\"symbol\":\"$(escape "$owner#${name}Benchmark$parameters")\",\"newName\":\"$name\"}" "$i"
            i=$((i + 1))
        done
    fi
fi
