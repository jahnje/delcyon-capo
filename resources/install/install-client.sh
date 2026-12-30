#!/bin/sh
#
# Installs a capo client and runs it as the capo-client service. Served by the capo server at
# @@WEB_URL@@/install/client.sh, which fills in its own address, client port and default release:
#
#   wget -qO- --no-check-certificate @@WEB_URL@@/install/client.sh | sh -s -- --otp '<one-time password>'
#
# Options:
#   --otp <password>   the server's client verification password, used once to register this machine
#   --dir <directory>  where to install (default /var/capo/client; a client already in /opt/capo/client, where they used
#                      to go, is moved there - a link left behind - and keeps its id, so it needs no --otp)
#   --no-service       install only - no service set up or started (and root isn't needed if Java 21 is there)
#   --wait <seconds>   how long to wait for the client to register and check in with the server (default 120)
#
# Before installing it checks it can reach the server's client port; after starting the service it follows the
# client's log until it has registered and checked in, and says how that went (exit 3 if it hasn't by then).
#
# The client's policy (config/policy.xml) lets the server write anywhere but the never-read paths (secrets), for
# managing its files: a new client gets the server's default, and a policy already there gets <allowWrite path="/**"/>
# added if it hasn't got it (the rest kept, the old one saved as policy.xml.before-install). Lock it down there later.
#
# Works on systemd machines (Alma/Rocky/RHEL 7+, Debian) and on RHEL 6 (SysV init). Java 21 comes from the server's
# packages if it isn't installed: BellSoft Liberica 21 needs only glibc 2.9, so it runs on RHEL 6 as well.
#
set -e

SERVER='@@SERVER@@'
WEB_URL='@@WEB_URL@@'
CLIENT_PORT='@@PORT@@'
RELEASE='@@RELEASE@@'

DIR=/var/capo/client
DIR_GIVEN=no
OTP=''
SERVICE=yes
WAIT=120
while [ $# -gt 0 ]
do
    case "$1" in
        --otp) OTP="$2"; shift 2;;
        --dir) DIR="$2"; DIR_GIVEN=yes; shift 2;;
        --no-service) SERVICE=no; shift;;
        --wait) WAIT="$2"; shift 2;;
        *) echo "Unknown option: $1" >&2; exit 2;;
    esac
done

fail() { echo "capo install: $*" >&2; exit 1; }
say() { echo "capo install: $*"; }

[ -n "$RELEASE" ] || fail "the server has no default release to install"
if [ "$SERVICE" = yes ] && [ "$(id -u)" != 0 ]
then
    fail "run this as root (or use --no-service)"
fi
# a client installed before installs went to /var is in /opt/capo/client: it's moved (as the move-capo-client task does),
# not installed again beside it - a second install would register as a new client and need a one-time password
OLD=/opt/capo/client
if [ "$DIR_GIVEN" = no ] && [ -d "$OLD" ] && [ ! -L "$OLD" ] && [ -f "$OLD/config/config.xml" ]
then
    if [ -e "$DIR" ]
    then
        say "WARNING: there's a client in $OLD as well as in $DIR - installing in $DIR; $OLD is left as it is"
    elif [ "$(id -u)" = 0 ]
    then
        say "a client is installed in $OLD: moving it to $DIR (a link left at $OLD) - it keeps its id"
        if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]
        then
            systemctl stop capo-client.service 2>/dev/null || true
        elif [ -x /etc/init.d/capo-client ]
        then
            /etc/init.d/capo-client stop || true
        fi
        mkdir -p "$(dirname "$DIR")" || fail "couldn't make $(dirname "$DIR")"
        mv "$OLD" "$DIR" || fail "couldn't move $OLD to $DIR"
        ln -s "$DIR" "$OLD"
        sed -i -e "s#$OLD#$DIR#g" "$DIR/config/config.xml"
    else
        DIR=$OLD
        say "a client is installed in $OLD: updating it there (as root it would be moved to /var/capo/client)"
    fi
fi
mkdir -p "$DIR" 2>/dev/null && [ -w "$DIR" ] || fail "can't write to $DIR - run this as root, or give a directory you can write to with --dir"

[ -n "$OTP" ] || [ -f "$DIR/config/keystore" ] || fail "give the server's one-time password with --otp (this machine isn't registered yet)"

# fetch <url> <file> - with wget, or curl if there's no wget. The server's certificate is self-signed.
fetch()
{
    if command -v wget >/dev/null 2>&1
    then
        wget -q --no-check-certificate -O "$2" "$1"
    else
        curl -fsSk -o "$2" "$1"
    fi
}

# can_connect <host> <port> - 0 if a TCP connection opens, 1 if it doesn't, 2 if there's nothing here to try it with
can_connect()
{
    if command -v bash >/dev/null 2>&1 && command -v timeout >/dev/null 2>&1
    then
        timeout 5 bash -c "exec 3<>/dev/tcp/$1/$2" 2>/dev/null && return 0
        return 1
    elif command -v nc >/dev/null 2>&1
    then
        nc -z -w 5 "$1" "$2" 2>/dev/null && return 0
        return 1
    fi
    return 2
}

# ---------------------------------------------------------------- the server -------------------------------------------
# this script came from its web port; the client talks to it on its client port
SERVER_HOST=$(echo "$SERVER" | sed -e 's/[, ].*$//')
REACHABLE=unknown
if can_connect "$SERVER_HOST" "$CLIENT_PORT"
then
    REACHABLE=yes
    say "server: $SERVER_HOST port $CLIENT_PORT is reachable"
else
    if [ $? -eq 1 ]
    then
        REACHABLE=no
        say "WARNING: can't connect to $SERVER_HOST port $CLIENT_PORT (the client's port) - the web port works, so it's"
        say "  probably a firewall: on the server, firewall-cmd --permanent --add-port=$CLIENT_PORT/tcp && firewall-cmd --reload"
        say "  (or one between here and there). Installing anyway; the client keeps trying until it can connect."
    else
        say "server: couldn't check port $CLIENT_PORT (no bash or nc here); the client's log will say"
    fi
fi

TEMPORARY=$(mktemp -d)
trap 'rm -rf "$TEMPORARY"' EXIT

# ---------------------------------------------------------------- Java 21 ----------------------------------------------
java_major()
{
    "$1" -version 2>&1 | head -1 | sed -e 's/^[^"]*"\([0-9]*\).*$/\1/'
}

find_java()
{
    for candidate in "$(command -v java 2>/dev/null)" /usr/lib/jvm/bellsoft-java21*/bin/java /usr/lib/jvm/java-21*/bin/java /usr/lib/jvm/jre-21*/bin/java /usr/lib/jvm/*-21-*/bin/java
    do
        if [ -n "$candidate" ] && [ -x "$candidate" ] && [ "$(java_major "$candidate")" -ge 21 ] 2>/dev/null
        then
            echo "$candidate"
            return 0
        fi
    done
    return 1
}

# installs the server's packages for this kind of machine (.rpm or .deb, 64-bit x86)
install_packages()
{
    [ "$(id -u)" = 0 ] || fail "Java 21 isn't installed; install it, or run this as root to install it from the server"
    if command -v rpm >/dev/null 2>&1 && [ -f /etc/redhat-release ]
    then
        TYPE=rpm
    elif command -v dpkg >/dev/null 2>&1
    then
        TYPE=deb
    else
        fail "neither rpm nor dpkg here; install Java 21 by hand"
    fi
    PACKAGES="$TEMPORARY/packages"
    mkdir -p "$PACKAGES"
    fetch "$WEB_URL/install/packages" "$TEMPORARY/package-list"
    FOUND=0
    while read -r MD5 NAME
    do
        case "$NAME" in
            *.$TYPE) ;;
            *) continue;;
        esac
        case "$NAME" in
            *i386*|*i586*|*i686*|*aarch64*|*arm64*) continue;;
        esac
        say "fetching $NAME"
        fetch "$WEB_URL/install/packages/$NAME" "$PACKAGES/$NAME"
        echo "$MD5  $PACKAGES/$NAME" | md5sum -c --quiet - || fail "$NAME doesn't match its MD5"
        FOUND=$((FOUND + 1))
    done < "$TEMPORARY/package-list"
    [ "$FOUND" -gt 0 ] || fail "the server has no .$TYPE packages to install Java from"
    if [ "$TYPE" = rpm ]
    then
        # with the system's repositories when they work - they add the X11, ALSA and font libraries the Java rpm lists;
        # without them on a machine whose repositories are gone (RHEL 6), since a client never opens a window or plays a sound
        if command -v dnf >/dev/null 2>&1 && dnf -y -q --nogpgcheck install "$PACKAGES"/*.rpm
        then
            :
        elif command -v yum >/dev/null 2>&1 && yum -y -q --nogpgcheck localinstall "$PACKAGES"/*.rpm
        then
            :
        else
            say "the package manager couldn't add the GUI and sound libraries; installing without them (a client doesn't use them)"
            rpm -Uvh --replacepkgs --nodeps "$PACKAGES"/*.rpm
        fi
    else
        dpkg -i "$PACKAGES"/*.deb || { apt-get -y -qq -f install && dpkg -i "$PACKAGES"/*.deb; } || fail "couldn't install the packages"
    fi
}

JAVA=$(find_java || true)
if [ -z "$JAVA" ]
then
    say "Java 21 isn't installed; installing it from the server"
    install_packages
    JAVA=$(find_java || true)
fi
[ -n "$JAVA" ] || fail "couldn't find Java 21 after installing it"
say "Java: $JAVA"

# ---------------------------------------------------------------- the client -------------------------------------------
# the release's jars, each checked against the server's MD5
LIB="$DIR/releases/$RELEASE/lib"
mkdir -p "$LIB" "$DIR/bin" "$DIR/config"
fetch "$WEB_URL/install/manifest" "$TEMPORARY/manifest"
COUNT=0
while read -r MD5 NAME
do
    [ -n "$NAME" ] || continue
    fetch "$WEB_URL/install/release/$RELEASE/$NAME" "$LIB/$NAME"
    echo "$MD5  $LIB/$NAME" | md5sum -c --quiet - || fail "$NAME doesn't match its MD5"
    COUNT=$((COUNT + 1))
done < "$TEMPORARY/manifest"
[ "$COUNT" -gt 0 ] || fail "the server's manifest for release $RELEASE is empty"
echo "$RELEASE" > "$DIR/releases/current"
say "release $RELEASE: $COUNT jars in $LIB"

# the client's policy: the server may write anywhere but the never-read paths (secrets), so its files can be managed.
# A new client gets the server's default (from the server, not the release, so an older release doesn't bring an older
# one); one already here keeps everything it has, and gets <allowWrite path="/**"/> if it hasn't got it
POLICY="$DIR/config/policy.xml"
if [ -f "$POLICY" ]
then
    # lines that start with the element, so not the examples in its comments
    if grep -qE '^[[:space:]]*<allowWrite path="/\*\*"' "$POLICY"
    then
        say "policy: kept $POLICY - the server may write anywhere but the never-read paths"
    else
        cp -p "$POLICY" "$POLICY.before-install"
        sed -e 's#^\([[:space:]]*\)</policy>#    <!-- added by the install script: the server may write anywhere but the never-read paths -->\
    <allowWrite path="/**"/>\
\1</policy>#' "$POLICY.before-install" > "$POLICY"
        grep -qE '^[[:space:]]*<allowWrite path="/\*\*"' "$POLICY" || fail "couldn't add the write rule to $POLICY (it's as it was in $POLICY.before-install)"
        say "policy: added <allowWrite path=\"/**\"/> to $POLICY - the server may write anywhere but the never-read paths"
        say "  (the rest kept; the old one is $POLICY.before-install)"
    fi
else
    fetch "$WEB_URL/install/client-policy.xml" "$POLICY" || fail "couldn't fetch the client policy"
    chmod 644 "$POLICY"
    say "policy: new - the server may write anywhere but the never-read paths (lock it down in $POLICY)"
fi

fetch "$WEB_URL/install/capo-client-launcher.sh" "$DIR/bin/capo-client-launcher.sh"
chmod 755 "$DIR/bin/capo-client-launcher.sh"
# capo-client.sh policy update: takes a policy the server keeps for this client, on a machine it can't write to
fetch "$WEB_URL/install/capo-client-policy.sh" "$DIR/bin/capo-client-policy.sh"
chmod 755 "$DIR/bin/capo-client-policy.sh"

# what the client is started with; the one-time password is only needed until it has registered
ARGUMENTS="--SERVER_LIST $SERVER --SERVER_PORT $CLIENT_PORT --CLIENT_AS_SERVICE true"
if [ -n "$OTP" ]
then
    ARGUMENTS="$ARGUMENTS --CLIENT_VERIFICATION_PASSWORD $OTP"
fi
cat > "$DIR/bin/capo-client.sh" <<START
#!/bin/sh
# starts the capo client through its launcher (made by the capo install script);
# capo-client.sh policy update [-y] takes the policy the server keeps for this client
if [ "\$1" = policy ]
then
    shift
    exec '$DIR/bin/capo-client-policy.sh' "\$@" --dir '$DIR'
fi
export JAVA='$JAVA'
exec '$DIR/bin/capo-client-launcher.sh' '$DIR' '$LIB/*' $ARGUMENTS
START
chmod 700 "$DIR/bin/capo-client.sh"

# wait_for_client - follows the client's log (client.log in its directory) from where it was before it was started,
# until it has registered and checked in, it fails, or $WAIT seconds go by; says which
LOG="$DIR/client.log"
LOG_START=$( (wc -c < "$LOG") 2>/dev/null || echo 0)
# its log is client.log - or client.log.1 when another client still holds client.log's lock - so it reads every
# client.log* written since this mark
MARK="$TEMPORARY/started"
touch "$MARK"
sleep 1

# new_log - what the client has logged since it was started
new_log()
{
    for FILE in $(find "$DIR" -maxdepth 1 -name 'client.log*' ! -name '*.lck' -newer "$MARK" 2>/dev/null)
    do
        if [ "$FILE" = "$LOG" ]
        then
            tail -c +$((LOG_START + 1)) "$FILE" 2>/dev/null
        else
            cat "$FILE"
        fi
    done
}
wait_for_client()
{
    say "waiting up to $WAIT seconds for the client to check in with $SERVER_HOST..."
    WAITED=0
    while [ "$WAITED" -lt "$WAIT" ]
    do
        sleep 2
        WAITED=$((WAITED + 2))
        NEW=$(new_log)
        [ -n "$NEW" ] || continue
        if echo "$NEW" | grep -q "Wrong Password"
        then
            say "FAILED: the server refused the one-time password - check it under Admin > Client registration (or"
            say "  Documentation > Installing a client) and run this again with --otp '<password>'"
            return 1
        fi
        # logged only once it has registered (if it had to), identified itself and had its first request answered
        if echo "$NEW" | grep -q "Running CapoClient as a service"
        then
            CLIENT_ID=$(sed -n -e 's/.*key="CLIENT_ID" value="\([^"]*\)".*/\1/p' "$DIR/config/config.xml" 2>/dev/null | head -1)
            say "connected: registered as ${CLIENT_ID:-(id not found)} and checked in with $SERVER_HOST:$CLIENT_PORT after $WAITED seconds"
            say "  it shows under clients in the server's tree (by its hostname, $(hostname))"
            return 0
        fi
        PROBLEM=$(echo "$NEW" | grep -E "SEVERE|Connection refused|No route to host|UnknownHost|connect timed out|SSLHandshake" | grep -v "^SEVERE: *$" | tail -1)
        if [ -n "$PROBLEM" ] && [ -z "$REPORTED" ]
        then
            REPORTED=yes
            say "the client reports: $PROBLEM"
            say "  (still waiting - it retries)"
        fi
    done
    say "NOT CONNECTED after $WAIT seconds."
    [ "$REACHABLE" = no ] && say "  $SERVER_HOST port $CLIENT_PORT wasn't reachable from here - see the firewall note above"
    say "  The client keeps trying; its log is $LOG"
    new_log | tail -n 15 | sed -e 's/^/    /'
    return 3
}

if [ "$SERVICE" = no ]
then
    say "installed in $DIR; start it with $DIR/bin/capo-client.sh"
    exit 0
fi

# ---------------------------------------------------------------- the service ------------------------------------------
# SELinux: the service runs $DIR/bin/capo-client.sh, which systemd only executes if it's labelled for it - fine under /opt
# (usr_t), refused under /var (var_t: "203/EXEC Permission denied"), so bin/ is labelled bin_t; a semanage rule keeps it
# through a relabel, chcon does without semanage
if command -v selinuxenabled >/dev/null 2>&1 && selinuxenabled
then
    restorecon -R "$DIR"
    if command -v semanage >/dev/null 2>&1 && { semanage fcontext -a -t bin_t "$DIR/bin(/.*)?" || semanage fcontext -m -t bin_t "$DIR/bin(/.*)?"; } && restorecon -R "$DIR/bin"
    then
        :
    else
        say "no semanage rule for $DIR/bin: labelled with chcon (a full relabel undoes it - the server's label-capo-client task redoes it)"
        chcon -R -t bin_t "$DIR/bin"
    fi
fi

if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]
then
    cat > /etc/systemd/system/capo-client.service <<UNIT
[Unit]
Description=Capo client (server $SERVER)
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=$DIR/bin/capo-client.sh
WorkingDirectory=$DIR
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
UNIT
    systemctl daemon-reload
    systemctl enable capo-client.service
    systemctl restart capo-client.service
    say "capo-client is running; see: systemctl status capo-client, journalctl -u capo-client, $LOG"
else
    # no systemd (RHEL 6): a SysV init script; the launcher already restarts the client into new releases
    cat > /etc/init.d/capo-client <<INIT
#!/bin/sh
#
# capo-client   Capo client (server $SERVER)
#
# chkconfig: 345 95 05
# description: Capo client - runs $DIR/bin/capo-client.sh
#
PIDFILE=/var/run/capo-client.pid
LOG=/var/log/capo-client.log
running()
{
    [ -f \$PIDFILE ] && kill -0 \$(cat \$PIDFILE) 2>/dev/null
}
case "\$1" in
    start)
        if running
        then
            echo "capo-client is already running"
            exit 0
        fi
        cd '$DIR'
        setsid '$DIR/bin/capo-client.sh' >> \$LOG 2>&1 < /dev/null &
        echo \$! > \$PIDFILE
        echo "capo-client started"
        ;;
    stop)
        if running
        then
            # the launcher and the client it started share its session
            PID=\$(cat \$PIDFILE)
            pkill -TERM -s \$PID 2>/dev/null || kill \$PID
            sleep 3
        fi
        rm -f \$PIDFILE
        echo "capo-client stopped"
        ;;
    restart)
        \$0 stop
        \$0 start
        ;;
    status)
        if running
        then
            echo "capo-client is running (\$(cat \$PIDFILE))"
        else
            echo "capo-client is stopped"
            exit 3
        fi
        ;;
    *)
        echo "Usage: \$0 {start|stop|restart|status}"
        exit 2
        ;;
esac
INIT
    chmod 755 /etc/init.d/capo-client
    if command -v chkconfig >/dev/null 2>&1
    then
        chkconfig --add capo-client
        chkconfig capo-client on
    elif command -v update-rc.d >/dev/null 2>&1
    then
        update-rc.d capo-client defaults
    fi
    /etc/init.d/capo-client restart
    say "capo-client is running; see: service capo-client status, /var/log/capo-client.log, $LOG"
fi

# set -e would stop at a failed wait before saying why; it says, and the exit code tells a script
STATUS=0
wait_for_client || STATUS=$?
exit $STATUS
