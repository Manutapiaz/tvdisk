# Generates the launcher icon (mipmap-*) and the Android TV / Fire TV banner (drawable-xhdpi).
# Usage: powershell -ExecutionPolicy Bypass -File tools\generate-icons.ps1
Add-Type -AssemblyName System.Drawing

$res = Join-Path $PSScriptRoot '..\app\src\main\res'
$blue = [System.Drawing.Color]::FromArgb(255, 43, 92, 230)
$violet = [System.Drawing.Color]::FromArgb(255, 122, 60, 224)
$white = [System.Drawing.Brushes]::White

function RoundRect([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
    $p = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d = 2 * $r
    $p.AddArc($x, $y, $d, $d, 180, 90)
    $p.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
    $p.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
    $p.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
    $p.CloseFigure()
    return $p
}

function New-Canvas([int]$w, [int]$h) {
    $bmp = New-Object System.Drawing.Bitmap($w, $h)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.TextRenderingHint = 'AntiAliasGridFit'
    $g.Clear([System.Drawing.Color]::Transparent)
    return @($bmp, $g)
}

function New-Gradient([float]$w, [float]$h) {
    return New-Object System.Drawing.Drawing2D.LinearGradientBrush(
        (New-Object System.Drawing.PointF(0, 0)), (New-Object System.Drawing.PointF($w, $h)), $blue, $violet)
}

# White USB stick with a play button, inside the square (ox, oy, s).
function Draw-UsbStick($g, [float]$ox, [float]$oy, [float]$s, $background) {
    $g.FillPath($white, (RoundRect ($ox + 0.30 * $s) ($oy + 0.32 * $s) (0.40 * $s) (0.54 * $s) (0.07 * $s)))
    $g.FillRectangle($white, $ox + 0.39 * $s, $oy + 0.14 * $s, 0.22 * $s, 0.20 * $s)
    $g.FillRectangle($background, $ox + 0.43 * $s, $oy + 0.19 * $s, 0.05 * $s, 0.05 * $s)
    $g.FillRectangle($background, $ox + 0.52 * $s, $oy + 0.19 * $s, 0.05 * $s, 0.05 * $s)
    $play = [System.Drawing.PointF[]]@(
        (New-Object System.Drawing.PointF(($ox + 0.44 * $s), ($oy + 0.46 * $s))),
        (New-Object System.Drawing.PointF(($ox + 0.44 * $s), ($oy + 0.74 * $s))),
        (New-Object System.Drawing.PointF(($ox + 0.62 * $s), ($oy + 0.60 * $s))))
    $g.FillPolygon((New-Object System.Drawing.SolidBrush($blue)), $play)
}

$sizes = @{ 'mdpi' = 48; 'hdpi' = 72; 'xhdpi' = 96; 'xxhdpi' = 144; 'xxxhdpi' = 192 }
foreach ($dpi in $sizes.Keys) {
    $s = $sizes[$dpi]
    $bmp, $g = New-Canvas $s $s
    $background = New-Gradient $s $s
    $g.FillPath($background, (RoundRect 0 0 $s $s (0.22 * $s)))
    Draw-UsbStick $g 0 0 $s $background
    $dir = Join-Path $res "mipmap-$dpi"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $bmp.Save((Join-Path $dir 'ic_launcher.png'), [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
}

# 320x180 dp banner at xhdpi density (640x360 px), the Fire TV's density.
$w = 640; $h = 360
$bmp, $g = New-Canvas $w $h
$background = New-Gradient $w $h
$g.FillRectangle($background, 0, 0, $w, $h)
Draw-UsbStick $g 30 60 240 $background
$titleFont = New-Object System.Drawing.Font('Segoe UI', 64, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$subFont = New-Object System.Drawing.Font('Segoe UI', 26, [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString('TVDisk', $titleFont, $white, 270, 112)
$dot = [char]0x00B7
$g.DrawString("NTFS $dot exFAT $dot FAT32", $subFont, (New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(220, 255, 255, 255))), 276, 196)
$dir = Join-Path $res 'drawable-xhdpi'
New-Item -ItemType Directory -Force $dir | Out-Null
$bmp.Save((Join-Path $dir 'banner.png'), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
