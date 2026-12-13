# Windows PowerShell 5.1 exposes WinRT without installing Python bindings.
param([Parameter(Mandatory=$true)][string]$MediaType)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType=WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Foundation, ContentType=WindowsRuntime]
$null = [Windows.Storage.Streams.InMemoryRandomAccessStream, Windows.Foundation, ContentType=WindowsRuntime]
$null = [Windows.Data.Pdf.PdfDocument, Windows.Data.Pdf, ContentType=WindowsRuntime]
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
if (-not $engine) { exit 3 }
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation' + [char]96 + '1'
}

$asAction = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction'
}

function Wait-OcrOperation($Operation, [type]$Type) {
    $task = $asTask.MakeGenericMethod($Type).Invoke($null, @($Operation))
    $task.GetAwaiter().GetResult()
}

function Read-OcrImage($Stream) {
    $Stream.Seek(0)
    $decoder = Wait-OcrOperation ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($Stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    $limit = [Windows.Media.Ocr.OcrEngine]::MaxImageDimension
    if ($decoder.PixelWidth -gt $limit -or $decoder.PixelHeight -gt $limit -or
        [long]$decoder.PixelWidth * $decoder.PixelHeight -gt 24000000) { exit 2 }
    $bitmap = Wait-OcrOperation ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    try {
        $result = Wait-OcrOperation ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
        foreach ($line in $result.Lines) { [Console]::WriteLine($line.Text) }
    } finally {
        $bitmap.Dispose()
    }
}

$bytes = [IO.MemoryStream]::new()
[Console]::OpenStandardInput().CopyTo($bytes)
$stream = [IO.WindowsRuntimeStreamExtensions]::AsRandomAccessStream($bytes)
$stream.Seek(0)
try {
    if ($MediaType -eq 'application/pdf') {
        $pdf = Wait-OcrOperation ([Windows.Data.Pdf.PdfDocument]::LoadFromStreamAsync($stream)) ([Windows.Data.Pdf.PdfDocument])
        if ($pdf.PageCount -gt 12) { exit 2 }
        for ($i = 0; $i -lt $pdf.PageCount; $i++) {
            $page = $pdf.GetPage($i)
            $image = [Windows.Storage.Streams.InMemoryRandomAccessStream]::new()
            try {
                $options = [Windows.Data.Pdf.PdfPageRenderOptions]::new()
                $scale = [Math]::Min(2.0, 3000.0 / [Math]::Max($page.Size.Width, $page.Size.Height))
                $options.DestinationWidth = [uint32]($page.Size.Width * $scale)
                $options.DestinationHeight = [uint32]($page.Size.Height * $scale)
                $action = $page.RenderToStreamAsync($image, $options)
                $null = $asAction.Invoke($null, @($action)).GetAwaiter().GetResult()
                Read-OcrImage $image
            } finally {
                $page.Dispose()
                $image.Dispose()
            }
        }
    } else {
        Read-OcrImage $stream
    }
} catch [System.Reflection.TargetInvocationException], [System.Management.Automation.MethodInvocationException] {
    # Invalid or password-protected files cannot be read. Do not return partial text.
    exit 2
} finally {
    $stream.Dispose()
}
