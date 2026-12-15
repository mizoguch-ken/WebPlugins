param(
    [Parameter(Mandatory=$true)][string]$RequestPath,
    [Parameter(Mandatory=$true)][string]$ResponsePath
)

$ErrorActionPreference = 'Stop'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Write-JsonResponse([hashtable]$payload) {
    $json = $payload | ConvertTo-Json -Depth 16 -Compress
    [System.IO.File]::WriteAllText($ResponsePath, $json, $utf8NoBom)
}

function Release-ComObject($obj) {
    if ($null -ne $obj) {
        try {
            if ([System.Runtime.InteropServices.Marshal]::IsComObject($obj)) {
                [void][System.Runtime.InteropServices.Marshal]::FinalReleaseComObject($obj)
            }
        } catch {
        }
    }
}

function Test-ProgId([string]$progId) {
    try {
        return $null -ne [Type]::GetTypeFromProgID($progId)
    } catch {
        return $false
    }
}

function Get-AutomationSecurityCode([string]$mode) {
    switch ($mode) {
        'byUi' { return 2 }
        'forceDisable' { return 3 }
        default { return 1 }
    }
}

function Convert-ArgValue($val) {
    if ($null -eq $val) { return [Type]::Missing }
    if ($val -is [System.Management.Automation.PSCustomObject] -or $val -is [hashtable] -or $val -is [System.Collections.IList]) {
        return ($val | ConvertTo-Json -Depth 10 -Compress)
    }
    return $val
}

$app = $null
$doc = $null
$docs = $null
$vbProj = $null
$vbComps = $null
$comp = $null
$targetSheet = $null
$previousPrinter = $null

try {
    $reqText = [System.IO.File]::ReadAllText($RequestPath, $utf8NoBom)
    $req = $reqText | ConvertFrom-Json
    $action = [string]$req.action

    if ($action -eq 'detect') {
        Write-JsonResponse @{
            ok = $true
            excel = (Test-ProgId 'Excel.Application')
            word = (Test-ProgId 'Word.Application')
            pptx = (Test-ProgId 'PowerPoint.Application')
        }
        exit 0
    }

    $appKind = [string]$req.app
    $filePath = [string]$req.filePath
    $visible = ($null -ne $req.visible) -and [bool]$req.visible
    $readOnly = ($null -ne $req.readOnly) -and [bool]$req.readOnly
    $secCode = Get-AutomationSecurityCode ([string]$req.automationSecurity)
    $enableEvents = ($null -ne $req.enableEvents) -and [bool]$req.enableEvents

    switch ($appKind) {
        'excel' {
            if (-not (Test-ProgId 'Excel.Application')) {
                Write-JsonResponse @{ ok = $false; errorCode = 'COM_UNAVAILABLE'; error = 'Excel.Application is not registered' }
                exit 0
            }
            $app = New-Object -ComObject Excel.Application
            $app.Visible = $visible
            $app.DisplayAlerts = $false
            $app.ScreenUpdating = $false
            $app.EnableEvents = $enableEvents
            try { $app.AutomationSecurity = $secCode } catch {}
            $docs = $app.Workbooks
            $doc = $docs.Open($filePath, 0, $readOnly)
        }
        'word' {
            if (-not (Test-ProgId 'Word.Application')) {
                Write-JsonResponse @{ ok = $false; errorCode = 'COM_UNAVAILABLE'; error = 'Word.Application is not registered' }
                exit 0
            }
            $app = New-Object -ComObject Word.Application
            $app.Visible = $visible
            $app.DisplayAlerts = 0
            try { $app.AutomationSecurity = $secCode } catch {}
            $docs = $app.Documents
            $doc = $docs.Open($filePath, $false, $readOnly)
        }
        'pptx' {
            if (-not (Test-ProgId 'PowerPoint.Application')) {
                Write-JsonResponse @{ ok = $false; errorCode = 'COM_UNAVAILABLE'; error = 'PowerPoint.Application is not registered' }
                exit 0
            }
            $app = New-Object -ComObject PowerPoint.Application
            $app.DisplayAlerts = 1
            try { $app.AutomationSecurity = $secCode } catch {}
            $docs = $app.Presentations
            $withWindow = if ($visible) { -1 } else { 0 }
            $roFlag = if ($readOnly) { -1 } else { 0 }
            $doc = $docs.Open($filePath, $roFlag, 0, $withWindow)
        }
        default {
            throw "Unsupported Office application kind: $appKind"
        }
    }

    if ($action -eq 'run') {
        $macroName = [string]$req.macroName
        $argList = New-Object System.Collections.ArrayList
        [void]$argList.Add($macroName)
        if ($null -ne $req.args) {
            foreach ($a in $req.args) {
                [void]$argList.Add((Convert-ArgValue $a))
            }
        }
        $invokeArgs = [object[]]$argList.ToArray()
        $macroResult = $app.GetType().InvokeMember(
            'Run',
            [System.Reflection.BindingFlags]::InvokeMethod,
            $null,
            $app,
            $invokeArgs
        )

        $save = ($null -ne $req.save) -and [bool]$req.save
        $saveAsPath = if ($null -ne $req.saveAs) { [string]$req.saveAs } else { '' }
        if ($saveAsPath.Length -gt 0) {
            $saveFormat = if ($null -ne $req.saveFormat) { [int]$req.saveFormat } else { -1 }
            if ($appKind -eq 'excel') {
                if ($saveFormat -gt 0) { $doc.SaveAs($saveAsPath, $saveFormat) } else { $doc.SaveAs($saveAsPath) }
            } elseif ($appKind -eq 'word') {
                if ($saveFormat -ge 0) { $doc.SaveAs2($saveAsPath, $saveFormat) } else { $doc.SaveAs2($saveAsPath) }
            } elseif ($appKind -eq 'pptx') {
                if ($saveFormat -ge 0) { $doc.SaveAs($saveAsPath, $saveFormat) } else { $doc.SaveAs($saveAsPath) }
            }
        } elseif ($save -and (-not $readOnly)) {
            $doc.Save()
        }

        $exportPdfPath = if ($null -ne $req.exportPdfPath) { [string]$req.exportPdfPath } else { '' }
        if ($exportPdfPath.Length -gt 0) {
            if ($appKind -eq 'excel') {
                $doc.ExportAsFixedFormat(0, $exportPdfPath)
            } elseif ($appKind -eq 'word') {
                $doc.ExportAsFixedFormat($exportPdfPath, 17)
            } elseif ($appKind -eq 'pptx') {
                $doc.SaveAs($exportPdfPath, 32)
            }
        }

        Write-JsonResponse @{
            ok = $true
            macroResult = $macroResult
            saved = ($save -or ($saveAsPath.Length -gt 0))
            exportedPdf = ($exportPdfPath.Length -gt 0)
        }
        exit 0
    }

    if ($action -eq 'injectModule') {
        try {
            $vbProj = $doc.VBProject
            $vbComps = $vbProj.VBComponents
        } catch {
            Write-JsonResponse @{ ok = $false; errorCode = 'VBPROJECT_ACCESS_DENIED'; error = $_.Exception.Message }
            exit 0
        }
        $moduleName = [string]$req.moduleName
        $code = [string]$req.code
        try {
            $comp = $vbComps.Item($moduleName)
        } catch {
            $comp = $null
        }
        if ($null -eq $comp) {
            $comp = $vbComps.Add(1)
            $comp.Name = $moduleName
        }
        $cm = $comp.CodeModule
        if ($cm.CountOfLines -gt 0) {
            $cm.DeleteLines(1, $cm.CountOfLines)
        }
        if ($code.Length -gt 0) {
            $cm.AddFromString($code)
        }
        $targetPath = if (($null -ne $req.outputPath) -and ([string]$req.outputPath).Length -gt 0) { [string]$req.outputPath } else { $filePath }
        $macroFormat = if ($appKind -eq 'excel') { 52 } elseif ($appKind -eq 'word') { 13 } else { 25 }
        if ($targetPath -ieq $filePath) {
            $ext = [System.IO.Path]::GetExtension($filePath).ToLowerInvariant()
            if ($ext -in @('.xlsm', '.docm', '.pptm', '.xls', '.doc', '.ppt')) {
                $doc.Save()
            } else {
                $doc.SaveAs($targetPath, $macroFormat)
            }
        } else {
            if ($appKind -eq 'word') { $doc.SaveAs2($targetPath, $macroFormat) } else { $doc.SaveAs($targetPath, $macroFormat) }
        }
        Write-JsonResponse @{ ok = $true; moduleName = $moduleName; lineCount = $cm.CountOfLines }
        exit 0
    }

    if ($action -eq 'removeModule') {
        try {
            $vbProj = $doc.VBProject
            $vbComps = $vbProj.VBComponents
        } catch {
            Write-JsonResponse @{ ok = $false; errorCode = 'VBPROJECT_ACCESS_DENIED'; error = $_.Exception.Message }
            exit 0
        }
        $moduleName = [string]$req.moduleName
        try {
            $comp = $vbComps.Item($moduleName)
        } catch {
            $comp = $null
        }
        if ($null -eq $comp) {
            Write-JsonResponse @{ ok = $false; errorCode = 'MODULE_NOT_FOUND'; error = "Module not found: $moduleName" }
            exit 0
        }
        $vbComps.Remove($comp)
        $targetPath = if (($null -ne $req.outputPath) -and ([string]$req.outputPath).Length -gt 0) { [string]$req.outputPath } else { $filePath }
        if ($targetPath -ieq $filePath) {
            $doc.Save()
        } else {
            $doc.SaveAs($targetPath)
        }
        Write-JsonResponse @{ ok = $true; removedModule = $moduleName }
        exit 0
    }

    if ($action -eq 'exportPdf') {
        $outPdf = [string]$req.outputPath
        $sheetName = if ($null -ne $req.sheet) { [string]$req.sheet } else { '' }
        if ($appKind -eq 'excel') {
            if ($sheetName.Length -gt 0) {
                $targetSheet = $doc.Worksheets.Item($sheetName)
                $targetSheet.ExportAsFixedFormat(0, $outPdf)
            } else {
                $doc.ExportAsFixedFormat(0, $outPdf)
            }
        } elseif ($appKind -eq 'word') {
            $doc.ExportAsFixedFormat($outPdf, 17)
        } elseif ($appKind -eq 'pptx') {
            $doc.SaveAs($outPdf, 32)
        }
        Write-JsonResponse @{ ok = $true; outputPath = $outPdf }
        exit 0
    }

    if ($action -eq 'convert') {
        $outPath = [string]$req.outputPath
        $formatCode = [int]$req.formatCode
        if (($appKind -eq 'excel') -and ($formatCode -eq 0)) {
            $doc.ExportAsFixedFormat(0, $outPath)
        } elseif ($appKind -eq 'word') {
            if ($formatCode -eq 17) {
                $doc.ExportAsFixedFormat($outPath, 17)
            } else {
                $doc.SaveAs2($outPath, $formatCode)
            }
        } else {
            $doc.SaveAs($outPath, $formatCode)
        }
        Write-JsonResponse @{ ok = $true; outputPath = $outPath }
        exit 0
    }

    if ($action -eq 'print') {
        $printerName = if ($null -ne $req.printerName) { [string]$req.printerName } else { '' }
        $copies = if ($null -ne $req.copies) { [Math]::Max(1, [int]$req.copies) } else { 1 }
        $fromPage = if ($null -ne $req.fromPage) { [int]$req.fromPage } else { 0 }
        $toPage = if ($null -ne $req.toPage) { [int]$req.toPage } else { 0 }
        $sheetName = if ($null -ne $req.sheet) { [string]$req.sheet } else { '' }

        if ($appKind -eq 'excel') {
            $fromObj = if ($fromPage -gt 0) { $fromPage } else { [Type]::Missing }
            $toObj = if ($toPage -gt 0) { $toPage } else { [Type]::Missing }
            $printerObj = if ($printerName.Length -gt 0) { $printerName } else { [Type]::Missing }
            if ($sheetName.Length -gt 0) {
                $targetSheet = $doc.Worksheets.Item($sheetName)
                $targetSheet.PrintOut($fromObj, $toObj, $copies, $false, $printerObj)
            } else {
                $doc.PrintOut($fromObj, $toObj, $copies, $false, $printerObj)
            }
        } elseif ($appKind -eq 'word') {
            if ($printerName.Length -gt 0) {
                $previousPrinter = $app.ActivePrinter
                $app.ActivePrinter = $printerName
            }
            if (($fromPage -gt 0) -and ($toPage -gt 0)) {
                $doc.PrintOut([ref]$false, [ref]$false, [ref]4, [ref]'', [ref][string]$fromPage, [ref][string]$toPage, [ref]0, [ref]$copies)
            } else {
                $doc.PrintOut([ref]$false, [ref]$false, [ref]0, [ref]'', [ref]'', [ref]'', [ref]0, [ref]$copies)
            }
        } elseif ($appKind -eq 'pptx') {
            $po = $doc.PrintOptions
            if ($printerName.Length -gt 0) { $po.ActivePrinter = $printerName }
            $po.NumberOfCopies = $copies
            $doc.PrintOut($fromPage, $toPage)
        }
        Write-JsonResponse @{ ok = $true; printed = $true; copies = $copies }
        exit 0
    }

    throw "Unknown action: $action"
} catch {
    $msg = if ($null -ne $_.Exception.InnerException) { $_.Exception.InnerException.Message } else { $_.Exception.Message }
    Write-JsonResponse @{ ok = $false; errorCode = 'COM_ERROR'; error = $msg }
} finally {
    if ($null -ne $previousPrinter -and $null -ne $app) {
        try { $app.ActivePrinter = $previousPrinter } catch {}
    }
    if ($null -ne $doc) {
        try {
            if ($appKind -eq 'excel' -or $appKind -eq 'word') {
                $doc.Close($false)
            } else {
                $doc.Close()
            }
        } catch {}
    }
    if ($null -ne $app) {
        try { $app.Quit() } catch {}
    }
    Release-ComObject $targetSheet
    Release-ComObject $comp
    Release-ComObject $vbComps
    Release-ComObject $vbProj
    Release-ComObject $doc
    Release-ComObject $docs
    Release-ComObject $app
    [GC]::Collect()
    [GC]::WaitForPendingFinalizers()
}
