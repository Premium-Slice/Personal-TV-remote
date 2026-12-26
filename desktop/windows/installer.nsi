; Installs for one person, so Windows doesn't ask for an administrator.
Unicode true
!include "MUI2.nsh"
Name "TV Remote"
OutFile "${OUT}"
RequestExecutionLevel user
InstallDir "$LOCALAPPDATA\Programs\TV Remote"
SetCompressor /SOLID lzma
SetCompressorDictSize 64
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "TV Remote"
VIAddVersionKey "FileDescription" "TV Remote setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" ""

!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\TV Remote"
!define MUI_ICON "icon.ico"
!define MUI_UNICON "icon.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\TV Remote.exe"
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section
  IfFileExists "$EXEDIR\${JAVA}" found
    MessageBox MB_ICONSTOP "${JAVA} is missing. Keep it in the same folder as this installer." /SD IDOK
    Abort
  found:
  ; Files that are in use can't be replaced.
  IfFileExists "$INSTDIR\TV Remote.exe" 0 ready
  check:
    ClearErrors
    FileOpen $0 "$INSTDIR\runtime\lib\modules" a
    FileClose $0
    IfErrors 0 ready
    MessageBox MB_RETRYCANCEL "Close TV Remote first, then choose Retry." /SD IDCANCEL IDRETRY check
    Abort
  ready:
  ; Old libraries must not stay next to newer ones.
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  SetOutPath "$INSTDIR"
  File /r /x runtime "${FILES}\*"
  ExecWait '"$EXEDIR\${JAVA}" /S /D=$INSTDIR' $0
  IntCmp $0 0 +3
    MessageBox MB_ICONSTOP "The Java part could not be installed. Run this installer again." /SD IDOK
    Abort
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\TV Remote.lnk" "$INSTDIR\TV Remote.exe"
  WriteRegStr HKCU "${KEY}" "DisplayName" "TV Remote"
  WriteRegStr HKCU "${KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${KEY}" "DisplayIcon" "$INSTDIR\TV Remote.exe"
  WriteRegStr HKCU "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${KEY}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  Delete "$INSTDIR\TV Remote.exe"
  Delete "$INSTDIR\tv.exe"
  Delete "$INSTDIR\AI assistant guide.md"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\TV Remote.lnk"
  DeleteRegKey HKCU "${KEY}"
  ; Pairing and keys, which the person would not expect to stay behind.
  Delete "$APPDATA\TV Remote\config"
  Delete "$APPDATA\TV Remote\recent"
  RMDir "$APPDATA\TV Remote"
SectionEnd
