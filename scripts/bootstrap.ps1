<#
.SYNOPSIS
  scenic-face-gate local bootstrap (Windows PowerShell 5.1 compatible, no external dependencies).

.DESCRIPTION
  Idempotently prepares everything needed to build and run the gate:
    1. JDK 21 (Microsoft OpenJDK 21.0.13.1)          -> .runtime\jdk
    2. YuNet face detection + SFace recognition ONNX  -> models\
    3. OFIQ 1.0.3 runtime files (extracted on demand) -> ofiq\

  Everything is written inside the project directory only. Downloads live in
  .runtime\downloads, TEMP/TMP point at .runtime\tmp. When the resources are already
  present the script skips them and exits quickly (a second run performs no downloads).

.PARAMETER JdkZip
  Path to an existing JDK zip to use instead of downloading one.
  e.g. D:\path\to\microsoft-jdk-21-windows-x64.zip

.PARAMETER OfiqZip
  Path to an existing OFIQ-PrecompiledBinaries.zip to use instead of downloading one.

.PARAMETER Force
  Ignore ready resources, re-download and reinstall them. With -JdkZip / -OfiqZip the
  given zip is re-extracted.

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -JdkZip D:\path\to\microsoft-jdk-21-windows-x64.zip
#>
[CmdletBinding()]
param(
    [string]$JdkZip = '',
    [string]$OfiqZip = '',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$JDK_URL = 'https://aka.ms/download-jdk/microsoft-jdk-21-windows-x64.zip'
$JDK_ZIP_NAME = 'microsoft-jdk-21-windows-x64.zip'
$OFIQ_URL = 'https://resources.eulisa.europa.eu/research/OFIQ-PrecompiledBinaries.zip'
$OFIQ_ZIP_NAME = 'OFIQ-PrecompiledBinaries.zip'

$script:RootDir = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$script:RuntimeDir = Join-Path $script:RootDir '.runtime'
$script:DownloadsDir = Join-Path $script:RuntimeDir 'downloads'
$script:TmpDir = Join-Path $script:RuntimeDir 'tmp'

Add-Type -AssemblyName System.IO.Compression.FileSystem

function Write-Step {
    param([string]$Message)
    Write-Host ("[bootstrap] " + $Message)
}

function Write-Problem {
    param([string]$Message)
    Write-Host ("[bootstrap] " + $Message) -ForegroundColor Red
}

function Ensure-Directory {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Container)) {
        New-Item -ItemType Directory -Path $Path -Force | Out-Null
    }
}

function Assert-InsideRuntime {
    param([string]$Path)
    $full = [System.IO.Path]::GetFullPath($Path)
    $prefix = $script:RuntimeDir.TrimEnd('\') + '\'
    if (-not $full.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to touch a path outside .runtime: $full"
    }
}

function Resolve-ExistingFile {
    param([string]$Path, [string]$ParamName)
    $candidate = $Path
    if (-not [System.IO.Path]::IsPathRooted($candidate)) {
        $candidate = Join-Path (Get-Location).Path $candidate
    }
    if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
        throw "$ParamName path does not exist: $Path"
    }
    return (Resolve-Path -LiteralPath $candidate).Path
}

function Test-ZipReadable {
    param([string]$Path)
    $archive = $null
    try {
        $archive = [System.IO.Compression.ZipFile]::OpenRead($Path)
        return ($archive.Entries.Count -gt 0)
    } catch {
        return $false
    } finally {
        if ($null -ne $archive) { $archive.Dispose() }
    }
}

function Get-Download {
    param([string]$Url, [string]$Destination, [string]$Label)

    Ensure-Directory $script:DownloadsDir
    $part = $Destination + '.part'
    if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }

    Write-Step "Downloading: $Label"
    Write-Step "  $Url"
    Write-Step "  -> $Destination"

    $ok = $false
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($null -ne $curl) {
        Write-Step 'Using curl.exe (large downloads can take a while)...'
        & $curl.Source -fL --retry 3 --retry-delay 5 --connect-timeout 60 -o $part $Url
        if ($LASTEXITCODE -eq 0 -and (Test-Path -LiteralPath $part) -and ((Get-Item -LiteralPath $part).Length -gt 0)) {
            $ok = $true
        } else {
            Write-Step "curl.exe failed (exit $LASTEXITCODE); retrying with Invoke-WebRequest..."
            if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        }
    } else {
        Write-Step 'curl.exe not found; falling back to Invoke-WebRequest...'
    }

    if (-not $ok) {
        try {
            Invoke-WebRequest -Uri $Url -OutFile $part -UseBasicParsing | Out-Null
        } catch {
            if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force -ErrorAction SilentlyContinue }
            throw "Download failed: $Url ($($_.Exception.Message))"
        }
        if (-not (Test-Path -LiteralPath $part) -or ((Get-Item -LiteralPath $part).Length -le 0)) {
            throw "Download produced an empty or missing file: $part"
        }
    }

    Move-Item -LiteralPath $part -Destination $Destination -Force
    $size = (Get-Item -LiteralPath $Destination).Length
    Write-Step ("Download complete: {0} ({1:N0} bytes)" -f $Destination, $size)
}

function Install-Jdk {
    param([string]$ZipPath)

    $jdkDir = Join-Path $script:RuntimeDir 'jdk'
    $stagingDir = Join-Path $script:RuntimeDir ('jdk-staging-' + $PID)
    Assert-InsideRuntime $jdkDir
    Assert-InsideRuntime $stagingDir
    if (Test-Path -LiteralPath $stagingDir) { Remove-Item -LiteralPath $stagingDir -Recurse -Force }
    Ensure-Directory $stagingDir

    $archive = $null
    try {
        try {
            $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
        } catch {
            throw "Cannot open JDK zip: $ZipPath ($($_.Exception.Message))"
        }

        $javaEntry = @($archive.Entries | Where-Object { $_.FullName -match '(?i)(^|[/\\])bin[/\\]java\.exe$' }) | Select-Object -First 1
        if ($null -eq $javaEntry) {
            throw "The JDK zip has no bin\java.exe entry: $ZipPath"
        }
        $javaEntryName = $javaEntry.FullName.Replace('\', '/')
        $match = [regex]::Match($javaEntryName, '(?i)/bin/java\.exe$')
        $prefix = ''
        if ($match.Success -and $match.Index -gt 0) {
            $prefix = $javaEntryName.Substring(0, $match.Index + 1)
        }

        $files = 0
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName.Replace('\', '/')
            if ($prefix.Length -gt 0) {
                if (-not $name.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) { continue }
                $relative = $name.Substring($prefix.Length)
            } else {
                $relative = $name
            }
            if ($relative.Length -eq 0) { continue }
            $target = Join-Path $stagingDir ($relative.Replace('/', '\'))
            if ($name.EndsWith('/')) {
                Ensure-Directory $target
            } else {
                Ensure-Directory ([System.IO.Path]::GetDirectoryName($target))
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target, $true)
                $files++
            }
        }

        if (-not (Test-Path -LiteralPath (Join-Path $stagingDir 'bin\java.exe') -PathType Leaf)) {
            throw 'The JDK zip did not contain bin\java.exe after extraction.'
        }
        if (-not (Test-Path -LiteralPath (Join-Path $stagingDir 'bin\javac.exe') -PathType Leaf)) {
            throw 'The JDK zip did not contain bin\javac.exe (a full JDK is required, not a JRE).'
        }

        if ($null -ne $archive) { $archive.Dispose(); $archive = $null }
        if (Test-Path -LiteralPath $jdkDir) { Remove-Item -LiteralPath $jdkDir -Recurse -Force }
        [System.IO.Directory]::Move($stagingDir, $jdkDir)
        Write-Step "JDK extracted: $jdkDir ($files files)"
    } finally {
        if ($null -ne $archive) { $archive.Dispose() }
        if (Test-Path -LiteralPath $stagingDir) {
            Remove-Item -LiteralPath $stagingDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}

function Expand-OfiqFromZip {
    param([string]$ZipPath)

    $ofiqRoot = Join-Path $script:RootDir 'ofiq'
    $prefixRoutes = @(
        @{ Prefix = 'OFIQ-Release/releases/win64/';     Destination = (Join-Path $ofiqRoot 'win64') },
        @{ Prefix = 'OFIQ-Release/source/data/models/'; Destination = (Join-Path $ofiqRoot 'data\models') },
        @{ Prefix = 'OFIQ-Release/source/data/tests/';  Destination = (Join-Path $ofiqRoot 'tests') }
    )
    $fileRoutes = @{
        'OFIQ-Release/source/data/ofiq_config.jaxn' = 'data\ofiq_config.jaxn'
        'OFIQ-Release/source/LICENSE.md'            = 'docs\LICENSE.md'
        'OFIQ-Release/source/CHANGELOG.md'          = 'docs\CHANGELOG.md'
        'OFIQ-Release/README.md'                    = 'docs\README.md'
    }

    $archive = $null
    try {
        try {
            $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
        } catch {
            throw "Cannot open OFIQ zip: $ZipPath ($($_.Exception.Message))"
        }

        $count = 0
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName.Replace('\', '/')
            if ($name.EndsWith('/')) { continue }
            $destination = $null
            foreach ($route in $prefixRoutes) {
                if ($name.StartsWith($route.Prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
                    $relative = $name.Substring($route.Prefix.Length)
                    if ($relative.Length -gt 0) {
                        $destination = Join-Path $route.Destination ($relative.Replace('/', '\'))
                    }
                    break
                }
            }
            if ($null -eq $destination) {
                $relativeFile = $fileRoutes[$name]
                if ($null -ne $relativeFile) { $destination = Join-Path $ofiqRoot $relativeFile }
            }
            if ($null -eq $destination) { continue }

            Ensure-Directory ([System.IO.Path]::GetDirectoryName($destination))
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destination, $true)
            $count++
        }
        return $count
    } finally {
        if ($null -ne $archive) { $archive.Dispose() }
    }
}

try {
    Write-Host ''
    Write-Step 'scenic-face-gate local bootstrap: JDK 21 + face models + OFIQ 1.0.3'
    Write-Step "Project root: $script:RootDir"

    Ensure-Directory $script:RuntimeDir
    Ensure-Directory $script:DownloadsDir
    Ensure-Directory $script:TmpDir
    $env:TEMP = $script:TmpDir
    $env:TMP = $script:TmpDir
    Write-Step "TEMP/TMP: $script:TmpDir"

    # ------------------------------------------------------------------ JDK 21
    $jdkDir = Join-Path $script:RuntimeDir 'jdk'
    $javaExe = Join-Path $jdkDir 'bin\java.exe'
    $javacExe = Join-Path $jdkDir 'bin\javac.exe'
    Write-Step '[1/3] JDK 21 (Microsoft OpenJDK 21.0.13.1)'

    $jdkReady = (Test-Path -LiteralPath $javaExe -PathType Leaf) -and (Test-Path -LiteralPath $javacExe -PathType Leaf)
    if ($jdkReady -and (-not $Force)) {
        Write-Step "JDK already ready, skipping: $jdkDir"
    } else {
        $zipPath = ''
        if ($JdkZip) {
            $zipPath = Resolve-ExistingFile $JdkZip '-JdkZip'
            Write-Step "Using local JDK zip: $zipPath"
        } else {
            $cachedJdkZip = Join-Path $script:DownloadsDir $JDK_ZIP_NAME
            $useCached = $false
            if ((-not $Force) -and (Test-Path -LiteralPath $cachedJdkZip -PathType Leaf) -and (Test-ZipReadable $cachedJdkZip)) {
                $useCached = $true
                Write-Step "Reusing downloaded JDK zip: $cachedJdkZip"
            }
            if (-not $useCached) {
                Get-Download -Url $JDK_URL -Destination $cachedJdkZip -Label 'Microsoft OpenJDK 21 zip (~202 MB)'
            }
            $zipPath = $cachedJdkZip
        }

        Write-Step "Extracting JDK to $jdkDir ..."
        Install-Jdk $zipPath
        if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) {
            throw "JDK java.exe is missing after extraction: $javaExe"
        }
        & $javaExe -version
        if ($LASTEXITCODE -ne 0) {
            throw "JDK self-check failed: $javaExe -version returned exit code $LASTEXITCODE"
        }
        Write-Step "JDK ready: $javaExe"
    }

    # ----------------------------------------------------------------- models
    $modelsDir = Join-Path $script:RootDir 'models'
    $modelSpecs = @(
        @{
            FileName = 'face_detection_yunet_2023mar.onnx'
            Size     = 232589
            Sha256   = '8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4'
            Url      = 'https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx'
        },
        @{
            FileName = 'face_recognition_sface_2021dec.onnx'
            Size     = 38696353
            Sha256   = '0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79'
            Url      = 'https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_recognition_sface/face_recognition_sface_2021dec.onnx'
        }
    )
    Write-Step '[2/3] Face models (YuNet detection + SFace recognition)'
    Ensure-Directory $modelsDir
    foreach ($spec in $modelSpecs) {
        $dest = Join-Path $modelsDir $spec.FileName
        $status = 'missing'
        if (Test-Path -LiteralPath $dest -PathType Leaf) {
            $len = (Get-Item -LiteralPath $dest).Length
            if ($len -eq $spec.Size) {
                $hash = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash.ToLowerInvariant()
                if ($hash -eq $spec.Sha256) { $status = 'ok' } else { $status = 'bad-hash' }
            } else {
                $status = 'bad-size'
            }
        }

        if (($status -eq 'ok') -and (-not $Force)) {
            Write-Step "Model already ready, skipping: $dest"
            continue
        }
        if ($status -eq 'bad-size' -or $status -eq 'bad-hash') {
            Write-Step "Existing model failed validation ($status), downloading again: $dest"
        } elseif ($status -eq 'ok') {
            Write-Step "Force enabled, downloading model again: $spec.FileName"
        } else {
            Write-Step "Model missing, downloading: $dest"
        }

        Get-Download -Url $spec.Url -Destination $dest -Label $spec.FileName

        $gotLen = (Get-Item -LiteralPath $dest).Length
        $gotHash = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($gotLen -ne $spec.Size -or $gotHash -ne $spec.Sha256) {
            throw "Model checksum mismatch after download: $dest (size=$gotLen, sha256=$gotHash)"
        }
        Write-Step "Model ready: $dest ($gotLen bytes)"
    }

    # ------------------------------------------------------------------ OFIQ
    $ofiqDir = Join-Path $script:RootDir 'ofiq'
    $ofiqExe = Join-Path $ofiqDir 'win64\OFIQSampleApp.exe'
    $ofiqConfig = Join-Path $ofiqDir 'data\ofiq_config.jaxn'
    $ofiqUqsModel = Join-Path $ofiqDir 'data\models\unified_quality_score\magface_iresnet50_norm.onnx'
    $ofiqRequired = @($ofiqExe, $ofiqConfig, $ofiqUqsModel)
    Write-Step '[3/3] OFIQ 1.0.3 precompiled runtime'

    $missing = @($ofiqRequired | Where-Object { -not (Test-Path -LiteralPath $_ -PathType Leaf) })
    if (($missing.Count -eq 0) -and (-not $Force)) {
        Write-Step "OFIQ already ready, skipping: $ofiqDir"
    } else {
        if ($missing.Count -gt 0) {
            Write-Step ("OFIQ is missing {0} required file(s):" -f $missing.Count)
            foreach ($m in $missing) { Write-Step "  $m" }
        } else {
            Write-Step 'Force enabled, re-extracting OFIQ runtime files...'
        }

        $zipPath = ''
        if ($OfiqZip) {
            $zipPath = Resolve-ExistingFile $OfiqZip '-OfiqZip'
            Write-Step "Using local OFIQ zip: $zipPath"
        } else {
            $cachedOfiqZip = Join-Path $script:DownloadsDir $OFIQ_ZIP_NAME
            $useCached = $false
            if ((-not $Force) -and (Test-Path -LiteralPath $cachedOfiqZip -PathType Leaf) -and (Test-ZipReadable $cachedOfiqZip)) {
                $useCached = $true
                Write-Step "Reusing downloaded OFIQ zip: $cachedOfiqZip"
            }
            if (-not $useCached) {
                Write-Step 'OFIQ package is about 1.05 GB; the download can take several minutes. Please wait...'
                Get-Download -Url $OFIQ_URL -Destination $cachedOfiqZip -Label 'OFIQ 1.0.3 precompiled package (~1.05 GB)'
            }
            $zipPath = $cachedOfiqZip
        }

        Write-Step 'Extracting only the needed OFIQ files from the zip (not the whole archive)...'
        $extractedCount = Expand-OfiqFromZip $zipPath
        Write-Step "Extracted $extractedCount file(s) into $ofiqDir"

        $missingAfter = @($ofiqRequired | Where-Object { -not (Test-Path -LiteralPath $_ -PathType Leaf) })
        if ($missingAfter.Count -gt 0) {
            throw ("OFIQ zip extraction did not produce the required files: " + ($missingAfter -join '; '))
        }
        Set-Content -LiteralPath (Join-Path $script:RuntimeDir 'ofiq-ready') -Encoding ASCII -Value ("OFIQ 1.0.3 ready at " + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))
        Write-Step "OFIQ ready: $ofiqDir"
    }

    Write-Host ''
    Write-Step 'All resources are ready. Next: start.cmd  or  scripts\build.cmd test'
    exit 0
}
catch {
    Write-Host ''
    Write-Problem ("FAILED: " + $_.Exception.Message)
    Write-Problem 'Bootstrap did not complete. Check network access and retry; if a local zip is corrupt use -Force.'
    exit 1
}