#!/bin/sh
# /home/claude/proje (uygulama modulu) -> uygulama/ (derleme kontrolu icin; jniLibs haric)
set -e
rm -rf uygulama && mkdir -p uygulama/src/main
cp /home/claude/proje/build.gradle.kts /home/claude/proje/proguard-rules.pro uygulama/
cp -r /home/claude/proje/src/main/java /home/claude/proje/src/main/res /home/claude/proje/src/main/assets /home/claude/proje/src/main/AndroidManifest.xml uygulama/src/main/
