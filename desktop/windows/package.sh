#!/bin/sh
# Builds the Windows installer on Linux. Needs mingw-w64, nsis, and a Java runtime for Windows made with jlink.
# Usage: package.sh VERSION RUNTIME_FOLDER OUTPUT_FOLDER
# Both files that it makes must stay in the same folder.
set -eu
version=$1 runtime=$2 out=$(realpath -m "$3")
cd "$(dirname "$0")"
files=../build/windows
numbers=$(echo "$version" | tr . ,),0
compile() {
    x86_64-w64-mingw32-windres "-DVERSION_NUMBERS=$numbers" "-DVERSION_TEXT=\\\"$version\\\"" launcher.rc -O coff -o "$files.res"
    x86_64-w64-mingw32-gcc -Os -s -Wall -municode "$@" launcher.c "$files.res" -lshell32
}
compile -mconsole -DCLI -o $files/tv.exe
compile -mwindows -o "$files/TV Remote.exe"
rm -f "$files.res"
rm -rf $files/runtime
cp -r "$runtime" $files/runtime
cp ../src/main/resources/assistant-guide.md "$files/AI assistant guide.md"
python3 store.py $files/app
java=TV-Remote-Java-$version.exe
makensis -V2 "-DVERSION=$version" "-DFILES=$files" "-DOUT=$out/$java" java.nsi &
makensis -V2 "-DVERSION=$version" "-DFILES=$files" "-DJAVA=$java" "-DOUT=$out/TV-Remote-Setup-$version.exe" installer.nsi
wait $!
