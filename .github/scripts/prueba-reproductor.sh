#!/bin/bash
# Corre dentro del emulador: instala, graba la pantalla y ejecuta la prueba del reproductor.
set -x
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb logcat -c
adb shell screenrecord --bit-rate 4000000 --time-limit 175 /sdcard/prueba.mp4 &
GRAB=$!
sleep 2
adb shell am instrument -w -r com.jhaket.iptv.test/androidx.test.runner.AndroidJUnitRunner | tee salida/resultado-prueba.txt
sleep 3
adb shell pkill -INT screenrecord; sleep 6; kill $GRAB 2>/dev/null
adb pull /sdcard/prueba.mp4 salida/prueba-reproductor.mp4
adb logcat -d -s JKPRUEBA:I > salida/estado-reproductor.txt
adb logcat -d | grep -iE "ExoPlayer|PlayerActivity|MediaCodec|JKPRUEBA|AndroidRuntime" | tail -400 > salida/logcat.txt
ls -la salida
