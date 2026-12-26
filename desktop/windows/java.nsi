; The Java part of the app, which the main installer runs. It is separate to keep each file small.
Unicode true
Name "TV Remote Java"
OutFile "${OUT}"
Icon "icon.ico"
RequestExecutionLevel user
SilentInstall silent
InstallDir "$LOCALAPPDATA\Programs\TV Remote"
SetCompressor /SOLID lzma
SetCompressorDictSize 64
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "TV Remote"
VIAddVersionKey "FileDescription" "TV Remote setup, Java part"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" ""

Section
  SetOutPath "$INSTDIR\runtime"
  File /r "${FILES}\runtime\*"
SectionEnd
