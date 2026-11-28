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

foreach ($name in 'server', 'other') {
    $store = Join-Path $output "$name.p12"
    if (-not (Test-Path -LiteralPath $store)) {
        Run-Keytool @('-genkeypair', '-alias', $name, '-keyalg', 'EC', '-groupname', 'secp256r1',
            '-dname', 'CN=localhost', '-ext', 'SAN=dns:localhost', '-ext', 'EKU=serverAuth',
            '-validity', '365', '-storetype', 'PKCS12', '-keystore', $store, '-storepass', 'changeit')
    }
}
$trust = Join-Path $output 'trust.p12'
if (-not (Test-Path -LiteralPath $trust)) {
    $certificate = Join-Path $output 'server.cer'
    Run-Keytool @('-exportcert', '-alias', 'server', '-keystore', (Join-Path $output 'server.p12'),
        '-storepass', 'changeit', '-file', $certificate)
    Run-Keytool @('-importcert', '-noprompt', '-alias', 'server', '-keystore', $trust,
        '-storetype', 'PKCS12', '-storepass', 'changeit', '-file', $certificate)
}
