[CmdletBinding()]
param(
    [Parameter(Position = 0, ValueFromPipeline = $true)][string]$File,
    [int]$Lines
)

begin {
    $stdin = [System.Collections.Generic.List[string]]::new()
}

process {
    if ($MyInvocation.ExpectingInput) {
        $stdin.Add($File)
        return
    }
    $stream = $null
    try {
        $stream = [System.IO.File]::Open($File, 'Open', 'Read', 'ReadWrite')
        $pos = [Math]::Max(0, $stream.Length - 65536)
        $null = $stream.Seek($pos, 'Begin')
        $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8)
        $buf = $reader.ReadToEnd() -split "`r?`n"
        if ($pos -gt 0 -and $buf.Count -gt 1) { $buf = $buf[1..($buf.Count - 1)] }
        if ($PSBoundParameters.ContainsKey('Lines')) {
            $buf | Select-Object -Last $Lines
        } else {
            $buf | Select-Object -Last 10
            while ($true) {
                if ($null -ne ($line = $reader.ReadLine())) { $line }
                else { Start-Sleep -Milliseconds 200 }
            }
        }
    }
    catch [System.IO.FileNotFoundException] {
        Write-Warning "File not found: $($_.Exception.Message)"
    }
    catch [System.UnauthorizedAccessException] {
        Write-Warning "Access denied: $($_.Exception.Message)"
    }
    catch [System.IO.IOException] {
        Write-Warning "I/O error: $($_.Exception.Message)"
    }
    catch {
        Write-Error "Unexpected error: $($_.Exception.Message)"
    }
    finally {
        if ($null -ne $stream) {
            $stream.Dispose()
        }
    }
}

end {
    if ($stdin.Count) {
        if ($PSBoundParameters.ContainsKey('Lines')) {
            $stdin | Select-Object -Last $Lines
        } else {
            $stdin
        }
    }
}
