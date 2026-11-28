param(
    [string]$PackageName = "com.cyb.localllm",
    [int]$IntervalMs = 800,
    [int]$MaxIterations = 0
)

$adb = "C:\Users\41420\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$remoteFile = "/sdcard/Android/data/$PackageName/files/gpu_telemetry.txt"

Write-Host "Streaming exact GPU memory (dumpsys gpu --gpumem) & GPU temp (gpu-ss-max) to $remoteFile ..."
Write-Host "Press Ctrl+C to stop."

$iter = 0
while ($true) {
    $iter++
    $ts = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $appPid = (& $adb shell "pidof $PackageName" 2>$null).Trim()
    $gpuMemMb = ""
    if (-not [string]::IsNullOrWhiteSpace($appPid)) {
        $firstPid = ($appPid -split '\s+')[0]
        $line = & $adb shell "dumpsys gpu --gpumem" 2>$null | Select-String -Pattern "Proc $firstPid total:\s+(\d+)"
        if ($line -and $line.Matches.Count -gt 0) {
            $bytes = [double]$line.Matches[0].Groups[1].Value
            $gpuMemMb = [math]::Round($bytes / 1MB, 1).ToString([System.Globalization.CultureInfo]::InvariantCulture)
        }
    }
    $gpuTempC = ""
    $tLine = & $adb shell "dumpsys thermalservice" 2>$null | Select-String -Pattern "mValue=([0-9.]+),.*mName=gpu-ss-max"
    if ($tLine -and $tLine.Matches.Count -gt 0) {
        $gpuTempC = $tLine.Matches[0].Groups[1].Value
    }

    $payload = "ts=$ts`ngpu_mem_mb=$gpuMemMb`ngpu_temp_c=$gpuTempC"
    & $adb shell "printf '$payload\n' > $remoteFile.tmp && mv $remoteFile.tmp $remoteFile" 2>$null

    if ($MaxIterations -gt 0 -and $iter -ge $MaxIterations) { break }
    Start-Sleep -Milliseconds $IntervalMs
}
