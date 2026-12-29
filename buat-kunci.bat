@echo off
title Buat kunci XC27
powershell -NoProfile -ExecutionPolicy Bypass -Command "iex ((Get-Content -Raw -LiteralPath '%~f0') -split ('#PS'+'#'),2)[1]"
pause
exit /b
#PS#
$ErrorActionPreference = 'Stop'
$dir = Join-Path ([Environment]::GetFolderPath('Desktop')) 'KUNCI-XC27-RAHASIA'
if (Test-Path (Join-Path $dir 'release.p12')) {
    Write-Host "Kunci sudah pernah dibuat di $dir. Tidak dibuat ulang, supaya pembaruan APK tetap cocok." -ForegroundColor Yellow
    explorer $dir
    return
}
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$bytes = New-Object byte[] 24
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$pass = -join ($bytes | ForEach-Object { $_.ToString('x2') })
$cert = New-SelfSignedCertificate -Subject 'CN=XC27' -KeyAlgorithm RSA -KeyLength 4096 -HashAlgorithm SHA256 -KeyExportPolicy Exportable -CertStoreLocation 'Cert:\CurrentUser\My' -NotAfter (Get-Date).AddYears(30) -Type Custom
$file = Join-Path $dir 'release.p12'
Export-PfxCertificate -Cert $cert -FilePath $file -Password (ConvertTo-SecureString $pass -AsPlainText -Force) | Out-Null
[IO.File]::WriteAllText((Join-Path $dir 'KEYSTORE_B64.txt'), [Convert]::ToBase64String([IO.File]::ReadAllBytes($file)))
[IO.File]::WriteAllText((Join-Path $dir 'STORE_PASSWORD.txt'), $pass)
Write-Host ''
Write-Host 'Kunci selesai dibuat di Desktop, folder KUNCI-XC27-RAHASIA.' -ForegroundColor Green
Write-Host 'Salin isi KEYSTORE_B64.txt dan STORE_PASSWORD.txt ke GitHub Secrets.'
Write-Host 'Simpan cadangan folder itu, dan jangan pernah mengunggahnya ke repositori.'
explorer $dir
