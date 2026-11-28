param(
    [Parameter(Mandatory = $true)]
    [string]$Jdk17
)
$ErrorActionPreference = 'Stop'
$keytool = Join-Path $Jdk17 'bin/keytool.exe'
$output = Join-Path $PSScriptRoot 'build/test-tls'
New-Item -ItemType Directory -Path $output -Force | Out-Null

function Run-Keytool([string[]]$Arguments) {
    & $keytool '-J-XX:-UsePerfData' @Arguments
    if ($LASTEXITCODE -ne 0) { throw "keytool failed with exit code $LASTEXITCODE" }
}

foreach ($name in 'server', 'other', 'wrong-name') {
    $store = Join-Path $output "$name.p12"
    if (-not (Test-Path -LiteralPath $store)) {
        $san = if ($name -eq 'wrong-name') { 'SAN=dns:localhost' } else { 'SAN=ip:127.0.0.1' }
        Run-Keytool @('-genkeypair', '-alias', $name, '-keyalg', 'EC', '-groupname', 'secp256r1',
            '-dname', 'CN=Mica loopback fixture', '-ext', $san, '-ext', 'EKU=serverAuth',
            '-validity', '365', '-storetype', 'PKCS12', '-keystore', $store, '-storepass', 'changeit')
    }
}
$trust = Join-Path $output 'trust.p12'
foreach ($name in 'server', 'wrong-name') {
    $certificate = Join-Path $output "$name.cer"
    $check = Start-Process -FilePath $keytool -WindowStyle Hidden -Wait -PassThru -ArgumentList ('-list -alias {0} -keystore "{1}" -storepass changeit' -f $name,$trust)
    if ($check.ExitCode -eq 0) { continue }
    Run-Keytool @('-exportcert', '-alias', $name, '-keystore', (Join-Path $output "$name.p12"),
        '-storepass', 'changeit', '-file', $certificate)
    Run-Keytool @('-importcert', '-noprompt', '-alias', $name, '-keystore', $trust,
        '-storetype', 'PKCS12', '-storepass', 'changeit', '-file', $certificate)
}
