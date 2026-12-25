# Generates the PWA icons in public/icons (teal rounded square with a white "R").
# Run from the frontend folder: powershell -File scripts/make-icons.ps1
Add-Type -AssemblyName System.Drawing

function New-Icon([int]$size, [string]$path, [bool]$maskable) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::AntiAliasGridFit
    $g.Clear([System.Drawing.Color]::Transparent)
    $teal = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(15, 118, 110))

    if ($maskable) {
        # Full bleed: the OS applies its own mask, so keep the glyph inside the central 80% safe zone.
        $g.FillRectangle($teal, 0, 0, $size, $size)
        $fontSize = $size * 0.42
    } else {
        $r = [int]($size * 0.22)
        $p = New-Object System.Drawing.Drawing2D.GraphicsPath
        $p.AddArc(0, 0, 2 * $r, 2 * $r, 180, 90)
        $p.AddArc($size - 2 * $r, 0, 2 * $r, 2 * $r, 270, 90)
        $p.AddArc($size - 2 * $r, $size - 2 * $r, 2 * $r, 2 * $r, 0, 90)
        $p.AddArc(0, $size - 2 * $r, 2 * $r, 2 * $r, 90, 90)
        $p.CloseFigure()
        $g.FillPath($teal, $p)
        $fontSize = $size * 0.58
    }

    $font = New-Object System.Drawing.Font "Segoe UI", $fontSize, ([System.Drawing.FontStyle]::Bold), ([System.Drawing.GraphicsUnit]::Pixel)
    $fmt = New-Object System.Drawing.StringFormat
    $fmt.Alignment = [System.Drawing.StringAlignment]::Center
    $fmt.LineAlignment = [System.Drawing.StringAlignment]::Center
    $rect = New-Object System.Drawing.RectangleF 0, ($size * 0.02), $size, $size
    $g.DrawString("R", $font, [System.Drawing.Brushes]::White, $rect, $fmt)
    $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
}

$out = Join-Path $PSScriptRoot "..\public\icons"
New-Item -ItemType Directory -Force $out | Out-Null
New-Icon 192 (Join-Path $out "icon-192.png") $false
New-Icon 512 (Join-Path $out "icon-512.png") $false
New-Icon 512 (Join-Path $out "icon-maskable-512.png") $true
New-Icon 180 (Join-Path $PSScriptRoot "..\src\app\apple-icon.png") $true
Write-Output "Icons written to $out"
