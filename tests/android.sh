#!/bin/bash
# Lance tous les tests sur l'Android branché (ou émulé), puis affiche le journal du moteur YouTube.
chmod +x gradlew
adb logcat -c
./gradlew testDebugUnitTest connectedDebugAndroidTest --stacktrace
result=$?
echo "──────── Journal du moteur YouTube ────────"
adb logcat -d -v time -s MySoundTest MySoundMoteur AndroidRuntime:E TestRunner
exit $result
