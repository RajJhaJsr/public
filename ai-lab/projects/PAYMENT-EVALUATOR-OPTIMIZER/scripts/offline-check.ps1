$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
New-Item -ItemType Directory -Force 'target/offline-classes' | Out-Null
$files = @(Get-ChildItem 'src/main/java/com/example/paymentai/domain/*.java' | ForEach-Object FullName)
$files += 'src/main/java/com/example/paymentai/adapters/SyntheticPaymentBackend.java'
$files += 'src/main/java/com/example/paymentai/adapters/DemoModels.java'
$files += 'scripts/OfflineChecks.java'
& javac -d target/offline-classes $files
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& java -cp target/offline-classes OfflineChecks
exit $LASTEXITCODE
