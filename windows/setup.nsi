; Flow 的 Windows 安装程序。用法：makensis -DEXE=Flow.exe 的位置 -DOUT=输出位置 windows/setup.nsi
Unicode true
ManifestDPIAware true
!ifndef VERSION
  !define VERSION "26.4.1"
!endif
!define UNINSTALL "Software\Microsoft\Windows\CurrentVersion\Uninstall\Flow"
!include MUI2.nsh
!include x64.nsh
!include WinVer.nsh
!include LogicLib.nsh
!include FileFunc.nsh

Name "Flow"
OutFile "${OUT}"
InstallDir "$PROGRAMFILES64\Flow"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
BrandingText "Flow ${VERSION}"
; 版本号可以是 26.4，也可以是 26.4.1，这里要补成四段。
!searchparse /noerrors "${VERSION}.0.0.0" "" V1 "." V2 "." V3 "."
VIProductVersion "${V1}.${V2}.${V3}.0"
VIAddVersionKey "ProductName" "Flow"
VIAddVersionKey "FileDescription" "Flow Setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "CompanyName" "NixNaug"
VIAddVersionKey "LegalCopyright" "GPL-3.0"

!define MUI_ICON "flow.ico"
!define MUI_UNICON "flow.ico"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\Flow.exe"
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"
!insertmacro MUI_LANGUAGE "English"

LangString NeedNew ${LANG_SIMPCHINESE} "需要 64 位的 Windows 10 或更高版本。"
LangString NeedNew ${LANG_ENGLISH} "64-bit Windows 10 or later is required."
LangString StillOpen ${LANG_SIMPCHINESE} "Flow 还在运行，关不掉。请先从右下角的图标退出，再点「重试」。"
LangString StillOpen ${LANG_ENGLISH} "Flow is still running. Quit it from the tray icon, then click Retry."
LangString KeepData ${LANG_SIMPCHINESE} "要不要同时删除保存的代理配置和静态 IP？$\n$\n选「否」会留着，以后重装还能用。"
LangString KeepData ${LANG_ENGLISH} "Also delete your saved proxy profiles and static IP?$\n$\nChoose No to keep them for a later reinstall."

; 让正在运行的 Flow 自己收尾退出：关掉虚拟网卡、还原系统代理，然后才能换文件。
!macro CloseFlow UN
Function ${UN}CloseFlow
  IfFileExists "$INSTDIR\Flow.exe" 0 done
  ExecWait '"$INSTDIR\Flow.exe" --quit'
  retry:
  StrCpy $1 0
  wait:
    ClearErrors
    FileOpen $0 "$INSTDIR\Flow.exe" a
    IfErrors 0 free
    Sleep 500
    IntOp $1 $1 + 1
    IntCmp $1 20 ask wait ask
  ask:
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "$(StillOpen)" /SD IDCANCEL IDRETRY retry
    Abort
  free:
    FileClose $0
  done:
FunctionEnd
!macroend
!insertmacro CloseFlow ""
!insertmacro CloseFlow "un."

Function .onInit
  ${IfNot} ${RunningX64}
  ${OrIfNot} ${AtLeastWin10}
    MessageBox MB_OK|MB_ICONSTOP "$(NeedNew)" /SD IDOK
    Abort
  ${EndIf}
  SetRegView 64
  ReadRegStr $0 HKLM "${UNINSTALL}" "InstallLocation"
  ${If} $0 != ""
    StrCpy $INSTDIR $0
  ${EndIf}
FunctionEnd

Section
  SetRegView 64
  SetShellVarContext all
  Call CloseFlow
  SetOutPath "$INSTDIR"
  File "/oname=Flow.exe" "${EXE}"
  File "/oname=LICENSE.txt" "..\LICENSE"
  File "/oname=THIRD_PARTY.txt" "..\assets\THIRD_PARTY.txt"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Flow.lnk" "$INSTDIR\Flow.exe"
  CreateShortcut "$DESKTOP\Flow.lnk" "$INSTDIR\Flow.exe"
  WriteRegStr HKLM "${UNINSTALL}" "DisplayName" "Flow"
  WriteRegStr HKLM "${UNINSTALL}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "${UNINSTALL}" "DisplayIcon" "$INSTDIR\Flow.exe"
  WriteRegStr HKLM "${UNINSTALL}" "Publisher" "NixNaug"
  WriteRegStr HKLM "${UNINSTALL}" "URLInfoAbout" "https://github.com/NIXNAUG/Flow"
  WriteRegStr HKLM "${UNINSTALL}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${UNINSTALL}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKLM "${UNINSTALL}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINSTALL}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKLM "${UNINSTALL}" "EstimatedSize" "$0"
SectionEnd

Section "Uninstall"
  SetRegView 64
  SetShellVarContext all
  Call un.CloseFlow
  Delete "$INSTDIR\Flow.exe"
  Delete "$INSTDIR\Flow-Setup.exe"
  Delete "$INSTDIR\LICENSE.txt"
  Delete "$INSTDIR\THIRD_PARTY.txt"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\Flow.lnk"
  Delete "$DESKTOP\Flow.lnk"
  DeleteRegKey HKLM "${UNINSTALL}"
  SetShellVarContext current
  MessageBox MB_YESNO|MB_ICONQUESTION|MB_DEFBUTTON2 "$(KeepData)" /SD IDNO IDNO keep
    RMDir /r "$LOCALAPPDATA\Flow"
  keep:
SectionEnd
