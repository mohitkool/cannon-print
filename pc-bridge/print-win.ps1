param(
    [Parameter(Mandatory = $true)][string]$FilePath,
    [Parameter(Mandatory = $true)][string]$PrinterName,
    [int]$Copies = 1,
    [switch]$Grayscale,
    [string]$PaperSize = 'A4'
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Runtime.WindowsRuntime

$ext = [System.IO.Path]::GetExtension($FilePath).ToLowerInvariant()

function Select-PaperSize($pd, [string]$target) {
    $map = @{
        'A4'     = @('A4')
        'Letter' = @('Letter')
        'Legal'  = @('Legal')
        '4x6'    = @('4x6', '4 x 6', '10x15', 'KG')
        '5x7'    = @('5x7', '5 x 7', '2L')
    }
    $keys = $map[$target]
    if (-not $keys) { return }
    foreach ($ps in $pd.PrinterSettings.PaperSizes) {
        foreach ($k in $keys) {
            if ($ps.PaperName -like "*$k*") {
                $pd.DefaultPageSettings.PaperSize = $ps
                return
            }
        }
    }
}

function Print-Images($images, [string]$printer, [int]$copies, [bool]$gray, [string]$paper) {
    $pd = New-Object System.Drawing.Printing.PrintDocument
    $pd.PrinterSettings.PrinterName = $printer
    $pd.PrinterSettings.Copies = [int16]([Math]::Max(1, [Math]::Min(99, $copies)))
    $pd.DefaultPageSettings.Color = (-not $gray)
    $pd.OriginAtMargins = $false
    Select-PaperSize $pd $paper

    $script:idx = 0
    $pd.add_PrintPage({
        param($sender, $ev)
        $img = $images[$script:idx]
        $bounds = $ev.MarginBounds
        if ($bounds.Width -le 0 -or $bounds.Height -le 0) {
            $bounds = $ev.PageBounds
        }
        $ratio = [Math]::Min($bounds.Width / $img.Width, $bounds.Height / $img.Height)
        $w = [int]($img.Width * $ratio)
        $h = [int]($img.Height * $ratio)
        $x = [int]($bounds.X + ($bounds.Width - $w) / 2)
        $y = [int]($bounds.Y + ($bounds.Height - $h) / 2)
        $ev.Graphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $ev.Graphics.DrawImage($img, $x, $y, $w, $h)
        $script:idx++
        $ev.HasMorePages = ($script:idx -lt $images.Count)
    })
    try {
        $pd.Print()
    } finally {
        $pd.Dispose()
    }
}

if ($ext -in @('.jpg', '.jpeg', '.png', '.bmp', '.gif', '.webp')) {
    $img = [System.Drawing.Image]::FromFile($FilePath)
    try {
        Print-Images @($img) $PrinterName $Copies $Grayscale.IsPresent $PaperSize
    } finally {
        $img.Dispose()
    }
    exit 0
}

if ($ext -eq '.pdf') {
    # Silent WinRT PDF rasterization -> PrintDocument (never launches PDF viewer window)
    [Windows.Data.Pdf.PdfDocument, Windows.Data.Pdf, ContentType = WindowsRuntime] | Out-Null
    [Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime] | Out-Null
    [Windows.Storage.Streams.InMemoryRandomAccessStream, Windows.Storage.Streams, ContentType = WindowsRuntime] | Out-Null

    $asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
    })[0]
    $asTaskAction = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction'
    })[0]

    function Await-Op($op, [type]$resultType) {
        $m = $asTaskGeneric.MakeGenericMethod($resultType)
        $t = $m.Invoke($null, @($op))
        $t.Wait()
        return $t.Result
    }
    function Await-Act($act) {
        $t = $asTaskAction.Invoke($null, @($act))
        $t.Wait()
    }

    $sf = Await-Op ([Windows.Storage.StorageFile]::GetFileFromPathAsync($FilePath)) ([Windows.Storage.StorageFile])
    $pdf = Await-Op ([Windows.Data.Pdf.PdfDocument]::LoadFromFileAsync($sf)) ([Windows.Data.Pdf.PdfDocument])
    $bitmaps = New-Object System.Collections.Generic.List[System.Drawing.Image]
    try {
        for ($p = 0; $p -lt $pdf.PageCount; $p++) {
            $page = $pdf.GetPage([uint32]$p)
            $ras = New-Object Windows.Storage.Streams.InMemoryRandomAccessStream
            $opts = New-Object Windows.Data.Pdf.PdfPageRenderOptions
            # 200 DPI target width (~1654px on A4) for crisp, fast silent printing
            $opts.DestinationWidth = [uint32]([Math]::Max(1200, [Math]::Round($page.Size.Width * (200.0 / 96.0))))
            Await-Act ($page.RenderToStreamAsync($ras, $opts))
            $netStream = [System.IO.WindowsRuntimeStreamExtensions]::AsStreamForRead($ras)
            $bmp = [System.Drawing.Image]::FromStream($netStream)
            $bitmaps.Add($bmp)
            $page.Dispose()
        }
        if ($bitmaps.Count -gt 0) {
            Print-Images $bitmaps $PrinterName $Copies $Grayscale.IsPresent $PaperSize
        }
    } finally {
        foreach ($b in $bitmaps) { $b.Dispose() }
        $pdf = $null
    }
    exit 0
}

throw "Unsupported file type: $ext"
