# WebPlugins File

Sandboxed local file system, Base64/streaming I/O, and OS file/directory chooser plug-in for `WebViewer` (`window.file`).
`WebViewer` 向けのサンドボックス付きローカルファイル・ディレクトリ操作・ストリーム入出力・OS ダイアログプラグインです（JavaScript グローバル名: `window.file`）。

---

## Overview / 概要

* **File** (`File.jar` in `web/plugins/`) exposes **44 methods** on `window.file` through an isolated **`JsApi` facade** (host internals remain hidden) and uses **`PopupPolicy.ISOLATED`**.
* **Sandboxing & Write Protection (`SandboxPath`)**:
  * All path operations resolve inside `webPath()` (`~/` resolves to `webPath()` regardless of `cd()`). Escaping `..` traversals and escaping symlinks are rejected.
  * Exact files/directories chosen by the user via `openDialog`, `openMultiDialog`, `saveDialog`, or `directoryDialog` are temporarily approved for that window session (cleared on `close()`).
  * All read, list, metadata, copy, move, write, and delete operations refuse targets inside **`web/plugins/`** (including symlinked targets); write, move, and delete operations also refuse `webRoot` / approved roots.

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `File/target/File.jar` into `<appDir>/web/plugins/File.jar` (`webviewer-plugin-kit` shaded; `Gson` and `PluginApi` provided by host `WebViewer`).
2. On `Worker.State.SUCCEEDED`, `WebViewer` binds `window.file` and invokes `setup()` if defined.
3. On shutdown or popup close, the host calls Java `file.close()`, closing active streams and clearing session-approved paths/directories.

---

## Quick Start / 使用例

```javascript
function setup() {
    try {
        console.log("Working directory:", file.pwd());
        console.log("Entries detail:", JSON.parse(file.lsDetail(null)));

        file.mkdir("~/work");
        file.writeAsText("~/work/note.txt", "line 1\nline 2", null); // null -> UTF-8
        console.log(file.readAsText("~/work/note.txt", null));
        console.log("Stat:", JSON.parse(file.stat("~/work/note.txt")));

        if (file.writer("~/work/log.txt", "UTF-8")) {
            file.writerWriteLine("first line");
            file.writerFlush();
            file.writerClose();
        }
        console.log("Status:", JSON.parse(file.status()));
    } catch (e) {
        console.error("File error:", e, file.lastError());
    }
}
```

---

## Function Reference / 関数リファレンス (44 `JsApi` methods)

### 1. Diagnostics, Paths, Metadata, Directories & Dialogs / 診断・パス・ディレクトリ・ダイアログ

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void file.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`. / ライセンス一覧ダイアログを開きます。 |
| `String file.lastError()` | Returns most recent logged error string, or `null`. / 直近のエラーメッセージを返します。 |
| `String file.status()` | Returns JSON `{"currentDir", "approvedFileCount", "approvedDirCount", "lastError"}`.<br>カレントディレクトリ・セッション承認数・最新エラーを JSON で返します。 |
| `String getNewLineCharacter()` / `void setNewLineCharacter(String)` | Gets/sets text line delimiter (`"\n"` default; `null` resets to `"\n"`). / 改行文字を取得・設定します。 |
| `String file.pwd()` / `String cd(String path)` | Returns current working directory path (`webPath()` initially), or changes into an existing allowed dir.<br>作業ディレクトリ取得・移動を行います。 |
| `String file.ls()` / `String lsDir(String path)` *(throws `IOException`)* | Returns JSON array of filenames in current dir or `path`. / ディレクトリ内のエントリ名配列を JSON で返します。 |
| `String file.lsDetail(String path)` *(throws `IOException`)* | Returns JSON array of detailed entry objects (`[{"name", "isFile", "isDirectory", "size", "lastModifiedMillis"}]`; `null`/blank uses `pwd()`).<br>サイズ・更新日時・種別を含むエントリ詳細一覧 JSON を返します。 |
| `String file.stat(String path)` | Returns JSON metadata `{"exists", "isFile", "isDirectory", "isSymbolicLink", "size", "lastModifiedMillis", "readable", "writable", "name"}` (`null` if outside sandbox).<br>対象パスの詳細ステータス JSON を返します（サンドボックス外は `null`）。 |
| `Boolean file.createNewFile(String path)` *(throws `IOException`)* | Creates empty file (write-protected targets rejected). / 空ファイルを新規作成します。 |
| `String file.mkdir(String path)` *(throws `IOException`)* | Creates directory including missing parents; returns resolved path string. / 親ディレクトリ含め作成します。 |
| `String file.mv(src, dst)` / `cp(src, dst)` *(throws `IOException`)* | `mv` moves without overwrite; `cp` copies **regular files only** with overwrite.<br>ファイル・ディレクトリ移動および通常ファイルコピーを行います。 |
| `Boolean file.rm(String path)` *(throws `IOException`)* | Deletes file or empty dir (`plugins/` is blocked as outside the accessible sandbox; refuses deleting `webPath()` / approved roots). Resets `pwd` if current dir removed.<br>ファイルまたは空ディレクトリを削除します。 |
| `String file.touch(String path, long time)` *(throws `IOException`)* | Updates `lastModifiedTime` (epoch ms) on existing file/dir. / 更新日時（ms）を変更します。 |
| `Boolean exists(p)`, `isDirectory(p)`, `isFile(p)` | Query path existence and type (`false` if missing/disallowed). / 存在・種別を判定します。 |
| `Long lastModifiedDate(p)`, `Long size(p)`, `String type(p)`, `String name(p)`, `String path(p)` | Query timestamp, size, MIME guess (extension only), filename, or resolved absolute path.<br>更新日時・サイズ・推定 MIME・名前・解決済み絶対パスを返します。 |
| `String openDialog(title, desc, ext)` / `openMultiDialog(title, initialDir, ext)` | Single or multi-file OS chooser; approves selected file(s) for session (`openMultiDialog` returns JSON path array or `null`).<br>単一/複数ファイル選択ダイアログを開きます。 |
| `String saveDialog(title, desc, ext)` / `directoryDialog(title, initialDir)` | OS save chooser (approves chosen file) or directory chooser (approves chosen dir for session).<br>保存ファイル/ディレクトリ選択ダイアログを開きます。 |

### 2. Text, Base64 & Streaming I/O / テキスト・Base64・ストリーム入出力

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `String readAsText(path, charset)` *(throws `IOException`)* | Reads lines (`null` → `UTF-8`), joining with `newLineCharacter` (trailing newline stripped). Capped at **`8,388,608` chars** (`8 * 1024 * 1024`).<br>テキストを読み込みます（上限 **`8,388,608` 文字**）。 |
| `Boolean writeAsText(path, text, charset)` / `appendAsText(path, text, charset)` *(throws `IOException`)* | Overwrites or appends UTF-8/charset text (`false` if `text == null` or `> 8M` chars or protected path).<br>テキストを上書きまたは追記保存します。 |
| `String readAsBase64(path)` / `Boolean writeAsBase64(path, base64)` *(throws `IOException`)* | Reads/writes regular binary file via Base64 (capped at **`16 MiB`** decoded).<br>Base64 でバイナリ読み書きを行います（上限 **`16 MiB`**）。 |
| `Boolean reader(path, charset)` / `String readerReadLine()` / `void readerClose()` | Single-slot `BufferedReader`; `readerReadLine()` auto-closes reader at EOF and returns `null`.<br>行単位ストリーム読込（EOF で自動クローズ）。 |
| `Boolean writer(path, charset)` / `writerAppend(path, charset)` / `writerWrite(text)` / `writerWriteLine(text)` / `writerFlush()` / `void writerClose()` | Single-slot `OutputStreamWriter` for streaming writes and explicit flushing.<br>行単位ストリーム書込。 |
| `void file.close()` | Closes active reader/writer and clears dialog-approved paths/directories.<br>ストリームとセッション承認リストを解放します。 |

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+.

```bash
mvn -B -pl File -am package
mvn -B -pl File -am test
```

* Deliverable: `File/target/File.jar`.
* **Licenses**: `file.licenses()` displays `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu). `webviewer-plugin-kit` is shaded.
