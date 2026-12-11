#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 ]]; then
    echo "Usage: JAVA_HOME=/path/to/jdk25 bash $0 OUTPUT_DIRECTORY" >&2
    exit 2
fi
root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
mkdir -p "$1"
output=$(cd "$1" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
javac_bin="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
source_path=utility/src/main/java/com/networknt/utility/ConcurrentHashSet.java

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
    local revision=$1 filename=$2 mode=$3
    mkdir -p "$work/$revision"
    if [[ "$revision" == working-tree ]]; then
        cp "$root/$source_path" "$work/ConcurrentHashSet.java"
    else
        git -C "$root" show "$revision:$source_path" > "$work/ConcurrentHashSet.java"
    fi
    "$javac_bin" -d "$work/$revision" "$work/ConcurrentHashSet.java" "$work/GenerateFixture.java"
    "$java_bin" -cp "$work/$revision" GenerateFixture "$output/$filename" "$mode"
}

generate_set ab14cbdd4a023ada3cd4c07a97b8a11b55f9f3e1 concurrent-hash-set-empty-ab14cbd.ser empty
generate_set working-tree concurrent-hash-set-nonempty-v1.ser nonempty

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

mkdir -p "$work/legacy"
"$javac_bin" -d "$work/legacy" "$work/ConcurrentHashSetLegacySubclass.java"
"$java_bin" -cp "$work/legacy" com.networknt.utility.ConcurrentHashSetLegacySubclass "$output/concurrent-hash-set-legacy-subclass.ser"
