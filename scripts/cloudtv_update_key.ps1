#requires -Version 7.2
<#
.SYNOPSIS
  Keep the CloudTV release index key under Windows CurrentUser DPAPI.
  Initialize creates the first key only. Inspect checks the local copy.
  InstallGitHubSecret requires -Repository owner/repo and explicit confirmation.
#>
[CmdletBinding(SupportsShouldProcess)]
param (
    [ValidateSet("Initialize", "Inspect", "InstallGitHubSecret")]
    [string] $Action = "Inspect",
    [string] $Repository
)
$ErrorActionPreference = "Stop"
if (-not $IsWindows) { throw "Use PowerShell 7 on the Windows release workstation." }
$directory = Join-Path ([Environment]::GetFolderPath("LocalApplicationData")) "CloudTV\Release"
$file = Join-Path $directory "index-v1.pkcs8.dpapi"
$public = Join-Path $PSScriptRoot "cloudtv-update-public.pem"
$scope = [System.Security.Cryptography.DataProtectionScope]::CurrentUser
$rsa = [System.Security.Cryptography.RSA]::Create()
$privateBytes = $null
try {
    if ($Action -eq "Initialize") {
        if ((Test-Path -LiteralPath $public) -or (Test-Path -LiteralPath $file)) {
            throw "Public or private key already exists. Initialization will never rotate a key."
        }
        if (-not $PSCmdlet.ShouldProcess($file, "Create first release-index key")) { return }
        $rsa.KeySize = 3072
        $privateBytes = $rsa.ExportPkcs8PrivateKey()
        $protectedBytes = [Security.Cryptography.ProtectedData]::Protect($privateBytes, $null, $scope)
        [IO.Directory]::CreateDirectory($directory) | Out-Null
        $stream = [IO.File]::Open($file, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write($protectedBytes) } finally { $stream.Dispose() }
        $stream = [IO.File]::Open($public, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try { $stream.Write([Text.Encoding]::ASCII.GetBytes($rsa.ExportSubjectPublicKeyInfoPem().Replace("`r", "") + "`n")) }
        finally { $stream.Dispose() }
    } else {
        $privateBytes = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($file), $null, $scope)
        [int] $length = 0
        $rsa.ImportPkcs8PrivateKey($privateBytes, [ref] $length)
        if ($length -ne $privateBytes.Length -or $rsa.KeySize -ne 3072 -or
            $rsa.ExportSubjectPublicKeyInfoPem().Trim().Replace("`r", "") -cne [IO.File]::ReadAllText($public).Trim().Replace("`r", "")) {
            throw "Local release key does not match the public key."
        }
    }
    $fingerprint = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($rsa.ExportSubjectPublicKeyInfo()))
    Write-Output "Release index SPKI SHA-256 $fingerprint"
    Write-Output "Local key $file"
    if ($Action -eq "InstallGitHubSecret") {
        if ($Repository -cnotmatch '^[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}$') {
            throw "Specify -Repository owner/repo"
        }
        if (-not $PSCmdlet.ShouldProcess($Repository, "Set CLOUDTV_UPDATE_KEY_PKCS8 for environment cloudtv-release")) { return }
        if (-not $PSCmdlet.ShouldContinue("Write the signing key to environment cloudtv-release in $Repository?", "Confirm secret replacement")) { return }
        $gh = (Get-Command gh -CommandType Application -ErrorAction Stop).Source
        [Convert]::ToBase64String($privateBytes) | & $gh secret set CLOUDTV_UPDATE_KEY_PKCS8 --env cloudtv-release --repo $Repository
        if ($LASTEXITCODE -ne 0) { throw "GitHub secret installation failed." }
    }
} finally {
    if ($null -ne $privateBytes) { [Array]::Clear($privateBytes, 0, $privateBytes.Length) }
    $rsa.Dispose()
}
