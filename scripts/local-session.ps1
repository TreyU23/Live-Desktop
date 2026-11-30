function Get-LiveDesktopMappingName {
    'Local\LiveDesktop.Window.' + [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
}

function Get-LiveDesktopProof {
    $mapping = [IO.MemoryMappedFiles.MemoryMappedFile]::OpenExisting(
        (Get-LiveDesktopMappingName), [IO.MemoryMappedFiles.MemoryMappedFileRights]::Read)
    try {
        $view = $mapping.CreateViewAccessor(0, 64, [IO.MemoryMappedFiles.MemoryMappedFileAccess]::Read)
        try {
            $bytes = New-Object byte[] 64
            if ($view.ReadArray(0, $bytes, 0, 64) -ne 64) { throw 'Incomplete local session.' }
            $value = [Text.Encoding]::ASCII.GetString($bytes)
            if ($value -cnotmatch '^[0-9a-f]{64}$') { throw 'Invalid local session.' }
            return $value
        } finally { $view.Dispose() }
    } finally { $mapping.Dispose() }
}

function New-LiveDesktopDevelopmentSession {
    $security = New-Object IO.MemoryMappedFiles.MemoryMappedFileSecurity
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $security.SetSecurityDescriptorSddlForm("D:P(A;;GA;;;$sid)")
    $mapping = [IO.MemoryMappedFiles.MemoryMappedFile]::CreateNew((Get-LiveDesktopMappingName), 64,
        [IO.MemoryMappedFiles.MemoryMappedFileAccess]::ReadWrite, 0, $security, 'None')
    try {
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        $bytes = New-Object byte[] 32
        try { $random.GetBytes($bytes) } finally { $random.Dispose() }
        $secret = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
        $view = $mapping.CreateViewAccessor()
        try { $view.WriteArray(0, [Text.Encoding]::ASCII.GetBytes($secret), 0, 64) }
        finally { $view.Dispose() }
        return $mapping
    } catch { $mapping.Dispose(); throw }
}
