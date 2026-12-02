@echo off

setlocal enabledelayedexpansion
cd /d "%~dp0"
chcp 65001 >nul

call :load-env
set "ORIG_JAVA_HOME=%JAVA_HOME%"

set "MOD_VERSION=%MOD_VERSION%"
set "ONLY="

:parse_args
if "%~1"=="" goto :args_done
set "ARG=%~1"
  if /i "%ARG%"=="-v" goto :opt_version
  if /i "%ARG%"=="--version" goto :opt_version
  if /i "%ARG%"=="-h" goto :usage
  if /i "%ARG%"=="--help" goto :usage
  if "!ARG:~0,1!"=="-" (
    echo [ERROR] 未知选项: %~1
    goto :usage_error
  )
  if defined ONLY (
    echo [ERROR] 多余的位置参数: %~1
    goto :usage_error
  )
  set "ONLY=%~1"
  shift
  goto :parse_args

:opt_version
  if "%~2"=="" (
    echo [ERROR] %~1 需要版本号参数
    exit /b 1
  )
  set "MOD_VERSION=%~2"
  shift
  shift
  goto :parse_args

:args_done
set "MATCHED=0"
set "EXIT_CODE=0"

for /f "usebackq eol=# tokens=1-6 delims=|" %%a in ("%~dp0version-matrix.txt") do (
  call :build %%a %%b %%c %%d "%%e" %%f
  if errorlevel 1 (
    set "EXIT_CODE=!errorlevel!"
    goto :abort
  )
)
if not "%ONLY%"=="" if "!MATCHED!"=="0" (
  echo [ERROR] 未在 version-matrix.txt 中找到版本: %ONLY%
  exit /b 1
)
goto :eof

:usage
echo 用法:
echo   matrix-build.bat [选项] [MC_VERSION]
echo.
echo 选项:
echo   -v, --version ^<ver^>   覆盖 mod_version (-Pmod_version=^<ver^>)
echo   -h, --help            显示此帮助信息
exit /b 0

:usage_error
echo 用法: matrix-build.bat [-v^|--version ^<ver^>] [MC_VERSION] >&2
exit /b 1

:abort
exit /b !EXIT_CODE!

:build
  if not "%ONLY%"=="" if not "%ONLY%"=="%~1" goto :eof
  set "MATCHED=1"

  if "%~6"=="25" (
    call :resolve-jdk25
    if errorlevel 1 exit /b !errorlevel!
    set "JAVA_HOME=!JDK25!"
  ) else (
    if defined JDK21_HOME (set "JAVA_HOME=%JDK21_HOME%") else (set "JAVA_HOME=%ORIG_JAVA_HOME%")
  )

  if defined MOD_VERSION (
    echo === 构建 MixAuth !MOD_VERSION! for MC %~1 / NeoForge %~2 ===
  ) else (
    echo === 构建 MixAuth for MC %~1 / NeoForge %~2 ===
  )

  set "MC_BUILD_DIR=build\mc-%~1"
  set "MC_CACHE_DIR=.gradle\project-cache\mc-%~1"
  set "VERSION_PROP="
  if defined MOD_VERSION set "VERSION_PROP=-Pmod_version=%MOD_VERSION%"

  call gradlew.bat assemble --no-configuration-cache ^
    --project-cache-dir "%MC_CACHE_DIR%" ^
    -PversionedBuildDir=true ^
    -Pminecraft_version=%~1 ^
    -Pneo_version=%~2 ^
    -Pparchment_minecraft_version=%~3 ^
    -Pparchment_mappings_version=%~4 ^
    -Pminecraft_version_range="%~5" ^
    %VERSION_PROP% ^
    %GRADLE_EXTRA_ARGS%

  if errorlevel 1 (
    set "BUILD_ERR=!errorlevel!"
    echo 构建 %~1 失败（退出码 !BUILD_ERR!），中止
    exit /b !BUILD_ERR!
  )

  if not exist dist mkdir dist
  if exist "dist\mixauth-%~1-*.jar" del /q "dist\mixauth-%~1-*.jar"

  if defined MOD_VERSION (
    set "JAR=%MC_BUILD_DIR%\libs\mixauth-%~1-%MOD_VERSION%.jar"
    if not exist "!JAR!" (
      echo 构建 %~1 成功但未找到预期产物 !JAR!
      exit /b 1
    )
    copy /y "!JAR!" "dist\" >nul
    echo   ^-^> mixauth-%~1-%MOD_VERSION%.jar
  ) else (
    set "FOUND=0"
    for %%J in (%MC_BUILD_DIR%\libs\mixauth-%~1-*.jar) do (
      if exist "%%J" (
        copy /y "%%J" "dist\" >nul
        echo   ^-^> %%~nxJ
        set "FOUND=1"
      )
    )
    if "!FOUND!"=="0" (
      echo 构建 %~1 成功但未找到产物 %MC_BUILD_DIR%\libs\mixauth-%~1-*.jar
      exit /b 1
    )
  )

  echo === 完成 %~1，产物已归档到 dist\ ===
  goto :eof

:resolve-jdk25
  set "JDK25="
  if defined JDK25_HOME if exist "%JDK25_HOME%\bin\java.exe" set "JDK25=%JDK25_HOME%"
  if not defined JDK25 if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (
    findstr /c:"JAVA_VERSION=""25" "%JAVA_HOME%\release" >nul 2>nul && set "JDK25=%JAVA_HOME%"
  )
  if not defined JDK25 if defined ORIG_JAVA_HOME if exist "%ORIG_JAVA_HOME%\bin\java.exe" (
    findstr /c:"JAVA_VERSION=""25" "%ORIG_JAVA_HOME%\release" >nul 2>nul && set "JDK25=%ORIG_JAVA_HOME%"
  )
  if not defined JDK25 (
    for /d %%D in ("%ProgramFiles%\Java\jdk-25*" "%ProgramFiles%\Eclipse Adoptium\jdk-25*" "%ProgramFiles%\Microsoft\jdk-25*" "%LOCALAPPDATA%\Programs\Eclipse Adoptium\jdk-25*" "%LOCALAPPDATA%\Programs\Microsoft\jdk-25*") do (
      if not defined JDK25 if exist "%%~D\bin\java.exe" set "JDK25=%%~D"
    )
  )
  if not defined JDK25 (
    echo [ERROR] 未找到 JDK 25。请设置环境变量 JDK25_HOME 指向 JDK 25 安装目录后重试。
    exit /b 1
  )
  echo   使用 JDK 25: %JDK25%
  goto :eof

:load-env
  if not exist ".env" goto :eof
  for /f "usebackq eol=# tokens=1,* delims==" %%A in (".env") do (
    if not "%%A"=="" if not defined %%A set "%%A=%%~B"
  )
  goto :eof
