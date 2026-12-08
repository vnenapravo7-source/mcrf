@echo off
setlocal
python -B "%~dp0storage_guard.py"
if errorlevel 1 exit /b %errorlevel%
if not defined GRADLE_USER_HOME set "GRADLE_USER_HOME=D:\MCRF\Projects\MCRF\work\toolchains\gradle-home"
if not defined GRADLE_RO_DEP_CACHE if exist "%USERPROFILE%\.gradle\caches\modules-2" set "GRADLE_RO_DEP_CACHE=%USERPROFILE%\.gradle\caches"
set "CARGO_INCREMENTAL=0"
set "TEMP=D:\MCRF\Temp\Android-build"
set "TMP=%TEMP%"
if not exist "%TEMP%" mkdir "%TEMP%"
if not exist "%TEMP%" exit /b 1
if defined JAVA_HOME (
  "%JAVA_HOME%\bin\java.exe" -classpath "%~dp0gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
) else (
  java -classpath "%~dp0gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain %*
)
exit /b %errorlevel%
