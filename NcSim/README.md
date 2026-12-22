# WebPlugins NcSim

Pure Java 21 **multi-NC simulator, native-first analyzer, mutual NC converter, virtual controller, and 2D/3D cutting viewer** plug-in for `WebViewer`, exposing **`window.ncsim`** to JavaScript.
純粋な Java 21 で構築された `WebViewer` 向け **マルチNCシミュレータ・ネイティブ優先解析・相互変換・仮想コントローラ・2D/3D 切削ビューア** プラグインです（JavaScript グローバル名: **`window.ncsim`**）。

---

## Overview / 概要

* **NcSim** (`NcSim.jar` in `web/plugins/`) requires **no external runtime dependencies** (`PluginKit` shaded; `Gson` and `PluginApi` provided by host `WebViewer`).
* **Native-First Execution & On-Demand Mutual Conversion (`NcProgramConverter`)**:
  * Preserves and displays the **original native program** (`.mpr`/`.cix`/`.xxl`/`.h`/`.mpf`/`.min`) inside the editor, stepping trace, diagnostics, status, and variables — converting only when explicitly requested.
  * Mutual conversion across **11 NC formats** (metalworking ISO/CNC + woodworking panel CNC).
* **Configurable Simulator Coordinate System (`CoordinateSystemConfig`)**:
  * Configure **Origin (`X/Y/Z`)**, flip axis directions (**`X+`/`X-`, `Y+`/`Y-`, `Z+`/`Z-`**), and select corner/center presets (`FRONT_LEFT`, `REAR_LEFT`, `FRONT_RIGHT`, `REAR_RIGHT`, `CENTER`, `CUSTOM`) from the viewport bar or JS API.
* **Persistent Settings (`NcSettingsManager`)**:
  * Save, load, auto-load (`web/ncsim-settings.json`), undo (`restorePreviousSettings`), restore last saved (`restoreSavedSettings`), and reset factory defaults (`restoreDefaultSettings`).
* **Three Integrated Emulation Modes**:
  * **A. Path Analysis & State Simulator**: Dry-run parsing, bounding boxes, distances, estimated duration, diagnostics (filter/copy/export TXT/CSV/JSON, clickable jump-to-line), paged segments, step/back-step/line/time/progress seeking, **per-step system (`#2001`–`#5324`), local (`#1`–`#33`), common (`#100`–`#999`), and native variables (`LA`/`BR`/`DI`/`LPX`/`DX`/`Q`/`R`/`VC`/`V`)**, `#0` vacant semantics, multi-model Fanuc parameters & backup import (`CNC-PARA.TXT`, `MACRO.TXT`, `PITCH.TXT`, `TOOLOFST.TXT`), work offsets (`G54`–`G59`), overrides, rich tool table, and **JSON/CSV/SVG/STL export**.
  * **B. Interactive & Real-Time Virtual Controller**: Protocol-aware MDI (`GRBL`, `MARLIN`, `ISO`), FIFO response queue, real-time status (`?`), feed hold (`!`), cycle start (`~`), soft reset (`\x18`), homing, and variable-speed playback.
  * **C. JavaFX 2D/3D Toolpath & Cutting Viewer**: Theme-aware (`light`/`dark`) and bilingual (`en`/`ja`) interactive stage with live **HUD overlay**, camera/zoom controls, origin triad (`X+`/`X-`/`Y+`/`Y-`/`Z+`), shaded 3D workpiece material removal, cutter silhouettes, STL/OBJ/primitive scene models, built-in editor with **line-number gutter, Go-to-Line, Follow Execution, Diagnostics filter, Drag & Drop**, **Settings menu**, and keyboard shortcuts.
* **Multi-Instance (`create(id)`)**: Manage independent virtual machines concurrently via `ncsim.create(id)` / `ncsim.create()` / `ncsim.get(id)` / `ncsim.has(id)` / `ncsim.list()` / `ncsim.remove(id)` / `ncsim.closeAll()`.

---

## Supported NC Formats & Mutual Conversion / 対応 NC 形式・相互変換 (11 形式)

| Format ID | Display Name | Extension | Native Features / 主な対応構文 |
| :--- | :--- | :--- | :--- |
| `fanuc` | Fanuc (ISO / Macro B) | `.nc` | `%` / `O1000`, `#` variables (`#0` vacant), `[...]` math, `IF`/`GOTO`/`WHILE`/`DO`/`END`, `G65`/`M98`/`M99`, `G10 L10–L13/L50/L52/L85` |
| `iso` | ISO / RS-274-D | `.gcode` | Standard G0/G1/G2/G3, G17/G18/G19, G81–G85 canned cycles, G54–G59 |
| `siemens-840d` | Siemens Sinumerik 840D | `.mpf`, `.spf` | `G71`/`G70`, `G500`, `T="NAME"`, `R` params (incl. `XR1` / `X=R1`), `CYCLE81`–`83`, `TRANS`, `MSG(...)`, `M17`/`RET` |
| `heidenhain` | Heidenhain Klartext | `.h` | `BEGIN PGM`/`END PGM`, `BLK FORM`, `TOOL CALL`, `L`, `CC`/`C`/`CR`, `CYCL DEF 200`, `CYCL CALL`, `LBL`, `Q` vars |
| `okuma-osp` | Okuma OSP | `.min` | `G15 H...`, `G56 H...`, `G71`/`G70`, `VC`/`V` vars, `CALL O...`, `NAT`, `RTS` |
| `mitsubishi` | Mitsubishi M80/M800 | `.nc` | ISO + Macro B + `O` program headers |
| `haas` | Haas NGC | `.nc` | ISO + Macro B + `O` program headers |
| `homag-iso` | HOMAG PowerControl / Homatic (ISO) | `.nc` | `%PROGNAME`, `//` comments, `X=`/`Y=`/`Z=` assignment syntax, `M17` return |
| `homag-mpr` | HOMAG woodWOP (MPR) | `.mpr`, `.mprx` | `[H`, `[001` vars, `<100 \WerkStck\`, `<102 \BohrVert\`, `<103 \BohrHoriz\`, `]` contours, `<105 \Konturfraesen\`, `<109 \Nuten\`, `<112 \Tasche\` |
| `biesse-cix` | Biesse bSolid / BiesseWorks (CIX) | `.cix` | `BEGIN ID CID3`, `BEGIN MAINDATA` (`LPX`/`LPY`/`LPZ`), `BG`/`BV`, `ROUT`/`START_POINT`/`LINE_EP`/`ARC_EPCE`/`ENDPATH`, `PARAM,NAME=...,VALUE=...` |
| `scm-xxl` | SCM Xilog Plus / Maestro (XXL) | `.xxl` | `H DX=... DY=... DZ=...`, `XB`/`BO`/`B`, `G0`/`XGO`, `G1`/`XL2P`, `G2`/`G3`/`XA2P` |

---

## Built-In Templates / 組み込みテンプレート (32 種類)

| ID | Machine Type | Dialect | Protocol | Axes | Highlights / 特徴 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `iso-mill` *(default)* | `MILL` | `ISO` | `ISO` | `X, Y, Z` | Standard 3-axis CNC mill, `G17` XY, canned cycles, subprograms |
| `fanuc-mill` | `MILL` | `FANUC` | `ISO` | `X, Y, Z, A` | 4-axis machining center (`FANUC_0I_MF`, Macro B) |
| `grbl-mill` | `MILL` | `GRBL` | `GRBL` | `X, Y, Z` | GRBL 1.1 router, soft limits, `$H`/`$X`/`$G`/`$$`/`$#`, `?`/`!`/`~` |
| `iso-lathe` | `LATHE` | `ISO` | `ISO` | `X, Z` | 2-axis turning lathe (`G18` ZX, diameter mode) |
| `marlin-fdm` | `PRINTER_3D` | `MARLIN` | `MARLIN` | `X, Y, Z, E` | RepRap/Marlin 3D printer (`M82`/`M83`, `M104`/`M109`/`M140`/`M190`) |
| `grbl-laser` | `LASER` | `GRBL` | `GRBL` | `X, Y, Z` | GRBL 1.1 laser engraver (`$32=1`, `S` power modulation) |
| `mitsubishi-mill` | `MILL` | `MITSUBISHI` | `ISO` | `X, Y, Z` | Mitsubishi M80/M800 VMC (800×500×500mm, 12000 RPM) |
| `okuma-mill` | `MILL` | `OKUMA` | `ISO` | `X, Y, Z` | Okuma OSP-P300M VMC (760×460×460mm, 15000 RPM) |
| `mazak-mill` | `MILL` | `MAZAK` | `ISO` | `X, Y, Z` | Mazak SmoothG VMC (800×510×510mm, 12000 RPM) |
| `haas-vf` | `MILL` | `HAAS` | `ISO` | `X, Y, Z` | Haas VF-2 VMC (762×406×508mm, 8100 RPM) |
| `siemens-840d` | `MILL` | `SIEMENS` | `ISO` | `X, Y, Z` | Siemens SINUMERIK 840D sl Mill (1000×600×500mm, 18000 RPM) |
| `heidenhain-tnc` | `MILL` | `HEIDENHAIN` | `ISO` | `X, Y, Z` | Heidenhain TNC640 Mill (800×600×500mm, 18000 RPM) |
| `linuxcnc-mill` | `MILL` | `LINUXCNC` | `ISO` | `X, Y, Z` | LinuxCNC 3-Axis Mill (600×400×250mm, 10000 RPM) |
| `mach3-mill` | `MILL` | `MACH3` | `ISO` | `X, Y, Z` | Mach3/Mach4 3-Axis Mill (500×350×200mm, 24000 RPM) |
| `grblhal-mill` | `MILL` | `GRBL` | `GRBL` | `X, Y, Z` | grblHAL 32-bit 3-Axis Mill (400×400×120mm, 24000 RPM) |
| `pcb-mill` | `MILL` | `GRBL` | `GRBL` | `X, Y, Z` | Desktop 3018 PCB Isolation Mill (300×180×45mm) |
| `cnc-router` | `ROUTER` | `GRBL` | `GRBL` | `X, Y, Z` | Large-format CNC Wood/Aluminum Router (1200×1200×150mm) |
| `fanuc-lathe` | `LATHE` | `FANUC` | `ISO` | `X, Z` | Fanuc 0i-TF Turning Center (`FANUC_0I_TF`, `G18` ZX) |
| `klipper-fdm` | `PRINTER_3D` | `KLIPPER` | `MARLIN` | `X, Y, Z, E` | Klipper CoreXY 3D Printer (300×300×300mm) |
| `reprap-fdm` | `PRINTER_3D` | `REPRAP` | `MARLIN` | `X, Y, Z, E` | RepRapFirmware / Duet 3D Printer (250×250×250mm) |
| `plasma-cnc` | `PLASMA` | `LINUXCNC` | `ISO` | `X, Y, Z` | CNC Plasma Cutter Table (1500×3000×100mm) |
| `pen-plotter` | `PLOTTER` | `GRBL` | `GRBL` | `X, Y, Z` | 2.5D A3 Pen Plotter (420×297×20mm) |
| `fanuc-0m` | `MILL` | `FANUC` | `ISO` | `X, Y, Z` | Fanuc 0-M (`FANUC_0M`, Memory A, `#100–#149`/`#500–#531`, `#2001–#2200`) |
| `fanuc-16i18i-mill` | `MILL` | `FANUC` | `ISO` | `X, Y, Z` | Fanuc 16i/18i/21i-M (`FANUC_16I_18I_21I_M`, Memory C, `G54.1 P1–P48`) |
| `fanuc-31ib-mill` | `MILL` | `FANUC` | `ISO` | `X, Y, Z, A` | Fanuc 30i/31i-B (`FANUC_30I_31I_B`, `G54.1 P1–P300`, `#3980`, `#98000+`) |
| `fanuc-15i-mill` | `MILL` | `FANUC` | `ISO` | `X, Y, Z` | Fanuc 15i-M (`FANUC_15I_M`, Memory C, `#4201+`) |
| `fanuc-31itb-lathe` | `LATHE` | `FANUC` | `ISO` | `X, Z` | Fanuc 31i-TB Lathe (`FANUC_31I_TB`, T-series, `#3980`, `#98000+`) |
| `homag-powercontrol` | `ROUTER` | `HOMAG` | `ISO` | `X, Y, Z` | HOMAG PowerControl / powerTouch (3200×1600mm, `.mpr`/`.mprx` & ISO) |
| `homag-homatic` | `ROUTER` | `HOMAG` | `ISO` | `X, Y, Z` | HOMAG Homatic NC83/NC85 (2500×1300mm, `X=`, `//`, `M17`) |
| `biesse-bsolid` | `ROUTER` | `BIESSE` | `ISO` | `X, Y, Z` | Biesse bSolid / BiesseWorks (3600×1600mm, `.cix` & ISO) |
| `scm-xilog` | `ROUTER` | `SCM` | `ISO` | `X, Y, Z` | SCM Xilog Plus / Maestro (3600×1600mm, `.xxl` & ISO) |
| `brother-speedio` | `MILL` | `FANUC` | `ISO` | `X, Y, Z` | Brother SPEEDIO CNC-C00/D00 (700×400×405mm, `G100` rapid alias) |

---

## Coordinate System, Fanuc Backups & Settings / 座標系・バックアップ・設定保存

### Coordinate System Origin & Axis Direction / 原点・軸方向設定
* Presets: `FRONT_LEFT` (`X+ Y+`), `REAR_LEFT` (`X+ Y-`), `FRONT_RIGHT` (`X- Y+`), `REAR_RIGHT` (`X- Y-`), `CENTER` (auto stock midpoint), `CUSTOM`.
* Display projection transforms `(x, y, z)` to `((x - originX) * xDir, (y - originY) * yDir, (z - originZ) * zDir)`.
* Grid, soft-limit box, workpiece shading order, SVG export, and origin triad (`X+`/`X-`/`Y+`/`Y-`/`Z+`) all follow the active coordinate system.

### Fanuc Backup Files / Fanuc バックアップ読込
* Auto-detected regardless of filename (`loadBackupFile` or specific loaders):
  * `CNC-PARA.TXT` (axis/bit parameters, `N...P...` / JSON)
  * `MACRO.TXT` (`G10L85P...(16-hex)` IEEE-754 + `FFFFFFFFFFFFFFFF` `#0` vacant + `SETVN` names)
  * `PITCH.TXT` (`N10000+Q P` pitch error compensation)
  * `TOOLOFST.TXT` (`G10 L10–L13` & lathe tool offsets)

### Settings Persistence / 設定の保存・読込・復元
* Single versioned JSON (`format: "ncsim-settings"`, `version: 1`) storing: active template, custom templates, coordinate system, **optional switches**, speed multiplier, overrides, work offsets (`G54`–`G59`), tool table & active tool, custom Fanuc parameters, stock box config, and viewer preferences.
* `web/ncsim-settings.json` (saved via **Save as Default** / `saveDefaultSettings()`) is **automatically loaded on startup**.
* Supports **Restore Saved** (`restoreSavedSettings()`), **Restore Previous** (`restorePreviousSettings()`), and **Restore Factory Defaults** (`restoreDefaultSettings()`).

### Optional Switches / オプショナルスイッチ
* Operator-panel switches available from the viewer toolbar, HUD, Status tab, settings JSON, and JS API:
  * **Optional Stop (`M01 Stop`)**: Pauses stepping, continuous playback, and MDI on `M01` with `pauseReason: "M01"` when enabled (`M00` always pauses with `"M00"`).
  * **Optional Block Skip (`/`, `/1`–`/9`)**: 9-level bitmask (`/` maps to `/1`). Toggling any level immediately re-analyzes the loaded program (including macro blocks and MDI).
  * **Single Block (`SBK`)**: `play()` / `resume()` executes 1 block and pauses with `pauseReason: "SBK"`.
  * **Dry Run (`DRY Run` + `F:`)**: Overrides cutting feedrate (default `1500` mm/min, range `(0, 100000]`), suppresses `NO_FEED` warnings and spindle-off cutting collision alarms, and re-analyzes timing.
  * **Machine Lock (`MLK`)**: Updates positions, modal state, variables, diagnostics, and toolpath while suppressing workpiece material removal.
  * **MST Lock (`MST`)**: Suppresses `M3`/`M4`/`M5`, `S`, `M6`, `T`, `M7`/`M8`/`M9`, and custom M-code actions while keeping program flow (`M00`/`M01`/`M02`/`M30`/`M98`/`M99`).

### Ladders (PLC) Integration / DecoTofu `ladders` 連携
* Dynamically discovers DecoTofu's built-in `LaddersPlugin` (`window.ladders`) via `WebViewerPlugin.findPlugin("ladders")` (zero compile-time dependency).
* **Bidirectional Signal Mapping** (configurable from the **Ladders** tab, JS API, or `ncsim-settings.json`):
  * **PLC → NC (`LADDERS_TO_NC`)**: Rising-edge commands (`CYCLE_START`, `FEED_HOLD`, `PAUSE`, `STOP`, `RESET`, `CLEAR_POS`, `CLEAR_VARS`, `CLEAR_STATE`, `STEP`, `STEP_BACK`, `UNLOCK`, `HOME`), level optional switches (`OPT_STOP`, `BLOCK_SKIP`, `BLOCK_SKIP_1`–`9`, `SINGLE_BLOCK`, `DRY_RUN`, `MACHINE_LOCK`, `MST_LOCK`), numeric overrides (`FEED_OVERRIDE`, `RAPID_OVERRIDE`, `SPINDLE_OVERRIDE`, `DRY_RUN_FEED`, `SPEED_MULTIPLIER`), and macro variables (`VAR:<num>`).
  * **NC → PLC (`NC_TO_LADDERS`)**: Status bits (`RUN`, `IDLE`, `PAUSE`, `HOLD`, `ALARM`, `END`, `SPINDLE_ON`/`CW`/`CCW`, `COOLANT_MIST`/`FLOOD`, `*_ACTIVE`), positions (`WX`/`WY`/`WZ`/`WA`/`E`, `MX`/`MY`/`MZ`/`MA`), `FEED`, `SPINDLE_RPM`, `TOOL`, `M_CODE`, `LINE`, `PROGRESS`, `ALARM_CODE`, `PARTS`, and macro variables (`VAR:<num>`).
* Pressing **Sync Now** / `syncLaddersNow()` (or enabling Link ON) automatically registers missing **`PLC → NC`** and **`NC → PLC`** global I/O addresses in `ladders` without overwriting existing values.
* Like a real CNC machine, persistent controller state — machine/work position, macro variables (`#1–#33` top-level, `#100–#999` common, `#1000+` overrides, variable names), work coordinate offsets (`G54–G59` / `G54.1` / `G92`), tool table & geometry/wear offsets, active tool, overrides, parts counter (`#3901`), and GRBL settings — is retained across `reset()`, `stop()`, `softReset()`, `load()`, `clear()`, `selectProgram()`, and subsequent runs until explicitly cleared via **Clear** menu / Variables tab **Clear Vars** / `clearPosition()` / `clearVariables()` / `clearState()` (or Ladders `CLEAR_POS` / `CLEAR_VARS` / `CLEAR_STATE`).
* Configurable polling interval (`10`–`5000 ms`, default `50 ms`), one-click default mapping preset, live address refresh, and persisted inside `laddersLink` in `ncsim-settings.json`.

---

## Viewer Keyboard Shortcuts / ビューアのショートカット

| Key | Action / 動作 |
| :--- | :--- |
| `Space` | Play / Pause（再生 / 一時停止） *(outside text inputs)* |
| `F10` | Step forward 1 block（1ステップ進む） |
| `Shift + F10` | Step back 1 block（1ステップ戻る） |
| `F` | Fit View（全体表示） |
| `Ctrl + Enter` | Apply Program Editor changes（プログラム適用） |
| `Ctrl + O` | Open NC program file（ファイルを開く） |
| `Ctrl + S` | Save NC program file（ファイルを保存） |
| Drag & Drop | Load NC program (`.nc`/`.h`/`.mpf`/`.min`/`.mpr`/`.cix`/`.xxl`) or 3D model (`.stl`/`.obj`) |

---

## Quick Start Examples / 使用例

### 1. Basic Playback & SVG Export / 基本再生・SVG 出力
```javascript
window.onNcSimState = function (stateJson) {
    var state = JSON.parse(stateJson);
    console.log(state.status, state.sourceFormat, state.workPosition);
};

function setup() {
    ncsim.useTemplate("grbl-mill");
    ncsim.setNotifyState("onNcSimState");
    ncsim.loadSampleProgram();
    console.log("Summary:", JSON.parse(ncsim.analyze()));
    ncsim.exportSvg("out/toolpath_xy.svg", "XY");

    ncsim.show();
    ncsim.setViewerTab("STATUS");
    ncsim.setSpeedMultiplier(2.0);
    ncsim.play();
}
```

### 2. Native HOMAG MPR + Coordinate System + On-Demand Conversion / ネイティブ実行・座標系・相互変換
```javascript
ncsim.useTemplate("homag-powercontrol");
ncsim.loadFile("panels/door.mpr");          // Stays native .mpr in editor & trace!
console.log("Format:", JSON.parse(ncsim.getProgramFormat()));
console.log("Native vars:", JSON.parse(ncsim.getNativeVariables()));

// Set rear-left origin & flip Y axis (X+ / Y-)
ncsim.setCoordinateSystem(JSON.stringify({
    preset: "REAR_LEFT", originX: 0, originY: 400, originZ: 0
}));

// Convert on demand WITHOUT modifying the loaded native program
var biesse = JSON.parse(ncsim.convertCurrentProgram("biesse-cix"));
console.log("CIX preview:", biesse.output);
ncsim.exportConvertedFile("out/door.cix", null, "biesse-cix");
ncsim.exportConvertedFile("out/door.xxl", null, "scm-xxl");
```

### 3. Settings Save, Load & Restore / 設定の保存・読込・復元
```javascript
ncsim.useTemplate("fanuc-31ib-mill");
ncsim.setCoordinateSystem(JSON.stringify({ preset: "CENTER" }));
ncsim.setOverrides(JSON.stringify({ feed: 120, rapid: 80 }));
ncsim.setWorkOffset("G54", JSON.stringify({ X: 10, Y: -20, Z: 0 }));

ncsim.saveSettingsFile("cfg/machine-a.json");
ncsim.saveDefaultSettings(); // Auto-loaded from web/ncsim-settings.json on next launch

ncsim.restoreDefaultSettings();
ncsim.restorePreviousSettings(); // Undo back to Fanuc 31i-B setup
```

### 4. 3D Cutting & Variable Trace / 3D 切削シミュレーション・変数トレース
```javascript
ncsim.useTemplate("fanuc-mill");
ncsim.setTool(1, JSON.stringify({ diameter: 6, type: "FLAT", lengthOffset: 0 }));
ncsim.setStock(JSON.stringify({ shape: "BOX", width: 100, depth: 80, height: 20, origin: "TOP_CENTER" }));
ncsim.addModel(JSON.stringify({
    name: "clamp-1", role: "FIXTURE", shape: "BOX",
    width: 20, depth: 15, height: 15, position: [-40, 0, 7.5]
}));
ncsim.load([
    "T1 M6 M3 S10000",
    "G65 P9000 X10 Y10 Z-3",
    "M30",
    "O9000",
    "G0 X#24 Y#25 Z5",
    "G1 Z#26 F300",
    "G1 X[#24 + 20] F600",
    "M99"
].join("\n"));

ncsim.step(4);
console.log("Vars at step:", JSON.parse(ncsim.getVariableState()));
console.log("Cutting summary:", JSON.parse(ncsim.simulateCutting()));
ncsim.exportCutStl("output/cut_result.stl");
```

---

## JavaScript API Reference / API リファレンス (`window.ncsim`)

### Multi-Instance & Diagnostics / インスタンス管理・診断
* `create()`, `create(id)`, `get(id)`, `has(id)`, `list()`, `remove(id)`, `closeAll()` *(root `window.ncsim` only)*
* `id()`, `licenses()`, `lastError()`, `status()`, `close()`

### Templates & Samples / テンプレート・サンプル
* `listTemplates()`, `getTemplate(id)`, `getCurrentTemplate()`, `useTemplate(id)`
* `registerTemplate(json)`, `removeTemplate(id)`
* `loadTemplateFile(path)`, `saveTemplateFile(path, id)` *(sandboxed to `web/`)*
* `getSampleProgram(templateId)`, `loadSampleProgram()`

### Format Detection & Mutual Conversion / 形式判定・相互変換
* `detectFormat(content)`, `listFormats()`, `getProgramFormat()`
* `convertProgram(source, targetFormat)`, `convertCurrentProgram(targetFormat)`
* `exportConvertedFile(path, source, targetFormat)` *(sandboxed to `web/`)*

### Coordinate System, Optional Switches, Ladders & Settings / 座標系・オプショナルスイッチ・ラダー連携・設定保存復元
* `getCoordinateSystem()`, `setCoordinateSystem(json)`, `resetCoordinateSystem()`
* `getOptionalSwitches()`, `setOptionalSwitches(json)`, `resetOptionalSwitches()`
* `setOptionalStop(enabled)`, `setBlockSkip(enabled)`, `setBlockSkipLevel(level, enabled)`, `setSingleBlock(enabled)`, `setDryRun(enabled)`, `setDryRunFeed(feedMmPerMin)`, `setMachineLock(enabled)`, `setMstLock(enabled)`
* `isLaddersAvailable()`, `isLaddersRunning()`, `getLaddersLinkStatus()`, `getLaddersLinkConfig()`, `setLaddersLinkConfig(json)`
* `setLaddersLinkEnabled(enabled)`, `setLaddersPollInterval(intervalMs)`, `applyDefaultLaddersMappings()`, `clearLaddersMappings()`
* `addLaddersMapping(direction, signal, address)`, `removeLaddersMapping(direction, signal, address)`, `syncLaddersNow()`
* `readLaddersValue(address)`, `writeLaddersValue(address, value)`, `getLaddersAddresses()`, `getLaddersSnapshot(filterJson)`
* `showLadders()`, `startLadders()`, `stopLadders()`
* `exportSettings()`, `importSettings(json)`
* `saveSettingsFile(path)`, `loadSettingsFile(path)`, `saveDefaultSettings()`, `loadDefaultSettings()` *(sandboxed to `web/`)*
* `restoreSavedSettings()`, `restorePreviousSettings()`, `restoreDefaultSettings()`

### Programs, Analysis, Stepping & Diagnostics / プログラム・解析・診断
* `load(program)`, `loadProgram(program, mainProgram)`, `loadFile(path)`, `exportProgramFile(path)`, `clear()`, `reset()`, `clearPosition()`, `clearVariables()`, `clearState()`, `analyze()`
* `registerProgram(id, program)`, `registerProgramFile(id, path)`, `removeProgram(id)`, `clearPrograms()`, `listPrograms()`
* `selectProgram(target)`, `getSelectedProgram()`, `runProgram(target)`, `executeProgram(target)`
* `step()`, `step(count)`, `stepBack()`, `stepToLine(line)`, `seekTime(seconds)`, `seekProgress(ratio)`
* `getState()`, `getSummary()`, `getProgramInfo()`, `getProgramText()`, `getSourceLines(startLine, count)`
* `getSegments(offset, limit, flattenArcs)`, `getDiagnostics(offset, limit)`
* `exportDiagnostics(format)` *(`"TXT"`/`"CSV"`/`"JSON"`)*, `saveDiagnosticsFile(path, format)` *(sandboxed to `web/`)*
* `exportTraceJson(path)`, `exportCsv(path)`, `exportSvg(path, viewMode)` *(`"XY"`/`"XZ"`/`"YZ"`/`"MULTI"` 3-view, sandboxed to `web/`)*

### Variables, Offsets, Overrides & Tools / 変数・オフセット・工具
* `getVariables()`, `setVariable(number, value)`, `getVariableState()`, `getNativeVariables()`
* `getStepTrace(offset, limit)`, `getStepState(stepIndex)`
* `getWorkOffsets()`, `setWorkOffset(cs, json)`, `resetWorkOffsets()`
* `getOverrides()`, `setOverrides(json)`, `resetOverrides()`
* `setTool(number, json)`, `getTool(number)`, `getToolTable()`, `removeTool(number)`, `clearTools()`, `setActiveTool(number)`
* `listToolPresets()`, `applyToolPreset(number, presetId)`
* `loadToolTableFile(path, replace)`, `saveToolTableFile(path)` *(sandboxed to `web/`)*

### Fanuc Parameters & Backup Files / Fanuc パラメータ・バックアップ
* `listSystemVariableProfiles()`, `listParameterModels()`
* `getParameter(number)`, `getParameterAxis(number, axis)`, `setParameter(number, value)`, `setParameterAxis(number, axis, value)`
* `getParameterBit(number, bit)`, `setParameterBit(number, bit, enabled)`, `listParameters()`, `resetParameters()`
* `loadParameterFile(path, replace)`, `saveParameterFile(path, format)` *(`"FANUC"`/`"TXT"`/`"JSON"`)*
* `loadBackupFile(path, replace)`, `loadMacroFile(path, replace)`, `loadPitchErrorFile(path, replace)`, `loadToolOffsetFile(path, replace)`
* `getPitchErrorTable()`, `getToolOffsets()`

### 3D Stock, Models & Cutting / 3D モデル・切削シミュレーション
* `setStock(json)`, `loadStockFile(path, optionsJson)`, `clearStock()`, `resetStock()`
* `addModel(json)`, `loadModelFile(path, optionsJson)`, `removeModel(name)`, `clearModels()`, `listModels()`
* `simulateCutting()`, `getWorkpieceSummary()`, `getWorkpieceHeightmap(maxDim)`, `exportCutStl(path)`

### Virtual Controller & Playback / 仮想コントローラ・再生
* `sendCommand(line)`, `send(text)`, `available()`, `readLine()`, `readAll()`, `clearBuffer()`
* `play()`, `pause()`, `resume()`, `stop()`, `isPlaying()`, `setSpeedMultiplier(multiplier)`, `getSpeedMultiplier()`
* `feedHold()`, `cycleStart()`, `softReset()`, `home()`, `unlock()`, `queryRealtimeStatus()`

### JavaFX 2D/3D Viewer & Callbacks / ビューア・コールバック
* `show()`, `hide()`, `isShowing()`, `getViewerState()`, `setViewMode(mode)` (`"3D"`, `"XY"`, `"XZ"`, `"YZ"`, `"MULTI"` / `"3VIEW"`, `"QUAD"` / `"4VIEW"`), `fitView()`
* `setCamera(json)`, `resetCamera()`, `setViewerTab(tab)`, `setTheme(theme)` (`"light"`/`"dark"`), `setViewerOptions(json)`
* `getWidth()`, `getHeight()`, `setSize(width, height)`, `getX()`, `setX(x)`, `getY()`, `setY(y)`, `isAlwaysOnTop()`, `setAlwaysOnTop(state)`, `getOpacity()`, `setOpacity(opacity)`, `requestFocus()`
* `setNotifyState(fn)`, `setNotifySegment(fn)`, `setNotifyResponse(fn)`, `setNotifyComplete(fn)`, `setNotifyAlarm(fn)`

---

## Build & Test / ビルド・テスト

```bash
mvn -B -pl NcSim -am test
mvn -B -pl NcSim -am package
```

* Deliverable: `NcSim/target/NcSim.jar` (shaded; excludes host-provided `PluginApi` and `Gson`).

---

## Licenses / ライセンス

* **WebPlugins Author Code**: Copyright reserved by `mizoguch-ken`.
* **Third-Party Libraries**: Gson (Apache License 2.0, host-provided; notice bundled in `licenses.txt`).
