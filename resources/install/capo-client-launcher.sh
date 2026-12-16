#!/bin/sh
#
# Runs a capo client from its current release and keeps it running across self-updates.
#
#   capo-client-launcher.sh <client capo dir> <bootstrap classpath> [client arguments...]
#
# The release to run is named in <capo dir>/releases/current (its jars are in releases/<release>/lib); before there is
# one, the bootstrap classpath is used. When the client exits with 3 it's asking to be restarted (it has switched to a
# new release), and it is. If a release stops while it's still on trial (releases/trial - removed once it has checked
# in), it's rolled back to the release before it (releases/previous) and named in releases/failed, which the client
# reports so the server doesn't send it again. Any other exit ends the launcher, for systemd (or whatever started it)
# to deal with.
#
CAPO_DIR=$1
BOOTSTRAP=$2
shift 2
RELEASES="$CAPO_DIR/releases"
JAVA=${JAVA:-java}
RESTART=3

while true
do
    RELEASE=$(cat "$RELEASES/current" 2>/dev/null)
    if [ -n "$RELEASE" ] && [ -d "$RELEASES/$RELEASE/lib" ]
    then
        CLASSPATH="$RELEASES/$RELEASE/lib/*"
    else
        RELEASE=""
        CLASSPATH="$BOOTSTRAP"
    fi
    echo "$(date '+%F %T') capo launcher: starting release ${RELEASE:-(bootstrap)}"
    "$JAVA" $JAVA_OPTS -Dcapo.release="$RELEASE" -cp "$CLASSPATH" com.delcyon.capo.CapoApplication -client --CAPO_DIR "$CAPO_DIR" "$@"
    CODE=$?
    if [ $CODE -eq $RESTART ]
    then
        echo "$(date '+%F %T') capo launcher: restart requested"
        continue
    fi
    TRIAL=$(cat "$RELEASES/trial" 2>/dev/null)
    if [ -n "$RELEASE" ] && [ "$TRIAL" = "$RELEASE" ]
    then
        PREVIOUS=$(cat "$RELEASES/previous" 2>/dev/null)
        echo "$(date '+%F %T') capo launcher: release $RELEASE stopped ($CODE) before it checked in; rolling back to ${PREVIOUS:-(bootstrap)}"
        echo "$RELEASE" > "$RELEASES/failed"
        if [ -n "$PREVIOUS" ]
        then
            echo "$PREVIOUS" > "$RELEASES/current"
        else
            rm -f "$RELEASES/current"
        fi
        rm -f "$RELEASES/trial"
        sleep 5
        continue
    fi
    echo "$(date '+%F %T') capo launcher: client exited ($CODE)"
    exit $CODE
done
