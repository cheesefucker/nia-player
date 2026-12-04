Unicode true
!include "MUI2.nsh"
!include "Sections.nsh"

!ifndef VERSION
  !define VERSION "0.1.0"
!endif

Name "ponos"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\ponos"
InstallDirRegKey HKCU "Software\ponos" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
BrandingText "ponos ${VERSION}"

!define MUI_ICON "${STAGE}\ponos.ico"
!define MUI_UNICON "${STAGE}\ponos.ico"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\ponos.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Запустить ponos"

!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Russian"

!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\ponos"

Section "ponos" SectionMain
  SectionIn RO
  nsExec::Exec 'taskkill /IM ponos.exe /F'
  nsExec::Exec 'taskkill /IM slskd.exe /F'
  Sleep 1000
  SetOutPath "$INSTDIR"
  File "${STAGE}\ponos.exe"
  File "${STAGE}\ponos-server.exe"
  File "${STAGE}\ffmpeg.exe"
  File "${STAGE}\yt-dlp.exe"
  File "${STAGE}\deno.exe"
  File "${STAGE}\ponos.ico"
  RMDir /r "$INSTDIR\slskd"
  RMDir /r "$INSTDIR\web"
  SetOutPath "$INSTDIR\slskd"
  File /r "${STAGE}\slskd\*"
  SetOutPath "$INSTDIR\web"
  File /nonfatal /r "${STAGE}\web\*"
  SetOutPath "$INSTDIR"
  WriteRegStr HKCU "Software\ponos" "InstallDir" "$INSTDIR"
  CreateDirectory "$SMPROGRAMS\ponos"
  CreateShortcut "$SMPROGRAMS\ponos\ponos.lnk" "$INSTDIR\ponos.exe" "" "$INSTDIR\ponos.ico"
  CreateShortcut "$SMPROGRAMS\ponos\Удалить ponos.lnk" "$INSTDIR\uninstall.exe"
  WriteUninstaller "$INSTDIR\uninstall.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "ponos"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "ponos"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\ponos.ico"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
SectionEnd

Section "Запускать вместе с Windows (в трее)" SectionAutostart
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "ponos" '"$INSTDIR\ponos.exe" --hidden'
SectionEnd

Section "Ярлык на рабочем столе" SectionDesktop
  CreateShortcut "$DESKTOP\ponos.lnk" "$INSTDIR\ponos.exe" "" "$INSTDIR\ponos.ico"
SectionEnd

Section "Uninstall"
  nsExec::Exec 'taskkill /IM ponos.exe /F'
  nsExec::Exec 'taskkill /IM slskd.exe /F'
  Sleep 1000
  Delete "$INSTDIR\ponos.exe"
  Delete "$INSTDIR\ponos-server.exe"
  Delete "$INSTDIR\ffmpeg.exe"
  Delete "$INSTDIR\yt-dlp.exe"
  Delete "$INSTDIR\deno.exe"
  Delete "$INSTDIR\ponos.ico"
  RMDir /r "$INSTDIR\slskd"
  RMDir /r "$INSTDIR\web"
  Delete "$INSTDIR\uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\ponos\ponos.lnk"
  Delete "$SMPROGRAMS\ponos\Удалить ponos.lnk"
  RMDir "$SMPROGRAMS\ponos"
  Delete "$DESKTOP\ponos.lnk"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "ponos"
  DeleteRegKey HKCU "${UNINSTALL_KEY}"
  DeleteRegKey HKCU "Software\ponos"
SectionEnd

Function .onInit
  IfSilent 0 onInitDone
  ReadRegStr $0 HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "ponos"
  StrCmp $0 "" 0 keepAutostart
  !insertmacro UnselectSection ${SectionAutostart}
  keepAutostart:
  IfFileExists "$DESKTOP\ponos.lnk" onInitDone
  !insertmacro UnselectSection ${SectionDesktop}
  onInitDone:
FunctionEnd

Function .onInstSuccess
  IfSilent 0 onInstSuccessDone
  Exec '"$INSTDIR\ponos.exe"'
  onInstSuccessDone:
FunctionEnd
