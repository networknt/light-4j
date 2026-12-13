#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 ]]; then
    echo "Usage: JAVA_HOME=/path/to/temurin25 bash $0 FIXTURE_DIRECTORY" >&2
    exit 2
fi
sources=$(cd "$(dirname "$0")/concurrent-hash-set-fixture-sources" && pwd)
(cd "$sources" && sha256sum --check --strict SHA256SUMS)
fixtures=$(cd "$1" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
output="$work/generated"
mkdir -p "$output"
javac_bin="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! "$java_bin" -version 2>&1 | grep -F 'Temurin-25.0.5.1+2' >/dev/null; then
    echo "Fixture verification requires Eclipse Temurin JDK 25.0.5.1+2" >&2
    exit 1
fi
if [[ $("$javac_bin" -version 2>/dev/null) != "javac 25.0.5.1" ]]; then
    echo "Fixture verification requires javac 25.0.5.1" >&2
    exit 1
fi

cat > "$work/GenerateFixture.java" <<'JAVA'
import com.networknt.utility.ConcurrentHashSet;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

class GenerateFixture {
    public static void main(String[] args) throws Exception {
        ConcurrentHashSet<String> set = new ConcurrentHashSet<>();
        if (args[1].equals("nonempty")) {
            set.add("alpha");
            set.add("beta");
        }
        try (var out = new ObjectOutputStream(Files.newOutputStream(Path.of(args[0])))) {
            out.writeObject(set);
        }
    }
}
JAVA

generate_set() {
    local snapshot=$1 filename=$2 mode=$3
    mkdir -p "$work/$snapshot"
    "$javac_bin" -d "$work/$snapshot" "$sources/$snapshot/ConcurrentHashSet.java" "$work/GenerateFixture.java"
    "$java_bin" -cp "$work/$snapshot" GenerateFixture "$output/$filename" "$mode"
}

generate_set legacy concurrent-hash-set-empty-ab14cbd.ser empty
generate_set v1 concurrent-hash-set-nonempty-v1.ser nonempty

cat > "$work/ConcurrentHashSetLegacySubclass.java" <<'JAVA'
package com.networknt.utility;

import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;

class ConcurrentHashSetLegacySubclass implements Serializable {
    private static final long serialVersionUID = 1L;

    public static void main(String[] args) throws Exception {
        try (var out = new ObjectOutputStream(Files.newOutputStream(Path.of(args[0])))) {
            out.writeObject(new ConcurrentHashSetLegacySubclass());
        }
    }
}
JAVA

mkdir -p "$work/legacy-subclass"
"$javac_bin" -d "$work/legacy-subclass" "$work/ConcurrentHashSetLegacySubclass.java"
"$java_bin" -cp "$work/legacy-subclass" com.networknt.utility.ConcurrentHashSetLegacySubclass "$output/concurrent-hash-set-legacy-subclass.ser"

for name in concurrent-hash-set-empty-ab14cbd.ser concurrent-hash-set-nonempty-v1.ser concurrent-hash-set-legacy-subclass.ser; do
    if ! cmp -s "$output/$name" "$fixtures/$name"; then
        printf 'Fixture missing or different: %s\n' "$fixtures/$name" >&2
        exit 1
    fi
    printf 'Verified %s\n' "$name"
done
