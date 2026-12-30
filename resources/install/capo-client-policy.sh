#!/bin/sh
# capo-client policy update [-y] [--dir <client directory>]
#
# Takes the policy the capo server keeps for this client - made when a task is allowed for it from the server's
# pages - and puts it in place here, on a machine the server can't write to itself. It shows what changes and asks
# first (-y doesn't ask), keeps the old one as policy.xml.before-update, and the client reads the new one at once.
# Run it on the machine, as root or as the user the client runs as.
#
# Without capo-client.sh (an older install), the same from the server:
#   curl -sk @@WEB_URL@@/install/capo-client-policy.sh | sh -s -- update
WEB_URL='@@WEB_URL@@'

say() { echo "capo-client policy: $*"; }
fail() { echo "capo-client policy: $*" >&2; exit 1; }

ACTION=""
YES=""
DIR=""
while [ $# -gt 0 ]
do
    case "$1" in
        update) ACTION=update ;;
        -y|--yes) YES=1 ;;
        --dir) shift; DIR="$1" ;;
        -h|--help) ACTION=""; break ;;
        *) fail "don't know '$1' (capo-client policy update [-y] [--dir <client directory>])" ;;
    esac
    shift
done
[ "$ACTION" = update ] || { sed -n '2,10p' "$0" 2>/dev/null | sed 's/^# \{0,1\}//'; exit 2; }

# the client's directory: --dir, the one this script is in (bin/..), or the usual place
if [ -z "$DIR" ]
then
    HERE=$(cd "$(dirname "$0")" 2>/dev/null && pwd)
    if [ -n "$HERE" ] && [ -f "$HERE/../config/config.xml" ]
    then
        DIR=$(cd "$HERE/.." && pwd)
    else
        # the usual place - /var/capo/client, or /opt/capo/client for a client installed before it moved
        DIR=/var/capo/client
        [ -f "$DIR/config/config.xml" ] || [ ! -f /opt/capo/client/config/config.xml ] || DIR=/opt/capo/client
    fi
fi
CONFIG="$DIR/config/config.xml"
POLICY="$DIR/config/policy.xml"
[ -f "$CONFIG" ] || fail "no capo client in $DIR (no config/config.xml) - give its directory with --dir"
CLIENT_ID=$(sed -n 's/.*key="CLIENT_ID" value="\([^"]*\)".*/\1/p' "$CONFIG" | head -n 1)
[ -n "$CLIENT_ID" ] || fail "$CONFIG has no CLIENT_ID: this client hasn't registered yet"

NEW=$(mktemp) || fail "couldn't make a temporary file"
trap 'rm -f "$NEW"' EXIT
URL="$WEB_URL/install/policy/$CLIENT_ID"
if command -v curl > /dev/null 2>&1
then
    curl -sfk -o "$NEW" "$URL" || fail "couldn't get $URL - has a task been allowed for $CLIENT_ID on the server?"
elif command -v wget > /dev/null 2>&1
then
    wget -q --no-check-certificate -O "$NEW" "$URL" || fail "couldn't get $URL - has a task been allowed for $CLIENT_ID on the server?"
else
    fail "needs curl or wget"
fi
grep -q '<policy' "$NEW" || fail "what the server sent isn't a policy"

if [ -f "$POLICY" ] && cmp -s "$POLICY" "$NEW"
then
    say "$CLIENT_ID already has the server's policy ($POLICY)"
    exit 0
fi
say "the server's policy for $CLIENT_ID, against $POLICY:"
if command -v diff > /dev/null 2>&1
then
    diff -u "$POLICY" "$NEW"
else
    cat "$NEW"
fi
if [ -z "$YES" ]
then
    [ -r /dev/tty ] || fail "can't ask (no terminal) - run it again with -y to put it in place"
    printf 'Put it in place? [y/N] ' > /dev/tty
    read ANSWER < /dev/tty
    case "$ANSWER" in
        y|Y|yes|YES) ;;
        *) say "left as it was"; exit 0 ;;
    esac
fi
if [ -f "$POLICY" ]
then
    cp -p "$POLICY" "$POLICY.before-update" || fail "couldn't keep the old policy as $POLICY.before-update"
fi
# written over, not replaced, so it keeps its owner and permissions
cat "$NEW" > "$POLICY" || fail "couldn't write $POLICY (run it as root, or as the user the client runs as)"
say "done: the client reads it at once (the old one is $POLICY.before-update)"
