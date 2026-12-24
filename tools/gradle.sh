#!/usr/bin/env bash
# One Gradle build at a time, so parallel work does not start several daemons.
cd "$(dirname "$0")/.." && exec flock /tmp/parley-gradle.lock ./gradlew "$@"
