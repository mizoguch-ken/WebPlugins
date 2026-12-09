# WebPlugins Db

Synchronous JDBC database plug-in for `WebViewer` (`window.db`), featuring isolated popups, driver path sandboxing, parameterized queries, and typed JSON output.
`WebViewer` 向けの同期 JDBC データベースプラグインです（JavaScript グローバル名: `window.db`）。ドライバ JAR のサンドボックス読み込み・パラメータバインド・型付き JSON 出力・メタデータ照会をサポートします。

---

## Overview / 概要

* **Db** (`Db.jar` in `web/plugins/`) loads JDBC 4+ driver JARs via an isolated `URLClassLoader`, manages connections and transactions, and executes plain or `?`-parameterized SQL returning JSON arrays. It exposes **25 methods** on `window.db` through an isolated **`JsApi` facade** (host lifecycle internals remain private) and uses **`PopupPolicy.ISOLATED`**.

---

## Installation & Host Lifecycle / 導入とライフサイクル

1. Copy `Db/target/Db.jar` into `<appDir>/web/plugins/Db.jar` (`slf4j-api 2.0.19` and `webviewer-plugin-kit` are shaded; `Gson 2.14.0` and `PluginApi` are provided by host `WebViewer`).
2. Place JDBC 4+ driver JAR(s) inside **`<appDir>/web/plugins/lib/`** (for example `<appDir>/web/plugins/lib/postgresql.jar`) — by default `Db` restricts driver JAR loading to `web/plugins/lib/`. *(Host `WebViewer` does not auto-scan `web/plugins/lib/`; pass `'plugins/lib/postgresql.jar'` explicitly to `db.connect(...)` or `db.connectWithLibraries(...)`.)*
3. On navigation away or shutdown, DecoTofu calls `close()` to close active connections and driver classloaders automatically (`PopupPolicy.ISOLATED` gives popups their own independent DB handle).

---

## Usage / 使い方

> [!IMPORTANT]
> Paths resolve relative to `webPath()` (`<appDir>/web/`). Pass **`'plugins/lib/postgresql.jar'`** (or `'~/plugins/lib/postgresql.jar'`), **not** `'./web/plugins/lib/...'`. By default, only `.jar` files under `<appDir>/web/plugins/lib/` from a trusted **local `file://` origin** are permitted.

```javascript
function setup() {
    try {
        var ok = db.connect("plugins/lib/postgresql.jar", "jdbc:postgresql://localhost:5432/mydb", "user", "pass");
        if (ok === true) {
            db.setQueryTimeout(10);
            db.setMaxRows(500);

            // String values (queryParams) or native JSON types (queryParamsTyped)
            var rows = JSON.parse(db.queryParamsTyped(
                "SELECT id, name, qty, active FROM items WHERE qty >= ?",
                JSON.stringify([10])
            ));
            console.log("Tables:", JSON.parse(db.getTables()));

            db.setAutoCommit(false);
            db.updateParams("UPDATE items SET qty = ? WHERE id = ?", JSON.stringify([20, 1]));
            db.commit();
        }
        console.log("DB status:", JSON.parse(db.status()));
    } catch (e) {
        console.error("SQL error:", e, db.lastError());
        if (db.isConnected()) {
            db.rollback();
        }
    } finally {
        db.close();
    }
}
```

### Multi-JAR Drivers (e.g. Oracle `ojdbc10.jar` + `orai18n.jar`) / 複数 JAR 読込
```javascript
db.connectWithLibraries(
    JSON.stringify(["plugins/lib/ojdbc10.jar", "plugins/lib/orai18n.jar"]),
    "jdbc:oracle:thin:@localhost:1521:orcl",
    "user",
    "pass"
);
```

---

## Function Reference / 関数リファレンス (25 `JsApi` methods)

| Signature / シグネチャ | Return & Behavior / 戻り値・仕様 |
| :--- | :--- |
| `void db.licenses()` | Opens localized non-modal `LicenseDialog` displaying `licenses.txt`. / ライセンスダイアログを開きます。 |
| `String db.lastError()` | Returns most recent logged error string, or `null`. / 直近のエラーメッセージを返します。 |
| `String db.status()` | Returns JSON `{"connected", "autoCommit", "queryTimeout", "maxRows", "lastError"}`.<br>接続状態・設定・エラーを JSON で返します。 |
| `Boolean db.connect(String libraryPath, String url, String user, String pass)` *(throws URL/Class/SQL)* | Closes prior session, validates origin & driver path under `web/plugins/lib/` (`SandboxPath`), loads `java.sql.Driver` via `ServiceLoader`, and connects. **Returns**: `true` connected, `false` driver rejected URL, `null` invalid/disallowed/missing path/origin.<br>単一 JDBC JAR を読み込んで接続します（成功 `true`、URL 非対応 `false`、拒否・不正時 `null`）。 |
| `Boolean db.connectWithLibraries(String libraryPathsJson, String url, String user, String pass)` | Same loading a JSON array of sandboxed JAR paths into a single `URLClassLoader`.<br>複数 JDBC JAR（配列 JSON）を単一ローダーで読み込み接続します。 |
| `Boolean db.disconnect()` | Closes active connection/classloader cleanly (retains query timeout & max rows).<br>現在の接続とクラスローダーを閉じます。 |
| `Boolean db.isConnected()` | `true` if open (`conn != null && !conn.isClosed()`). / 接続中なら `true` を返します。 |
| `Boolean db.ping()` | Checks `!conn.isClosed() && conn.isValid(max(1, queryTimeout or 5))`. / 接続疎通を確認します。 |
| `Boolean db.setAutoCommit(Boolean)` / `Boolean getAutoCommit()` | Gets/sets JDBC auto-commit mode (`getAutoCommit` returns `null` when disconnected).<br>自動コミット設定を取得・変更します。 |
| `Boolean db.commit()` / `Boolean rollback()` | Commits or rolls back transaction (`false` if disconnected). / トランザクションをコミット・ロールバックします。 |
| `Boolean db.setQueryTimeout(Integer seconds)` / `Integer getQueryTimeout()` | Persists statement timeout in seconds (`0` = unlimited, `< 0` returns `false`). / クエリタイムアウト秒を設定・取得します。 |
| `Boolean db.setMaxRows(Integer maxRows)` / `Integer getMaxRows()` | Persists statement max row cap (`0` = unlimited, `< 0` returns `false`). / 最大取得行数を設定・取得します。 |
| `String db.query(String sql)` / `String queryParams(String sql, String paramsJson)` *(throws `SQLException`)* | Executes query returning JSON array `[{col: "str"|null}]` (`null` on null/invalid input or disconnected; `"[]"` if 0 rows).<br>文字列変換 JSON 配列で結果を返します。 |
| `String db.queryTyped(String sql)` / `String queryParamsTyped(String sql, String paramsJson)` *(throws `SQLException`)* | Executes query preserving JSON native types: `null` → `null`, `Boolean` → boolean, finite `Number` → number, `byte[]` → Base64 string, others → string.<br>SQL 型を JSON ネイティブ型（数値・真偽・Base64）として返します。 |
| `Integer db.update(String sql)` / `Integer updateParams(String sql, String paramsJson)` *(throws `SQLException`)* | Executes `INSERT`/`UPDATE`/`DELETE`/DDL returning affected row count (or `null` if invalid/disconnected).<br>更新系 SQL を実行し更新行数を返します。 |
| `String db.getTables()` *(throws `SQLException`)* | Lists visible tables/views as JSON array `[{"catalog", "schema", "name", "type"}]` (`null` if disconnected).<br>テーブル／ビュー一覧 JSON を返します。 |
| `String db.getColumns(String table)` *(throws `SQLException`)* | Lists columns (`schema.table` or `table`) as JSON `[{"name", "typeName", "sqlType", "size", "nullable", "ordinal"}]`.<br>指定テーブルのカラムメタデータ一覧を JSON で返します。 |
| `void db.close()` | Idempotently closes `Connection` and driver `URLClassLoader`. / 接続とクラスローダーを解放します。 |

---

## Query JSON Schema & Parameter Binding / JSON 出力とパラメータバインド仕様

* **`query*` Column Naming**: Preserves SQL `SELECT` order (`LinkedHashMap`) using `getColumnLabel(i)` (honoring SQL aliases) and explicit JSON `null` (`serializeNulls()`).
* **`*Params*` Type Mapping (`paramsJson` array)**: JSON `null` → `setNull(Types.NULL)`, `boolean` → `setBoolean`, `string` → `setString`, integer → `setInt`/`setLong`/`setBigDecimal`, finite float → `setDouble` (else `setBigDecimal`), object/array → JSON string.

---

## Security & Constraints / セキュリティと制約

* **Driver Path Isolation (`web/plugins/lib/`)**: Only `.jar` files under `<appDir>/web/plugins/lib/` can be loaded by default, preventing writable paths (used by `File`/`Ftp`/`Jasper`/`Printer`/`WebAuto`) from staging arbitrary code. Pass `-Ddecotofu.db.allowAnyWebDriverPath=true` only for legacy layouts under `web/`.
* **Local-Origin Gate & Navigation Reset**: Remote HTTP(S) origins cannot call `connect*` unless `-Ddecotofu.db.allowRemoteOrigin=true` is set. Navigating away or failing page load automatically disconnects and resets limits; popup windows receive `PopupPolicy.ISOLATED` instances.

---

## Requirements, Build & Licenses / 要件・ビルド・ライセンス

* **Requirements**: JDK 21+ (with JavaFX), Maven 3.8+, JDBC 4+ driver JAR under `<appDir>/web/plugins/lib/`.

```bash
mvn -B -pl Db -am package
mvn -B -pl Db -am test
```

* Deliverable: `Db/target/Db.jar`.
* **Licenses**: `db.licenses()` displays `licenses.txt`: **Gson** (`Apache-2.0`, `<scope>provided</scope>` from DecoTofu) and **SLF4J** (`MIT`, `2.0.19` shaded).
