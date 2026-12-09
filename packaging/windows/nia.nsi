Unicode true
!include "MUI2.nsh"
!include "Sections.nsh"

!ifndef VERSION
  !define VERSION "0.1.0"
!endif

Name "nia"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\nia"
InstallDirRegKey HKCU "Software\nia" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
BrandingText "nia ${VERSION}"

!define MUI_ICON "${STAGE}\nia.ico"
!define MUI_UNICON "${STAGE}\nia.ico"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\nia.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Запустить nia"

!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Russian"

!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\nia"

Section "nia" SectionMain
  SectionIn RO
  nsExec::Exec 'taskkill /IM nia.exe /F'
  nsExec::Exec 'taskkill /IM slskd.exe /F'
  Sleep 1000
  SetOutPath "$INSTDIR"
  File "${STAGE}\nia.exe"
  File "${STAGE}\nia-server.exe"
  File "${STAGE}\ffmpeg.exe"
  File "${STAGE}\yt-dlp.exe"
  File "${STAGE}\deno.exe"
  File "${STAGE}\nia.ico"
  RMDir /r "$INSTDIR\slskd"
  RMDir /r "$INSTDIR\web"
  SetOutPath "$INSTDIR\slskd"
  File /r "${STAGE}\slskd\*"
  SetOutPath "$INSTDIR\web"
  File /nonfatal /r "${STAGE}\web\*"
  SetOutPath "$INSTDIR"
  WriteRegStr HKCU "Software\nia" "InstallDir" "$INSTDIR"
  CreateDirectory "$SMPROGRAMS\nia"
  CreateShortcut "$SMPROGRAMS\nia\nia.lnk" "$INSTDIR\nia.exe" "" "$INSTDIR\nia.ico"
  CreateShortcut "$SMPROGRAMS\nia\Удалить nia.lnk" "$INSTDIR\uninstall.exe"
  WriteUninstaller "$INSTDIR\uninstall.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "nia"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "nia"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\nia.ico"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1
SectionEnd

Section "Запускать вместе с Windows (в трее)" SectionAutostart
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "nia" '"$INSTDIR\nia.exe" --hidden'
SectionEnd

Section "Ярлык на рабочем столе" SectionDesktop
  CreateShortcut "$DESKTOP\nia.lnk" "$INSTDIR\nia.exe" "" "$INSTDIR\nia.ico"
SectionEnd

Section "Uninstall"
  nsExec::Exec 'taskkill /IM nia.exe /F'
  nsExec::Exec 'taskkill /IM slskd.exe /F'
  Sleep 1000
  Delete "$INSTDIR\nia.exe"
  Delete "$INSTDIR\nia-server.exe"
  Delete "$INSTDIR\ffmpeg.exe"
  Delete "$INSTDIR\yt-dlp.exe"
  Delete "$INSTDIR\deno.exe"
  Delete "$INSTDIR\nia.ico"
  RMDir /r "$INSTDIR\slskd"
  RMDir /r "$INSTDIR\web"
  Delete "$INSTDIR\uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\nia\nia.lnk"
  Delete "$SMPROGRAMS\nia\Удалить nia.lnk"
  RMDir "$SMPROGRAMS\nia"
  Delete "$DESKTOP\nia.lnk"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "nia"
  DeleteRegKey HKCU "${UNINSTALL_KEY}"
  DeleteRegKey HKCU "Software\nia"
SectionEnd

Function .onInit
  IfSilent 0 onInitDone
  ReadRegStr $0 HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "nia"
  StrCmp $0 "" 0 keepAutostart
  !insertmacro UnselectSection ${SectionAutostart}
  keepAutostart:
  IfFileExists "$DESKTOP\nia.lnk" onInitDone
  !insertmacro UnselectSection ${SectionDesktop}
  onInitDone:
FunctionEnd

Function .onInstSuccess
  IfSilent 0 onInstSuccessDone
  Exec '"$INSTDIR\nia.exe"'
  onInstSuccessDone:
FunctionEnd
