#!/bin/sh
#
# Installs a capo client and runs it as the capo-client service. Served by the capo server at
# @@WEB_URL@@/install/client.sh, which fills in its own address, client port and default release:
#
#   wget -qO- --no-check-certificate @@WEB_URL@@/install/client.sh | sh -s -- --otp '<one-time password>'
#
# Options:
#   --otp <password>   the server's client verification password, used once to register this machine
#   --dir <directory>  where to install (default /opt/capo/client)
#   --no-service       install only - no service set up or started (and root isn't needed if Java 21 is there)
#
# Works on systemd machines (Alma/Rocky/RHEL 7+, Debian) and on RHEL 6 (SysV init). Java 21 comes from the server's
# packages if it isn't installed: BellSoft Liberica 21 needs only glibc 2.9, so it runs on RHEL 6 as well.
#
set -e

SERVER='@@SERVER@@'
WEB_URL='@@WEB_URL@@'
CLIENT_PORT='@@PORT@@'
RELEASE='@@RELEASE@@'

DIR=/opt/capo/client
OTP=''
SERVICE=yes
while [ $# -gt 0 ]
do
    case "$1" in
        --otp) OTP="$2"; shift 2;;
        --dir) DIR="$2"; shift 2;;
        --no-service) SERVICE=no; shift;;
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

fetch "$WEB_URL/install/capo-client-launcher.sh" "$DIR/bin/capo-client-launcher.sh"
chmod 755 "$DIR/bin/capo-client-launcher.sh"

# what the client is started with; the one-time password is only needed until it has registered
ARGUMENTS="--SERVER_LIST $SERVER --SERVER_PORT $CLIENT_PORT --CLIENT_AS_SERVICE true"
if [ -n "$OTP" ]
then
    ARGUMENTS="$ARGUMENTS --CLIENT_VERIFICATION_PASSWORD $OTP"
fi
cat > "$DIR/bin/capo-client.sh" <<START
#!/bin/sh
# starts the capo client through its launcher (made by the capo install script)
export JAVA='$JAVA'
exec '$DIR/bin/capo-client-launcher.sh' '$DIR' '$LIB/*' $ARGUMENTS
START
chmod 700 "$DIR/bin/capo-client.sh"

if [ "$SERVICE" = no ]
then
    say "installed in $DIR; start it with $DIR/bin/capo-client.sh"
    exit 0
fi

# ---------------------------------------------------------------- the service ------------------------------------------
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
    say "capo-client is running; see: systemctl status capo-client, journalctl -u capo-client"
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
    say "capo-client is running; see: service capo-client status, /var/log/capo-client.log"
fi
