# Genera un token criptográfico seguro de 48 bytes en Base64URL para NEXUS_IA_API_TOKEN.
# Nunca guardes este token en el repositorio ni en archivos de código fuente.
$bytes = New-Object byte[] 48
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$rng.Dispose()
$token = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
Write-Output $token
