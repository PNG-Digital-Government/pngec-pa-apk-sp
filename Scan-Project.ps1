# Scan-Project.ps1
# This script scans the project folder to identify its type and configurations,
# then outputs a report for AI analysis to determine the next build/sign steps.

$reportFile = "project_scan_report.txt"
$report = [System.Collections.Generic.List[String]]::new()

function Add-ToReport($text) {
    $report.Add($text)
    Write-Host $text
}

Add-ToReport "=== PROJECT ENVIRONMENT SCAN REPORT ==="
Add-ToReport "Scan Date: $(Get-Date)"
Add-ToReport "Current Directory: $PSScriptRoot"
Add-ToReport "----------------------------------------"

# 1. Search for Build System Files
Add-ToReport "`n[1. BUILD FILES DETECTED]"
$buildFiles = @{
    "Gradle (Android/Kotlin/Java)" = @("build.gradle", "build.gradle.kts", "settings.gradle", "gradlew", "gradlew.bat")
    "NPM/Node.js (React Native/Cordova/Capacitor)" = @("package.json", "package-lock.json")
    "Flutter" = @("pubspec.yaml")
    "Xamarin/.NET MAUI" = @("*.sln", "*.csproj")
}

foreach ($platform in $buildFiles.Keys) {
    foreach ($file in $buildFiles[$platform]) {
        if (Test-Path (Join-Path $PSScriptRoot $file)) {
            Add-ToReport "-> Found $platform environment via indicator: $file"
        }
    }
}

# 2. Check for Specific Mobile Subfolders
Add-ToReport "`n[2. MOBILE PLATFORM SUBFOLDERS]"
$subFolders = @("android", "ios", "app", "src")
foreach ($folder in $subFolders) {
    if (Test-Path (Join-Path $PSScriptRoot $folder)) {
        Add-ToReport "-> Found directory: /$folder"
    }
}

# 3. Look for existing Signing Assets or Configurations
Add-ToReport "`n[3. KEYSTORE & SIGNING CONFIGS]"
$signingFiles = Get-ChildItem -Path $PSScriptRoot -Recurse -Include *.jks, *.keystore, *.p12, *keystore.properties, *local.properties -ErrorAction SilentlyContinue
if ($signingFiles) {
    foreach ($file in $signingFiles) {
        $relativePath = $file.FullName.Replace($PSScriptRoot, "")
        Add-ToReport "-> Potential signing asset found: $relativePath"
    }
} else {
    Add-ToReport "-> No .jks, .keystore, or property signing configuration files found in immediate scan."
}

# 4. Check for Android Command-Line tools in System PATH
Add-ToReport "`n[4. LOCAL SYSTEM TOOLCHECK (PATH)]"
$tools = @("gradle", "keytool", "apksigner", "zipalign", "adb", "flutter", "npm")
foreach ($tool in $tools) {
    $executable = Get-Command $tool -ErrorAction SilentlyContinue
    if ($executable) {
        Add-ToReport "-> Tool '$tool' is available at: $($executable.Source)"
    } else {
        Add-ToReport "-> Tool '$tool' NOT found in system PATH."
    }
}

# Save the report to file
$report | Out-File -FilePath (Join-Path $PSScriptRoot $reportFile) -Encoding utf8
Add-ToReport "`n========================================"
Add-ToReport "Scan complete! Report saved to: $reportFile"
Add-ToReport "Please upload or paste the contents of '$reportFile' in our chat."
