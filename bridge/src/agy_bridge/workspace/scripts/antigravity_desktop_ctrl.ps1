<#
.SYNOPSIS
Windows UI Automation controller for Desktop Antigravity 2.0 windows.

Actions:
  -Action check : Verify whether Desktop Antigravity is running, unlocked, and accessible via UIA.
  -Action send  : Switch to the target conversation (if needed), ensure no unsent draft exists,
                  paste UTF-8 text from -TextFile via clipboard (with backup/restore), and click Send.
  -Action stop  : Switch to the target conversation (if needed) and invoke the active Stop/Cancel button.

Outputs a single UTF-8 JSON line to stdout:
  { "ok": true|false, "code": "...", "message": "...", "details": { ... } }
#>
param(
  [ValidateSet('check', 'send', 'stop')][string]$Action = 'check',
  [string]$ConversationId = '',
  [string]$Title = '',
  [string]$TextFile = ''
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms

Add-Type @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

public static class AgyWin32 {
  public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr extra);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);
  [DllImport("user32.dll")] public static extern IntPtr GetThreadDesktop(uint dwThreadId);
  [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
  [DllImport("user32.dll", SetLastError=true)] public static extern bool GetUserObjectInformation(IntPtr hObj, int nIndex, byte[] pvInfo, int nLength, out int lpnLengthNeeded);
  [DllImport("user32.dll", SetLastError=true)] public static extern IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);
  [DllImport("user32.dll")] public static extern bool CloseDesktop(IntPtr hDesktop);

  public static string GetDesktopName(IntPtr hDesktop) {
    if (hDesktop == IntPtr.Zero) return "";
    int needed = 0;
    byte[] buf = new byte[256];
    if (!GetUserObjectInformation(hDesktop, 2, buf, buf.Length, out needed)) return "";
    return Encoding.ASCII.GetString(buf, 0, Math.Max(0, needed - 1)).TrimEnd('\0');
  }

  public static string CurrentThreadDesktopName() {
    return GetDesktopName(GetThreadDesktop(GetCurrentThreadId()));
  }

  public static bool IsWorkstationLocked() {
    IntPtr hDesk = OpenInputDesktop(0, false, 0x0001);
    if (hDesk == IntPtr.Zero) return true;
    try {
      string name = GetDesktopName(hDesk);
      if (string.Equals(name, "Winlogon", StringComparison.OrdinalIgnoreCase) ||
          string.Equals(name, "Screen-saver", StringComparison.OrdinalIgnoreCase)) {
        return true;
      }
      return false;
    } finally {
      CloseDesktop(hDesk);
    }
  }

  public static IntPtr FindWindowForPids(HashSet<int> pids) {
    IntPtr best = IntPtr.Zero;
    EnumWindows((h, l) => {
      uint pid;
      GetWindowThreadProcessId(h, out pid);
      if (!pids.Contains((int)pid)) return true;
      var cls = new StringBuilder(128);
      GetClassName(h, cls, cls.Capacity);
      string clsName = cls.ToString();
      if (clsName == "Chrome_WidgetWin_1") {
        if (IsWindowVisible(h) || best == IntPtr.Zero) {
          best = h;
          if (IsWindowVisible(h)) return false;
        }
      }
      return true;
    }, IntPtr.Zero);
    return best;
  }
}
'@

$script:previousHwnd = [IntPtr]::Zero
$script:targetHwnd = [IntPtr]::Zero
$script:wasMinimized = $false
$script:sidebarShown = $null
$script:clock = [Diagnostics.Stopwatch]::StartNew()

function Set-Sidebar($toggle, $show) {
  try { $toggle.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); return $true } catch {}
  try { $pattern = $toggle.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern) } catch { return $false }
  try {
    if ($show) { $pattern.Expand() } else { $pattern.Collapse() }
    return $true
  } catch { return $false }
}

function Nudge-Tree($element) {
  if (-not $element) { return }
  try { $element.GetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern).ScrollIntoView() } catch {}
}

function Out-JsonResult([bool]$ok, [string]$code, [string]$message, [hashtable]$details = @{}) {
  if ($script:sidebarShown) {
    try { Set-Sidebar $script:sidebarShown $false | Out-Null } catch {}
    $script:sidebarShown = $null
  }
  if ($script:previousHwnd -ne [IntPtr]::Zero -and $script:targetHwnd -ne [IntPtr]::Zero -and
      $script:previousHwnd -ne $script:targetHwnd -and
      [AgyWin32]::GetForegroundWindow() -eq $script:targetHwnd) {
    try {
      [AgyWin32]::keybd_event(0x87, 0, 0, [UIntPtr]::Zero)
      [AgyWin32]::SetForegroundWindow($script:previousHwnd) | Out-Null
      [AgyWin32]::keybd_event(0x87, 0, 2, [UIntPtr]::Zero)
    } catch {}
  }
  if ($script:wasMinimized -and $script:targetHwnd -ne [IntPtr]::Zero) {
    try {
      Start-Sleep -Milliseconds 250
      [AgyWin32]::ShowWindow($script:targetHwnd, 6) | Out-Null
    } catch {}
  }

  $details['elapsed_ms'] = $script:clock.ElapsedMilliseconds
  $payload = [ordered]@{
    ok      = $ok
    code    = $code
    message = $message
    details = $details
  }
  [Console]::Out.WriteLine(($payload | ConvertTo-Json -Compress -Depth 6))
  exit 0
}

trap {
  $errMsg = $_.Exception.Message
  Out-JsonResult $false 'DESKTOP_CONTROL_ERROR' "桌面端控制执行异常：$errMsg" @{ exception = $errMsg }
}

# 1. Check Windows workstation lock state
$mySessionId = (Get-Process -Id $PID).SessionId
$logonUi = @(Get-Process -Name LogonUI -ErrorAction SilentlyContinue | Where-Object { $_.SessionId -eq $mySessionId })
$isLocked = ($logonUi.Count -gt 0) -or [AgyWin32]::IsWorkstationLocked()
$desktopName = [AgyWin32]::CurrentThreadDesktopName()

$allProcs = @(Get-Process -Name Antigravity -ErrorAction SilentlyContinue)
$procCount = $allProcs.Count

if ($isLocked) {
  Out-JsonResult $false 'DESKTOP_LOCKED' '电脑当前处于锁屏状态，无法操控桌面端 Antigravity，请先解锁电脑。' @{
    running       = ($procCount -gt 0)
    process_count = $procCount
    locked        = $true
    desktop_name  = $desktopName
  }
}

# 2. Locate Antigravity desktop process & window handle
if ($procCount -eq 0) {
  Out-JsonResult $false 'DESKTOP_NOT_RUNNING' '未检测到运行中的桌面端 Antigravity，请先在电脑上打开 Antigravity 客户端。' @{
    running       = $false
    process_count = 0
    locked        = $false
    window_found  = $false
    desktop_name  = $desktopName
  }
}

$mainProc = $allProcs | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$hwnd = [IntPtr]::Zero
if ($mainProc) {
  $hwnd = $mainProc.MainWindowHandle
} else {
  $pidSet = New-Object 'System.Collections.Generic.HashSet[int]'
  foreach ($p in $allProcs) { [void]$pidSet.Add($p.Id) }
  $hwnd = [AgyWin32]::FindWindowForPids($pidSet)
}

if ($hwnd -eq [IntPtr]::Zero) {
  $isIsolatedDesktop = (-not [string]::IsNullOrWhiteSpace($desktopName)) -and ($desktopName -ne 'Default')
  $errText = if ($isIsolatedDesktop) {
    "Bridge 当前运行在隔离桌面（$desktopName）中，无法操控主桌面上的 Antigravity 窗口；请关闭当前沙箱进程，双击 bridge\start-bridge.bat 在普通 Windows 桌面启动。"
  } else {
    '检测到 Antigravity 进程但未找到可交互的桌面主窗口，请确保桌面端窗口未关闭且运行在当前用户桌面。'
  }
  Out-JsonResult $false 'DESKTOP_NOT_RUNNING' $errText @{
    running          = $true
    process_count    = $procCount
    locked           = $false
    window_found     = $false
    desktop_name     = $desktopName
    isolated_desktop = $isIsolatedDesktop
  }
}

$script:targetHwnd = $hwnd
$ae = [System.Windows.Automation.AutomationElement]
$scope = [System.Windows.Automation.TreeScope]::Descendants
$win = $ae::FromHandle($hwnd)

function Get-Rect($el) {
  if (-not $el) { return $null }
  try {
    $r = $el.Current.BoundingRectangle
    if ($null -eq $r -or [double]::IsInfinity($r.X) -or [double]::IsNaN($r.X) -or $r.Width -le 0 -or $r.Height -le 0) {
      return $null
    }
    return $r
  } catch {
    return $null
  }
}

function Is-NearComposer($element, $boxRect) {
  if ($null -eq $boxRect -or -not $element) { return $false }
  $r = Get-Rect $element
  if ($null -eq $r) { return $false }
  $vMin = $boxRect.Top - 60
  $vMax = $boxRect.Bottom + 160
  $hMin = $boxRect.Left - 80
  $hMax = $boxRect.Right + 260
  $cx = $r.Left + ($r.Width / 2.0)
  $cy = $r.Top + ($r.Height / 2.0)
  return ($cx -ge $hMin -and $cx -le $hMax -and $cy -ge $vMin -and $cy -le $vMax)
}

function Test-IsPlaceholderText([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $true }
  $t = $text.Trim()
  if ($t -match '^(?i)(message input|ask anything|message this chat|type a message|enter a message)$') { return $true }
  if ($t -match '^(?i)ask anything[,\s]+@\s*to mention[,\s]+/\s*for (actions|commands|workflows|tools)\b.*$') { return $true }
  if ($t -match '^(消息输入|訊息輸入|向此对话发送消息|向此對話發送訊息|输入任何问题|輸入任何問題)$') { return $true }
  if ($t -match '^(输入|輸入)任何(问题|問題)[，,]\s*(输入|輸入)?\s*@\s*(提及|提到).*$') { return $true }
  return $false
}

function Test-IsMessageBoxLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  return ($t -match '^(?i)(message input|ask anything\b|message this chat|chat input|消息输入|訊息輸入|输入任何问题|輸入任何問題|向此对话发送消息|向此對話發送訊息|输入消息|輸入訊息)')
}

function Test-IsSendButtonLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  if ($t -match '(?i)(feedback|cancel|queue|next message|report|bug|反馈|反饋|取消|排队|排隊|队列|佇列)') {
    return $false
  }
  return ($t -match '^(?i)(send(\s+message(\s+immediately)?|\s+prompt|\s+immediately)?|submit|发送(消息)?|發送(消息|訊息)?|立即发送(消息)?|立即發送(消息|訊息)?|提交)(\s*(\((cmd|ctrl|shift|alt)?\+?(enter|return)\)|(cmd|ctrl|shift|alt)?\+?(enter|return)))?$')
}

function Test-IsQuestionnaireCancelLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  return ($t -match '^(?i)(cancel questionnaire(\s+and\s+stop\s+the\s+agent)?|(取消问卷|取消問卷)(并停止智能体|並停止智能體)?)$')
}

function Test-IsGenerationStopLabel([string]$text, [bool]$nearComposer = $false) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  if ($t -match '(?i)(stop execution|stop task|stop voice|stop sidecar|stop subagent|stop automation|stop all|cancel all|cancel task|cancel step|cancel download|cancel sending|停止执行|停止執行|停止任务|停止任務|停止语音|停止語音|停止伴随|停止子智能体|停止自动化|停止全部|取消所有|取消任务|取消任務|取消步骤|取消下载|取消发送|取消發送)') {
    return $false
  }
  if ($t -match '^(?i)((stop|cancel)\s+(generation|response|generating|agent|turn)(\s*\((ctrl|cmd)\+\w\))?|(stop|cancel)\s*\((ctrl|cmd)\+\w\)|取消生成|停止生成|停止响应|停止回應|停止回答|停止输出|停止輸出|(取消|停止)\s*\((ctrl|cmd)\+\w\))$') {
    return $true
  }
  if ($nearComposer -and ($t -match '^(?i)(stop|cancel|停止|取消)$')) {
    return $true
  }
  return $false
}

function Test-IsTaskStopLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  return ($t -match '^(?i)(stop task|停止任务|停止任務)$')
}

function Test-IsToggleSidebarLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  return ($t -match '^(?i)(toggle sidebar|切换侧边栏|切換側邊欄)')
}

function Test-IsSeeAllLabel([string]$text) {
  if ([string]::IsNullOrWhiteSpace($text)) { return $false }
  $t = $text.Trim()
  return ($t -match '^(?i)(see all\s*(\(\d+\)|\d+)|(查看全部|檢視全部)\s*(\(\d+\)|\d+\s*(项|項)?))$')
}

function Find-Named($type, $name) {
  $c1 = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, $type)
  $c2 = New-Object System.Windows.Automation.PropertyCondition($ae::NameProperty, $name)
  return $win.FindFirst($scope, (New-Object System.Windows.Automation.AndCondition($c1, $c2)))
}

function Shown-ConversationId {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Document)
  foreach ($d in $win.FindAll($scope, $c)) {
    try {
      $val = [string]$d.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value
      if ($val -match '/c/([0-9a-fA-F-]{36})(\?|$)') { return $Matches[1].ToLowerInvariant() }
    } catch {}
  }
  return ''
}

function Find-MessageBox {
  foreach ($exactName in @('Message input', '消息输入', '訊息輸入', 'Message this chat', '向此对话发送消息')) {
    $box = Find-Named ([System.Windows.Automation.ControlType]::ComboBox) $exactName
    if ($box) { return $box }
    $box = Find-Named ([System.Windows.Automation.ControlType]::Edit) $exactName
    if ($box) { return $box }
  }

  $cbCond = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::ComboBox)
  $edCond = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Edit)
  $orCond = New-Object System.Windows.Automation.OrCondition($cbCond, $edCond)

  $bestNamed = $null
  $bestNamedY = -1.0
  $bestFallback = $null
  $bestFallbackY = -1.0
  $winRect = Get-Rect $win

  foreach ($el in $win.FindAll($scope, $orCond)) {
    try {
      if (-not $el.Current.IsEnabled) { continue }
      $nm = [string]$el.Current.Name
      $r = Get-Rect $el
      if (Test-IsMessageBoxLabel $nm) {
        $y = if ($r) { $r.Top } else { 0.0 }
        if ($null -eq $bestNamed -or $y -gt $bestNamedY) {
          $bestNamed = $el
          $bestNamedY = $y
        }
        continue
      }
      # Fallback: Antigravity Lexical composer is a contenteditable ComboBox supporting TextPattern in lower half of window
      if ($el.Current.ControlType -eq [System.Windows.Automation.ControlType]::ComboBox -and -not $el.Current.IsOffscreen -and $r -and $r.Width -ge 120 -and $r.Height -ge 20) {
        if ($nm -match '(?i)(search|filter|model|permission|branch|workspace|搜索|筛选|模型|权限|分支)') { continue }
        $hasTextPat = $false
        try {
          $null = $el.GetCurrentPattern([System.Windows.Automation.TextPattern]::Pattern)
          $hasTextPat = $true
        } catch {}
        if ($hasTextPat) {
          $inLowerHalf = ($null -eq $winRect) -or ($r.Top -ge ($winRect.Top + $winRect.Height * 0.35))
          if ($inLowerHalf -and ($null -eq $bestFallback -or $r.Top -gt $bestFallbackY)) {
            $bestFallback = $el
            $bestFallbackY = $r.Top
          }
        }
      }
    } catch {}
  }

  if ($bestNamed) { return $bestNamed }
  return $bestFallback
}

function Get-BoxText($box) {
  if (-not $box) { return '' }
  $t = ''
  try {
    $t = [string]$box.GetCurrentPattern([System.Windows.Automation.TextPattern]::Pattern).DocumentRange.GetText(-1)
  } catch {
    try {
      $t = [string]$box.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value
    } catch { return '' }
  }
  $t = ($t -replace "`r", '').Trim()
  if (Test-IsPlaceholderText $t) { return '' }
  return $t
}

function Find-SendButton($box) {
  $boxRect = if ($box) { Get-Rect $box } else { $null }
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  $best = $null
  $bestScore = -100000.0

  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      $nm = [string]$b.Current.Name
      $aid = [string]$b.Current.AutomationId
      $help = [string]$b.Current.HelpText
      $isAidMatch = ($aid -match '(?i)(^|[-_])send[-_]?button$')
      $isNameMatch = (Test-IsSendButtonLabel $nm)
      $isHelpMatch = (Test-IsSendButtonLabel $help)
      if (-not ($isAidMatch -or $isNameMatch -or $isHelpMatch)) { continue }

      $score = 0.0
      $near = Is-NearComposer $b $boxRect
      if ($near) { $score += 1000.0 }
      if ($isAidMatch) { $score += 300.0 }
      if ($nm -match '(?i)^(send\s+message|发送消息|發送消息|發送訊息)') { $score += 200.0 }
      elseif ($nm -match '(?i)^(send|发送|發送|立即发送|立即發送)') { $score += 120.0 }
      elseif ($isNameMatch) { $score += 60.0 }
      if ($b.Current.IsEnabled) { $score += 50.0 }
      if (-not $b.Current.IsOffscreen) { $score += 20.0 }

      if ($null -ne $boxRect) {
        $r = Get-Rect $b
        if ($null -ne $r) {
          $dx = ($r.Left + $r.Width / 2.0) - $boxRect.Right
          $dy = ($r.Top + $r.Height / 2.0) - $boxRect.Bottom
          $dist = [Math]::Sqrt($dx * $dx + $dy * $dy)
          $score -= [Math]::Min(40.0, $dist / 50.0)
        }
      }

      if ($score -gt $bestScore) {
        $bestScore = $score
        $best = $b
      }
    } catch {}
  }
  return $best
}

function Find-QuestionnaireCancelButton {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      if ($b.Current.IsEnabled -and (Test-IsQuestionnaireCancelLabel ([string]$b.Current.Name))) {
        return $b
      }
    } catch {}
  }
  return $null
}

function Find-GenerationStopButtons($box = $null) {
  $boxRect = if ($box) { Get-Rect $box } else { $null }
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  $result = @()
  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      if (-not $b.Current.IsEnabled) { continue }
      $nm = [string]$b.Current.Name
      $aid = [string]$b.Current.AutomationId
      $near = Is-NearComposer $b $boxRect
      if (($aid -match '(?i)(^|[-_])stop[-_]?button$') -or
          (Test-IsQuestionnaireCancelLabel $nm) -or
          (Test-IsGenerationStopLabel $nm $near)) {
        $result += $b
      }
    } catch {}
  }
  return $result
}

function Find-TaskStopButtons {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  $result = @()
  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      if ($b.Current.IsEnabled -and (Test-IsTaskStopLabel ([string]$b.Current.Name))) {
        $result += $b
      }
    } catch {}
  }
  return $result
}

function Find-StopButtons($box = $null) {
  $gen = @(Find-GenerationStopButtons $box)
  if ($gen.Count -gt 0) { return $gen }
  return @(Find-TaskStopButtons)
}

function Get-ComposerButtonNames($box) {
  $boxRect = if ($box) { Get-Rect $box } else { $null }
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  $names = @()
  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      if ($null -ne $boxRect -and -not (Is-NearComposer $b $boxRect)) { continue }
      $nm = ([string]$b.Current.Name).Trim()
      $aid = ([string]$b.Current.AutomationId).Trim()
      $en = $b.Current.IsEnabled
      $label = if ($nm) { $nm } elseif ($aid) { "#$aid" } else { '(unnamed)' }
      $names += "${label}[en=$en]"
      if ($names.Count -ge 12) { break }
    } catch {}
  }
  return $names
}

# Action: check (strictly read-only!)
if ($Action -eq 'check') {
  $winTitle = [string]$win.Current.Name
  $activeCid = Shown-ConversationId
  $box = Find-MessageBox
  $sendBtn = Find-SendButton $box
  $stopBtns = @(Find-StopButtons $box)
  $hasDraft = $false
  if ($box) { $hasDraft = [bool](Get-BoxText $box) }
  Out-JsonResult $true 'OK' '桌面端 Antigravity 正常运行且可连接。' @{
    running                = $true
    process_count          = $procCount
    locked                 = $false
    window_found           = $true
    uia_accessible         = $true
    desktop_name           = $desktopName
    window_title           = $winTitle
    active_conversation_id = $activeCid
    has_message_box        = [bool]$box
    has_draft              = $hasDraft
    send_button_found      = [bool]$sendBtn
    send_button_name       = if ($sendBtn) { [string]$sendBtn.Current.Name } else { '' }
    send_enabled           = [bool]($sendBtn -and $sendBtn.Current.IsEnabled)
    has_stop_button        = ($stopBtns.Count -gt 0)
  }
}

$targetCid = $ConversationId.Trim().ToLowerInvariant()
$targetTitle = $Title.Trim()

function Is-TargetOpen {
  $shown = Shown-ConversationId
  if ($targetCid) {
    if ($shown) { return ($shown -eq $targetCid) }
  }
  if ($targetTitle) {
    $winName = [string]$win.Current.Name
    if ($winName -eq $targetTitle -or $winName.StartsWith("$targetTitle - ", [System.StringComparison]::OrdinalIgnoreCase)) {
      return $true
    }
  }
  return $false
}

function Find-ConversationLink {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Hyperlink)
  $titleMatch = $null
  foreach ($link in $win.FindAll($scope, $c)) {
    $val = ''
    try { $val = [string]$link.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value } catch {}
    if ($targetCid -and $val -match "/c/$([regex]::Escape($targetCid))(\?|$)") {
      return $link
    }
    if ($targetTitle -and -not $titleMatch) {
      $nm = ([string]$link.Current.Name).Trim()
      if ($nm -eq $targetTitle -and ($val -match '/c/' -or -not $val)) {
        $titleMatch = $link
      }
    }
  }
  return $titleMatch
}

function Any-ConversationLink {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Hyperlink)
  foreach ($l in $win.FindAll($scope, $c)) {
    try {
      $v = [string]$l.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value
      if ($v -match '/c/[0-9a-fA-F-]{36}$|/history$') { return $true }
    } catch {}
  }
  return $false
}

function Get-SeeAllButtons {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  return @($win.FindAll($scope, $c) | Where-Object { Test-IsSeeAllLabel ([string]$_.Current.Name) })
}

function Find-ToggleSidebarButton {
  $c = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button)
  foreach ($b in $win.FindAll($scope, $c)) {
    try {
      if (Test-IsToggleSidebarLabel ([string]$b.Current.Name)) { return $b }
    } catch {}
  }
  return $null
}

function Show-SidebarIfHidden {
  $toggle = Find-ToggleSidebarButton
  if ($toggle) { Nudge-Tree $toggle; Start-Sleep -Milliseconds 150 }
  if (Any-ConversationLink) { return }
  if (-not $toggle) { return }
  if (-not (Set-Sidebar $toggle $true)) { return }
  $script:sidebarShown = $toggle
  for ($i = 0; $i -lt 20 -and -not (Any-ConversationLink); $i++) {
    Start-Sleep -Milliseconds 150
    Nudge-Tree $toggle
  }
}

function Ensure-TargetConversationOpen([bool]$needFocus) {
  if ($script:previousHwnd -eq [IntPtr]::Zero) {
    $script:previousHwnd = [AgyWin32]::GetForegroundWindow()
  }

  # Already open -> no need to touch sidebar
  if (Is-TargetOpen) {
    if ([AgyWin32]::IsIconic($hwnd)) {
      $script:wasMinimized = $true
      $cmd = if ($needFocus) { 9 } else { 4 }
      [AgyWin32]::ShowWindow($hwnd, $cmd) | Out-Null
      Start-Sleep -Milliseconds 500
    }
    return $true
  }

  if (-not $targetCid -and -not $targetTitle) {
    return $true
  }

  $link = Find-ConversationLink
  if (-not $link) {
    Show-SidebarIfHidden
    $link = Find-ConversationLink
  }
  if (-not $link) {
    $more = @(Get-SeeAllButtons)
    foreach ($b in $more) {
      try { $b.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() } catch {}
    }
    if ($more.Count -gt 0) {
      Start-Sleep -Milliseconds 500
      $link = Find-ConversationLink
    }
  }
  if (-not $link) {
    $history = $null
    $hc = New-Object System.Windows.Automation.PropertyCondition($ae::ControlTypeProperty, [System.Windows.Automation.ControlType]::Hyperlink)
    foreach ($l in $win.FindAll($scope, $hc)) {
      try {
        if ([string]$l.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value -match '/history$') {
          $history = $l
          break
        }
      } catch {}
    }
    if ($history) {
      if ([AgyWin32]::IsIconic($hwnd)) {
        $script:wasMinimized = $true
        $cmd = if ($needFocus) { 9 } else { 4 }
        [AgyWin32]::ShowWindow($hwnd, $cmd) | Out-Null
        Start-Sleep -Milliseconds 600
      }
      try { $history.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() } catch {}
      for ($i = 0; $i -lt 15 -and -not $link; $i++) {
        Start-Sleep -Milliseconds 200
        $link = Find-ConversationLink
      }
    }
  }

  if (-not $link) {
    return $false
  }

  if ([AgyWin32]::IsIconic($hwnd)) {
    $script:wasMinimized = $true
    $cmd = if ($needFocus) { 9 } else { 4 }
    [AgyWin32]::ShowWindow($hwnd, $cmd) | Out-Null
    Start-Sleep -Milliseconds 600
  }

  $link.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
  for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Milliseconds 150
    Nudge-Tree $link
    if (Is-TargetOpen) {
      if (-not $needFocus) { return $true }
      if (Find-MessageBox) { return $true }
    }
  }
  return (Is-TargetOpen)
}

function Ensure-Foreground {
  for ($try = 0; $try -lt 3; $try++) {
    if ([AgyWin32]::GetForegroundWindow() -eq $hwnd -and -not [AgyWin32]::IsIconic($hwnd)) { return $true }
    if ([AgyWin32]::IsIconic($hwnd)) { [AgyWin32]::ShowWindow($hwnd, 9) | Out-Null }
    [AgyWin32]::keybd_event(0x87, 0, 0, [UIntPtr]::Zero)
    [AgyWin32]::SetForegroundWindow($hwnd) | Out-Null
    [AgyWin32]::keybd_event(0x87, 0, 2, [UIntPtr]::Zero)
    Start-Sleep -Milliseconds 250
  }
  return ([AgyWin32]::GetForegroundWindow() -eq $hwnd -and -not [AgyWin32]::IsIconic($hwnd))
}

function Is-BoxFocused($box) {
  if ([AgyWin32]::GetForegroundWindow() -ne $hwnd) { return $false }
  $focused = $ae::FocusedElement
  if (-not $focused) { return $false }
  for ($depth = 0; $depth -lt 8 -and $focused; $depth++) {
    if ([System.Windows.Automation.Automation]::Compare($focused.GetRuntimeId(), $box.GetRuntimeId())) {
      return $true
    }
    $focused = [System.Windows.Automation.TreeWalker]::RawViewWalker.GetParent($focused)
  }
  return $false
}

function Focus-Box($box) {
  if (-not (Ensure-Foreground)) { return $false }
  if (Is-BoxFocused $box) { return $true }
  try { $box.SetFocus() } catch { return $false }
  for ($try = 0; $try -lt 6; $try++) {
    Start-Sleep -Milliseconds 180
    Nudge-Tree $box
    if (Is-BoxFocused $box) { return $true }
  }
  return $false
}

function Clear-Box($box) {
  if (-not (Focus-Box $box)) { return }
  [System.Windows.Forms.SendKeys]::SendWait('^a')
  [System.Windows.Forms.SendKeys]::SendWait('{DEL}')
}

function Set-ClipboardTextRetry([string]$textValue) {
  for ($attempt = 0; $attempt -lt 4; $attempt++) {
    try {
      [System.Windows.Forms.Clipboard]::SetText($textValue, [System.Windows.Forms.TextDataFormat]::UnicodeText)
      return $true
    } catch {
      Start-Sleep -Milliseconds 60
    }
  }
  return $false
}

function Paste-IntoBox($box, [string]$value) {
  $hadText = $false
  $savedText = ''
  $savedObj = $null
  try {
    if ([System.Windows.Forms.Clipboard]::ContainsText()) {
      $hadText = $true
      $savedText = [System.Windows.Forms.Clipboard]::GetText([System.Windows.Forms.TextDataFormat]::UnicodeText)
    } else {
      $savedObj = [System.Windows.Forms.Clipboard]::GetDataObject()
    }
  } catch {}

  try {
    if (-not (Focus-Box $box)) { return $false }
    if (-not (Set-ClipboardTextRetry $value)) { return $false }
    Start-Sleep -Milliseconds 80
    [System.Windows.Forms.SendKeys]::SendWait('^v')
    Start-Sleep -Milliseconds 320
    return $true
  } finally {
    try {
      if ($hadText -and $savedText.Length -gt 0) {
        Set-ClipboardTextRetry $savedText | Out-Null
      } elseif ($null -ne $savedObj) {
        [System.Windows.Forms.Clipboard]::SetDataObject($savedObj, $true)
      } else {
        [System.Windows.Forms.Clipboard]::Clear()
      }
    } catch {}
  }
}

# Action: stop
if ($Action -eq 'stop') {
  if (-not (Ensure-TargetConversationOpen $false)) {
    Out-JsonResult $false 'CONVERSATION_NOT_FOUND' '在桌面端 Antigravity 中未找到对应会话，无法停止运行。' @{
      conversation_id = $targetCid
      title           = $targetTitle
    }
  }

  $boxForStop = Find-MessageBox
  $questionBtn = Find-QuestionnaireCancelButton
  if ($questionBtn) {
    $questionBtn.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Start-Sleep -Milliseconds 400
    $boxForStop = Find-MessageBox
  }

  $genStopBtns = @(Find-GenerationStopButtons $boxForStop)
  foreach ($b in $genStopBtns) {
    $nm = [string]$b.Current.Name
    if (Test-IsQuestionnaireCancelLabel $nm) { continue }
    $b.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Out-JsonResult $true 'OK' '已请求停止桌面端 Antigravity 生成。' @{
      button = $nm
    }
  }

  $taskBtns = @(Find-TaskStopButtons)
  foreach ($tb in $taskBtns) {
    try { $tb.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() } catch {}
    Start-Sleep -Milliseconds 150
  }
  if ($taskBtns.Count -gt 0) {
    Out-JsonResult $true 'OK' '已停止桌面端正在执行的后台任务。' @{ tasks_stopped = $taskBtns.Count }
  }
  if ($questionBtn) {
    Out-JsonResult $true 'OK' '已取消桌面端等待回答的交互提问。' @{ question_cancelled = $true }
  }

  Out-JsonResult $false 'STOP_UNAVAILABLE' '当前桌面端会话没有正在运行的生成任务可停止。' @{
    conversation_id = $targetCid
  }
}

function Confirm-BoxSubmitted($boxRef, [string]$expectedNorm, [scriptblock]$norm, [int]$attempts = 10) {
  for ($i = 0; $i -lt $attempts; $i++) {
    Start-Sleep -Milliseconds 200
    if (-not (Is-TargetOpen)) { return $false }
    $curBox = Find-MessageBox
    if ($curBox) {
      Nudge-Tree $curBox
      $curText = Get-BoxText $curBox
      if (-not $curText) { return $true }
      $stops = @(Find-GenerationStopButtons $curBox)
      if ($stops.Count -gt 0 -and ((& $norm $curText) -ne $expectedNorm)) { return $true }
    } else {
      $stops = @(Find-GenerationStopButtons $null)
      if ($stops.Count -gt 0) { return $true }
    }
  }
  return $false
}

# Action: send
if (-not $TextFile -or -not (Test-Path -LiteralPath $TextFile)) {
  Out-JsonResult $false 'SEND_UNAVAILABLE' '未提供待发送的消息内容文件。' @{ reason = 'missing_text_file' }
}
$promptText = [System.IO.File]::ReadAllText($TextFile, [System.Text.Encoding]::UTF8)
if ([string]::IsNullOrWhiteSpace($promptText)) {
  Out-JsonResult $false 'SEND_UNAVAILABLE' '发送内容为空，已取消发送。' @{ reason = 'empty_prompt' }
}

if (-not (Ensure-TargetConversationOpen $true)) {
  Out-JsonResult $false 'CONVERSATION_NOT_FOUND' '在桌面端 Antigravity 中未找到对应会话，请确认该会话已在桌面端列表中。' @{
    conversation_id = $targetCid
    title           = $targetTitle
  }
}

$box = $null
for ($i = 0; $i -lt 10 -and -not $box; $i++) {
  $box = Find-MessageBox
  if (-not $box) { Start-Sleep -Milliseconds 150 }
}
if (-not $box) {
  Out-JsonResult $false 'SEND_UNAVAILABLE' '未在桌面端当前会话中找到消息输入框（可能正处于提问确认界面）。' @{
    conversation_id = $targetCid
    reason          = 'message_box_not_found'
  }
}

# Draft protection MUST run before any paste or modification
$existingDraft = Get-BoxText $box
if ($existingDraft) {
  Out-JsonResult $false 'DRAFT_IN_BOX' '桌面端输入框已有未发送草稿，为避免覆盖您的本地输入已拒绝发送，请先在电脑端清空或发送草稿。' @{
    draft_length = $existingDraft.Length
  }
}

# Check truly busy state (active Stop/Cancel generation button) BEFORE pasting.
# Never check Send button IsEnabled before pasting, because Send stays disabled while composer is empty!
$preStops = @(Find-GenerationStopButtons $box)
if ($preStops.Count -gt 0) {
  Out-JsonResult $false 'SEND_UNAVAILABLE' '桌面端当前会话正在生成中或等待提问确认，请稍后再发送。' @{
    reason          = 'generation_in_progress'
    has_stop_button = $true
    stop_buttons    = @($preStops | ForEach-Object { [string]$_.Current.Name })
  }
}

$norm = { param($t) (($t -replace "`r", '') -replace '\s+', ' ').Trim() }
$expectedNorm = & $norm $promptText

if (-not (Paste-IntoBox $box $promptText)) {
  Out-JsonResult $false 'SEND_UNAVAILABLE' '无法将焦点切换到桌面端消息输入框，请确认电脑未锁屏且 Antigravity 窗口可用。' @{
    reason = 'focus_or_paste_failed'
  }
}

$taken = $false
for ($try = 0; $try -lt 8 -and -not $taken; $try++) {
  if ($try -gt 0) { Start-Sleep -Milliseconds 160; Nudge-Tree $box }
  $taken = (& $norm (Get-BoxText $box)) -eq $expectedNorm
}
if (-not $taken) {
  Clear-Box $box
  Out-JsonResult $false 'SEND_UNAVAILABLE' '消息文本未能写入桌面端输入框，已安全取消发送。' @{
    reason = 'text_not_taken'
  }
}

# Wait for Send button to appear & enable AFTER text is pasted (nudging Chromium UIA tree each poll)
$sendBtn = $null
for ($i = 0; $i -lt 10; $i++) {
  Nudge-Tree $box
  $sendBtn = Find-SendButton $box
  if ($sendBtn) {
    Nudge-Tree $sendBtn
    if ($sendBtn.Current.IsEnabled) { break }
  }
  Start-Sleep -Milliseconds 150
}

$submitted = $false
$submitMethod = ''
$sendBtnName = if ($sendBtn) { [string]$sendBtn.Current.Name } else { '' }
$sendBtnEnabled = [bool]($sendBtn -and $sendBtn.Current.IsEnabled)

if ($sendBtn -and $sendBtnEnabled) {
  try {
    $sendBtn.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $submitMethod = 'uia_invoke'
    $submitted = Confirm-BoxSubmitted $box $expectedNorm $norm 10
  } catch {
    $submitted = $false
  }
}

# Verified keyboard fallback for unlabeled/localized/delayed Send button:
# Only submit via Enter / Ctrl+Enter when text is verified inside $box AND no generation Stop button is active.
if (-not $submitted) {
  $curBox = Find-MessageBox
  if (-not $curBox) { $curBox = $box }
  Nudge-Tree $curBox
  $curText = Get-BoxText $curBox
  if ($submitMethod -eq 'uia_invoke' -and -not $curText) {
    $submitted = $true
  } else {
    $activeStops = @(Find-GenerationStopButtons $curBox)
    if ($activeStops.Count -eq 0 -and $curText -and ((& $norm $curText) -eq $expectedNorm)) {
      if (Focus-Box $curBox) {
        [System.Windows.Forms.SendKeys]::SendWait('{ENTER}')
        if (Confirm-BoxSubmitted $curBox $expectedNorm $norm 8) {
          $submitted = $true
          $submitMethod = 'enter_fallback'
        } else {
          # If Antigravity is configured for Ctrl+Enter send, Enter merely adds a newline.
          $afterEnterBox = Find-MessageBox
          if (-not $afterEnterBox) { $afterEnterBox = $curBox }
          Nudge-Tree $afterEnterBox
          $afterEnterText = Get-BoxText $afterEnterBox
          $activeStopsAfter = @(Find-GenerationStopButtons $afterEnterBox)
          if ($activeStopsAfter.Count -eq 0 -and $afterEnterText -and ((& $norm $afterEnterText) -eq $expectedNorm)) {
            if (Focus-Box $afterEnterBox) {
              [System.Windows.Forms.SendKeys]::SendWait('^{ENTER}')
              if (Confirm-BoxSubmitted $afterEnterBox $expectedNorm $norm 8) {
                $submitted = $true
                $submitMethod = 'ctrl_enter_fallback'
              }
            }
          }
        }
      }
    }
  }
}

if (-not $submitted) {
  $finalStops = @(Find-GenerationStopButtons $box)
  $reason = if ($finalStops.Count -gt 0) { 'generation_in_progress' } elseif ($sendBtn -and -not $sendBtnEnabled) { 'send_button_disabled' } else { 'send_button_not_found' }
  $composerSample = @(Get-ComposerButtonNames $box)
  Clear-Box $box
  Out-JsonResult $false 'SEND_UNAVAILABLE' '桌面端发送按钮当前不可用（会话可能正在生成中或等待权限确认）。' @{
    reason           = $reason
    send_btn_found   = [bool]$sendBtn
    send_btn_name    = $sendBtnName
    send_btn_enabled = $sendBtnEnabled
    has_stop_button  = ($finalStops.Count -gt 0)
    composer_buttons = $composerSample
  }
}

Out-JsonResult $true 'OK' '已成功发送到桌面端 Antigravity。' @{
  conversation_id = $targetCid
  confirmed       = $true
  method          = $submitMethod
  send_btn_name   = $sendBtnName
}
