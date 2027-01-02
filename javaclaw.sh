#!/bin/sh
# Starts JavaClaw and starts it again whenever it exits with code 75, which it does after a configuration
# change. Any other exit code stops the loop and is passed on.
#
# Usage: ./javaclaw.sh <command that starts JavaClaw> [arguments]
#   e.g. ./javaclaw.sh java -jar app/build/libs/app-1.0.0-SNAPSHOT.jar
#
# JavaClaw keeps its data in ~/.javaclaw; set JAVACLAW_HOME to use another directory.
if [ "$#" -eq 0 ]; then
    echo "Usage: $0 <command that starts JavaClaw> [arguments]" >&2
    exit 64
fi
# Tells JavaClaw that something starts it again, so it exits after a configuration change
JAVACLAW_SUPERVISED=true
export JAVACLAW_SUPERVISED
while :; do
    "$@"
    status=$?
    if [ "$status" -ne 75 ]; then
        exit "$status"
    fi
    echo "Starting JavaClaw again" >&2
done
