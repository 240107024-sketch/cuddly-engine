@echo off
setlocal
cd /d "%~dp0"
if not exist build mkdir build
javac -d build src\Main.java src\Store.java src\Csv.java src\RangeIndex.java src\Json.java src\Benchmark.java
if errorlevel 1 exit /b 1
java -cp "build;lib/*" Main
