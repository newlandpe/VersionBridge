#!/usr/bin/env bash
# Requires JDK 17+ and libs/Waterdog.jar (https://github.com/WaterdogPE/WaterdogPE/releases)
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/classes build/test
javac -proc:none --release 17 -cp libs/Waterdog.jar -d build/classes $(find src/main -name '*.java')
cp -r src/main/resources/. build/classes/
jar --create --file build/VersionBridge.jar -C build/classes .
javac -proc:none -cp libs/Waterdog.jar:build/classes -d build/test $(find src/test -name "*.java")
java -Dio.netty.leakDetection.level=PARANOID -cp libs/Waterdog.jar:build/classes:build/test SelfTest
java -Dio.netty.leakDetection.level=PARANOID -cp libs/Waterdog.jar:build/classes:build/test io.github.chernegasergiy.versionbridge.waterdog.HandshakeTest
java -Dio.netty.leakDetection.level=PARANOID -cp libs/Waterdog.jar:build/classes:build/test io.github.chernegasergiy.versionbridge.waterdog.AllVersionsTest
java -Dio.netty.leakDetection.level=PARANOID -cp libs/Waterdog.jar:build/classes:build/test io.github.chernegasergiy.versionbridge.waterdog.InventoryCompatibilityHarness
java -Dio.netty.leakDetection.level=PARANOID -cp libs/Waterdog.jar:build/classes:build/test io.github.chernegasergiy.versionbridge.waterdog.ProtocolAuditTest
