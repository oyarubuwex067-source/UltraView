Unicode true
Name "UltraView Desktop 0.1.0"
OutFile "../dist/UltraView-0.1.0-Windows-x64-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\UltraViewPreview"
RequestExecutionLevel user
SetCompressor /SOLID lzma
Page instfiles
UninstPage uninstConfirm
UninstPage instfiles
LoadLanguageFile "${NSISDIR}/Contrib/Language files/SimpChinese.nlf"
Section
 SetOutPath "$INSTDIR"
 File /r "../work/windows/*"
 WriteUninstaller "$INSTDIR\Uninstall.exe"
 CreateShortcut "$DESKTOP\UltraView.lnk" "$INSTDIR\UltraView.exe"
 CreateShortcut "$SMPROGRAMS\UltraView.lnk" "$INSTDIR\UltraView.exe"
 WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\UltraViewPreview" "DisplayName" "UltraView Desktop 0.1.0"
 WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\UltraViewPreview" "UninstallString" '"$INSTDIR\Uninstall.exe"'
SectionEnd
Section "Uninstall"
 Delete "$DESKTOP\UltraView.lnk"
 Delete "$SMPROGRAMS\UltraView.lnk"
 DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\UltraViewPreview"
 Delete "$INSTDIR\UltraView.exe"
 Delete "$INSTDIR\README.txt"
 Delete "$INSTDIR\Qt6Core.dll"
 Delete "$INSTDIR\Qt6Widgets.dll"
 Delete "$INSTDIR\Qt6Gui.dll"
 Delete "$INSTDIR\vips.dll"
 Delete "$INSTDIR\libstdc++-6.dll"
 Delete "$INSTDIR\libwinpthread-1.dll"
 Delete "$INSTDIR\libgcc_s_seh-1.dll"
 Delete "$INSTDIR\platforms\qwindows.dll"
 Delete "$INSTDIR\platforms\qoffscreen.dll"
 RMDir "$INSTDIR\platforms"
 RMDir /r "$INSTDIR\notices"
 Delete "$INSTDIR\Uninstall.exe"
 RMDir "$INSTDIR"
SectionEnd
