@echo off
setlocal
cd /d "%~dp0"
if not exist build\classes mkdir build\classes
if not exist build\test-classes mkdir build\test-classes
(for /r src\main\java %%F in (*.java) do @echo "%%F") > build\main-sources.txt
javac -encoding UTF-8 -d build\classes @build\main-sources.txt
if errorlevel 1 exit /b 1
(for /r src\test\java %%F in (*.java) do @echo "%%F") > build\test-sources.txt
javac -encoding UTF-8 -cp build\classes -d build\test-classes @build\test-sources.txt
if errorlevel 1 exit /b 1
java -cp "build\classes;build\test-classes" tests.Stage12SelfTest
if errorlevel 1 exit /b 1
java -cp "build\classes;build\test-classes" tests.Stage23SelfTest
exit /b %errorlevel%
