#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build/classes build/test-classes
mkdir -p build/classes build/test-classes evidence
find src/main/java -name '*.java' | sort > build/main-sources.txt
find src/test/java -name '*.java' | sort > build/test-sources.txt
compile() {
    if command -v javac >/dev/null 2>&1; then
        javac "$@"
    else
        java --module jdk.compiler/com.sun.tools.javac.Main "$@"
    fi
}
{
    java -version
    echo "Compiling main and test sources..."
    compile -encoding UTF-8 -d build/classes @build/main-sources.txt
    compile -encoding UTF-8 -cp build/classes -d build/test-classes @build/test-sources.txt
    for test in demo.SmokeTest manual.GbnStandaloneTest manual.Level4EndToEndTest tests.Stage6SelfTest; do
        echo "=== $test ==="
        java -cp build/classes:build/test-classes "$test"
    done
    echo "=== tests.FinalAcceptanceTest ==="
    java -cp build/classes:build/test-classes tests.FinalAcceptanceTest evidence
    echo "ALL TEST PROGRAMS PASSED"
} 2>&1 | tee test_results.txt
