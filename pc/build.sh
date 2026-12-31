#!/bin/sh
# Buduje build/DiscoPolo.jar i build/DiscoPoloHost.jar (JDK 17+).
# "package" robi dodatkowo programy z wbudowana Java (jpackage).
set -e
cd "$(dirname "$0")/.."
rm -rf build/pc build/jar build/windows
mkdir -p build/pc/client build/pc/host build/jar/client build/jar/host

javac -encoding utf-8 --release 17 -d build/pc/client \
    pc/common/dp/*.java pc/client/dp/*.java app/src/main/java/fi/gtrxac/discord/voice/Adpcm.java
javac -encoding utf-8 --release 17 -d build/pc/host pc/common/dp/*.java pc/host/dp/*.java

jar --create --file build/jar/client/DiscoPolo.jar --main-class dp.Client -C build/pc/client .
jar --create --file build/jar/host/DiscoPoloHost.jar --main-class dp.Host -C build/pc/host .
cp build/jar/client/DiscoPolo.jar build/jar/host/DiscoPoloHost.jar build/

if [ "$1" = package ]; then
    jpackage --type app-image --name DiscoPolo --dest build/windows \
        --input build/jar/client --main-jar DiscoPolo.jar
    jpackage --type app-image --name "DiscoPolo Host" --dest build/windows \
        --input build/jar/host --main-jar DiscoPoloHost.jar
fi
