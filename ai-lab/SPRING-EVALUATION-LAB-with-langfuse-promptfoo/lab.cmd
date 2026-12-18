@echo off
setlocal
cd /d "%~dp0"
if not exist "target\spring-evaluation-lab-1.0.0-tools.jar" (
  echo Build first: .\mvnw.cmd verify
  exit /b 2
)
java -Xms16m -Xmx128m -XX:+UseSerialGC -jar "target\spring-evaluation-lab-1.0.0-tools.jar" %*
exit /b %errorlevel%
