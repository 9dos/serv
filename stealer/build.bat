@echo off
setlocal
set "JDK=C:\Program Files\Java\jdk-21.0.12.1"
if not exist "%JDK%\bin\javac.exe" set "JDK=C:\Program Files\Java\jdk-21"
if not exist "%JDK%\bin\javac.exe" (
  where javac >nul 2>&1 || (echo javac not found ^- install JDK 17+ & exit /b 1)
  set "JDK="
)
if defined JDK set "PATH=%JDK%\bin;%PATH%"

if not "%VORTEX_WEBHOOK%"=="" (
  powershell -NoProfile -Command "$p='src\cheat\Config.java'; $c=Get-Content $p -Raw; $c=$c.Replace('___VORTEX_WEBHOOK___',$env:VORTEX_WEBHOOK.Trim()); Set-Content $p $c -NoNewline -Encoding UTF8"
)

if not exist build\classes mkdir build\classes
javac -encoding UTF-8 -d build\classes src\cheat\*.java || exit /b 1
jar --create --file build\VortexClient.jar --main-class cheat.ClientMain -C build\classes . || exit /b 1
echo Built: %CD%\build\VortexClient.jar
