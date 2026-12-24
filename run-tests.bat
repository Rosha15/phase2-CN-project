@echo off
setlocal EnableExtensions EnableDelayedExpansion
cd /d "%~dp0"
if exist build\classes rmdir /s /q build\classes
if exist build\test-classes rmdir /s /q build\test-classes
mkdir build\classes
mkdir build\test-classes
if not exist evidence mkdir evidence
(for /r src\main\java %%f in (*.java) do (
    set "source=%%f"
    echo "!source:\=/!"
)) > build\main-sources.txt
(for /r src\test\java %%f in (*.java) do (
    set "source=%%f"
    echo "!source:\=/!"
)) > build\test-sources.txt
java -version > test_results.txt 2>&1
if errorlevel 1 goto failed
echo Compiling main and test sources...
javac -encoding UTF-8 -d build/classes @build/main-sources.txt >> test_results.txt 2>&1
if errorlevel 1 goto failed
javac -encoding UTF-8 -cp build/classes -d build/test-classes @build/test-sources.txt >> test_results.txt 2>&1
if errorlevel 1 goto failed
for %%t in (demo.SmokeTest manual.GbnStandaloneTest manual.Level4EndToEndTest tests.Stage6SelfTest) do (
    echo Running %%t ...
    echo === %%t === >> test_results.txt
    java -cp "build/classes;build/test-classes" %%t >> test_results.txt 2>&1
    if errorlevel 1 goto failed
)
echo Running tests.FinalAcceptanceTest ...
echo === tests.FinalAcceptanceTest === >> test_results.txt
java -cp "build/classes;build/test-classes" tests.FinalAcceptanceTest evidence >> test_results.txt 2>&1
if errorlevel 1 goto failed
echo ALL TEST PROGRAMS PASSED >> test_results.txt
type test_results.txt
exit /b 0
:failed
type test_results.txt
echo TEST FAILED
exit /b 1
