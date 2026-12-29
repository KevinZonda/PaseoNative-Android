# Run from a trusted checkout. Only -Publish creates a GitHub Release.
[CmdletBinding(DefaultParameterSetName = "Sign")]
param(
    [Parameter(Mandatory, ParameterSetName = "Init")][switch]$InitMapping,
    [Parameter(Mandatory, ParameterSetName = "Archive")]
    [Parameter(Mandatory, ParameterSetName = "Sign")][string]$Tag,
    [Parameter(Mandatory, ParameterSetName = "Archive")][switch]$ArchiveOnly,
    [Parameter(ParameterSetName = "Sign")][switch]$Publish,
    [Parameter(ParameterSetName = "Sign")][string]$SigningFile = "$HOME/.android/paseo-native/signing.properties",
    [string]$DataDirectory = "$HOME/.android/paseo-native"
)
$ErrorActionPreference = "Stop"

function Invoke-PaseoTool {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

Push-Location (Join-Path $PSScriptRoot "..")
try {
    $repo = Invoke-PaseoTool gh @("repo", "view", "--json", "nameWithOwner", "--jq", ".nameWithOwner")
    $base = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($DataDirectory)
    if (($base + [IO.Path]::DirectorySeparatorChar).StartsWith(
        $PWD.Path + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Store private mapping keys and archives outside this repository"
    }
    $mapping = Join-Path $base "ci-mapping"
    $private = Join-Path $mapping "private.pem"
    $cert = Join-Path $mapping "recipient.pem"
    if ($InitMapping) {
        $names = Invoke-PaseoTool gh @("variable", "list", "--repo", $repo, "--json", "name", "--jq", ".[].name")
        if ($names -contains "MAPPING_CERT") { throw "MAPPING_CERT already exists on $repo. Keep the matching key." }
        if (!(Test-Path $private) -and !(Test-Path $cert)) {
            New-Item -ItemType Directory -Path $mapping -Force | Out-Null
            if ($env:OS -eq "Windows_NT") {
                $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
                Invoke-PaseoTool icacls @($mapping, "/inheritance:r", "/grant:r", ("*" + $sid + ":(OI)(CI)F"))
            } else {
                Invoke-PaseoTool chmod @("700", $mapping)
            }
            Invoke-PaseoTool openssl @("req", "-quiet", "-x509", "-newkey", "rsa:3072", "-nodes", "-days", "3650",
                "-subj", "/CN=Paseo R8 archive", "-keyout", $private, "-out", $cert)
        }
        if (!(Test-Path $private) -or !(Test-Path $cert)) { throw "Incomplete mapping key pair in $mapping" }
        # Only the public certificate goes to GitHub. This key never signs APKs.
        $pem = Get-Content -LiteralPath $cert -Raw
        if (!$pem.StartsWith("-----BEGIN CERTIFICATE-----") -or $pem.Contains("PRIVATE KEY")) {
            throw "Expected a public X.509 certificate"
        }
        Invoke-PaseoTool gh @("variable", "set", "MAPPING_CERT", "--repo", $repo, "--body", $pem)
        Write-Host "Back up the private mapping key pair from $mapping separately."
        return
    }

    if ($Tag -cnotmatch '^v[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9]+([.-][A-Za-z0-9]+)*)?$') {
        throw "Expected a tag like v0.42.0 or v0.42.0-beta.1"
    }
    $version = $Tag.Substring(1)
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) {
        $env:ANDROID_SDK_ROOT
    } else { Join-Path $env:LOCALAPPDATA "Android/Sdk" }
    $tools = Join-Path $sdk "build-tools/37.0.0"
    $signer = Join-Path $tools "lib/apksigner.jar"
    $archive = Join-Path $base "releases/$Tag"
    $dir = Join-Path $archive ([Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
    Invoke-PaseoTool python @("tools/release.py", "download", $Tag, $dir)
    $meta = Get-Content (Join-Path $dir "manifest.json") -Raw | ConvertFrom-Json
    $inputApk = Join-Path $dir "app-release-unsigned.apk"
    $name = "PaseoNative-$version.apk"
    $outputApk = Join-Path $dir $name
    $package = @(Invoke-PaseoTool (Join-Path $tools "aapt2") @("dump", "badging", $inputApk))[0]
    if ($package -notlike "package: name='com.kevinzonda.paseo' versionCode='$($meta.code)' versionName='$version'*") {
        throw "Unexpected package ID or Android version"
    }
    Invoke-PaseoTool (Join-Path $tools "zipalign") @("-c", "-P", "16", "4", $inputApk)
    Invoke-PaseoTool openssl @("cms", "-decrypt", "-binary", "-inform", "DER",
        "-in", (Join-Path $dir "mapping.txt.cms"), "-recip", $cert, "-inkey", $private,
        "-out", (Join-Path $dir "mapping.txt"))
    if ($ArchiveOnly) {
        Write-Host "Verified unsigned package and private R8 mapping saved to $dir"
        return
    }
    $config = (Resolve-Path -LiteralPath $SigningFile).Path
    Invoke-PaseoTool java @("tools/SignApk.java", $config, $signer, $inputApk, $outputApk)
    Invoke-PaseoTool java @("-jar", $signer, "verify", "--print-certs", $outputApk)
    $hash = (Get-FileHash $outputApk -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$outputApk.sha256", "$hash  $name" + [char]10, [Text.Encoding]::ASCII)
    Write-Host "Verified APK, SHA256 and private R8 mapping saved to $dir"

    if ($Publish) {
        $remote = Invoke-PaseoTool gh @("api", "repos/$repo/commits/$Tag", "--jq", ".sha")
        if ($meta.sha -ne $remote) { throw "Remote tag changed after download" }
        $params = @("release", "create", $Tag, "--repo", $repo, "--verify-tag", "--title", "Paseo Native $version",
            "--notes-file", (Join-Path $dir "notes.md"), $outputApk, "$outputApk.sha256")
        if ($version.Contains("-")) { $params += "--prerelease" }
        Invoke-PaseoTool gh $params
    }
} finally {
    Pop-Location
}
