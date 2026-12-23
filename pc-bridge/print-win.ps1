param(
  [Parameter(Mandatory = $true)][string]$FilePath,
  [Parameter(Mandatory = $true)][string]$PrinterName,
  [int]$Copies = 1,
  [int]$Grayscale = 0
)

$ErrorActionPreference = 'Stop'
$ext = [System.IO.Path]::GetExtension($FilePath).ToLowerInvariant()

if ($ext -in @('.jpg', '.jpeg', '.png', '.bmp')) {
  Add-Type -AssemblyName System.Drawing
  $img = [System.Drawing.Image]::FromFile($FilePath)
  try {
    $doc = New-Object System.Drawing.Printing.PrintDocument
    $doc.PrinterSettings.PrinterName = $PrinterName
    $doc.PrinterSettings.Copies = [int16]([Math]::Max(1, $Copies))
    if ($Grayscale -eq 1) {
      $doc.DefaultPageSettings.Color = $false
    }
    $doc.add_PrintPage({
      param($sender, $e)
      $bounds = $e.MarginBounds
      $ratio = [Math]::Min($bounds.Width / $img.Width, $bounds.Height / $img.Height)
      $w = [int]($img.Width * $ratio)
      $h = [int]($img.Height * $ratio)
      $x = $bounds.Left + [int](($bounds.Width - $w) / 2)
      $y = $bounds.Top + [int](($bounds.Height - $h) / 2)
      $e.Graphics.DrawImage($img, $x, $y, $w, $h)
      $e.HasMorePages = $false
    })
    $doc.Print()
    Write-Output "Image printed via PrintDocument ($PrinterName)"
  } finally {
    $img.Dispose()
  }
  exit 0
}

# PDF fallback via installed Windows PDF handler (SumatraPDF / Adobe / Shell PrintTo)
$sumatra = @(
  "$env:LOCALAPPDATA\SumatraPDF\SumatraPDF.exe",
  "$env:ProgramFiles\SumatraPDF\SumatraPDF.exe",
  "${env:ProgramFiles(x86)}\SumatraPDF\SumatraPDF.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if ($sumatra) {
  & $sumatra -print-to $PrinterName -silent $FilePath
  Write-Output "PDF printed via SumatraPDF ($PrinterName)"
  exit 0
}

1..([Math]::Max(1, $Copies)) | ForEach-Object {
  Start-Process -FilePath $FilePath -Verb PrintTo -ArgumentList "`"$PrinterName`"" -Wait
}
Write-Output "PDF spooled via Windows PrintTo ($PrinterName)"
