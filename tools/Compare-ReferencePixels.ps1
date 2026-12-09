param(
    [Parameter(Mandatory = $true)]
    [string]$First,
    [Parameter(Mandatory = $true)]
    [string]$Second
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore
if (-not ('DroidtablePixelErrorV2' -as [type])) {
    Add-Type -TypeDefinition @'
public sealed class DroidtablePixelErrorV2
{
    public long Samples;
    public long Changed;
    public int Maximum;
    public long Above256;
    public long Above1024;
    public double AbsoluteSum;
    public double SquaredSum;
    public void Add(byte[] first, byte[] second, int length)
    {
        for (int i = 0; i < length; i += 2)
        {
            int a = first[i] | (first[i + 1] << 8);
            int b = second[i] | (second[i + 1] << 8);
            int difference = System.Math.Abs(a - b);
            Samples++;
            if (difference != 0) Changed++;
            Maximum = System.Math.Max(Maximum, difference);
            if (difference > 256) Above256++;
            if (difference > 1024) Above1024++;
            AbsoluteSum += difference;
            SquaredSum += (double)difference * difference;
        }
    }
}
'@
}
$streams = @()
try {
    $frames = @(foreach ($path in @($First, $Second)) {
        $stream = [IO.File]::OpenRead((Resolve-Path -LiteralPath $path).Path)
        $streams += $stream
        $decoder = [Windows.Media.Imaging.PngBitmapDecoder]::new(
            $stream, [Windows.Media.Imaging.BitmapCreateOptions]::PreservePixelFormat,
            [Windows.Media.Imaging.BitmapCacheOption]::OnDemand)
        $decoder.Frames[0]
    })
    # an 8-bit RGB PNG (the zoomed view) is compared at 16 bits: WPF scales 0..255 to 0..65535
    $frames = @(foreach ($frame in $frames) {
        if ($frame.Format.ToString() -eq 'Rgb48') { $frame }
        else { [Windows.Media.Imaging.FormatConvertedBitmap]::new($frame, [Windows.Media.PixelFormats]::Rgb48, $null, 0) }
    })
    if ($frames[0].PixelWidth -ne $frames[1].PixelWidth -or
        $frames[0].PixelHeight -ne $frames[1].PixelHeight -or
        $frames[0].Format.ToString() -ne 'Rgb48' -or $frames[1].Format.ToString() -ne 'Rgb48') {
        throw 'Comparison requires equally sized 16-bit RGB images'
    }
    $stride = $frames[0].PixelWidth * 6
    $a = New-Object byte[] ($stride * 64)
    $b = New-Object byte[] ($stride * 64)
    $metric = New-Object DroidtablePixelErrorV2
    for ($row = 0; $row -lt $frames[0].PixelHeight; $row += 64) {
        $rows = [Math]::Min(64, $frames[0].PixelHeight - $row)
        $rectangle = [Windows.Int32Rect]::new(0, $row, $frames[0].PixelWidth, $rows)
        $frames[0].CopyPixels($rectangle, $a, $stride, 0)
        $frames[1].CopyPixels($rectangle, $b, $stride, 0)
        $metric.Add($a, $b, $stride * $rows)
    }
    [ordered]@{
        sampleCount = $metric.Samples
        changedSamples = $metric.Changed
        maxAbsoluteError16Bit = $metric.Maximum
        meanAbsoluteError16Bit = $metric.AbsoluteSum / $metric.Samples
        rootMeanSquareError16Bit = [Math]::Sqrt($metric.SquaredSum / $metric.Samples)
        normalizedMaxAbsoluteError = $metric.Maximum / 65535.0
        # > 256 is more than one 8-bit output level; > 1024 more than four levels
        samplesAbove256 = $metric.Above256
        samplesAbove1024 = $metric.Above1024
    }
} finally {
    foreach ($stream in $streams) { $stream.Dispose() }
}
