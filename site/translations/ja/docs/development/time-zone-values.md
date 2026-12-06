# タイムゾーンの値 {#time-zone-values}

[開発指標](README.md)

更新日: 2026-11-20。

## 現在の動作 {#current-behavior}

`TIME WITH TIME ZONE` および `TIMESTAMP WITH TIME ZONE` の値は、`java.time.OffsetTime` および `java.time.OffsetDateTime` として保持され、`DataType.TIME_WITH_TIMEZONE` および `DataType.TIMESTAMP_WITH_TIMEZONE` のデフォルト クラスと一致します。

- `JavaTimeJdbcTypeHandler` は、`ResultSet#getObject(int, Class)` を読み取り、`java.time` 値を JDBC タイプ番号とバインドします。オフセットと小数秒は、JDBC 往復後に残ります。
- 行ごとのフォールバックはありません。ドライバーが `getObject(int, Class)` を通じてクラスを読み取ることができないDialectは、そのデータ型のハンドラーを置き換えます (DuckDB はすでに独自のハンドラーを使用しています)。
- テキスト出力では、`2026-11-20 12:34:56.1234 +05:30` や `12:34:56.1234 +05:30` など、ゼロ以外の小数点以下の桁とオフセットが保持されます。 UTC は、共有オフセット コンバーターの規則に従って、`Z` として記述されます。テキスト出力は、SQL リテラルにも使用されます。
- `java.sql.Timestamp`、`LocalDateTime`、またはオフセットのないテキストなど、ゾーン情報のない値は、JVM の既定のタイムゾーンを受け取ります。 UTC は固定ではないため、JVM の設定でゾーンを変更できます。

以前は、共有ハンドラーはこれらの値を `java.sql.Timestamp` および `java.sql.Time` に変換し、オフセット (および `TIME` のミリ秒未満の桁) を失いました。これは、共有タイプ (Firebird 4.0+、PostgreSQL、Oracle、SQL Server、H2、HSQLDB) を使用するすべてのDialectに影響しました。

## メモ: ZonedDateTime {#memo-zoneddatetime}

`OffsetDateTime` はインスタントとそのオフセットを保持しますが、領域は保持しません。 Firebird 4.0+ および Oracle は、読み取り時に `+09:00` などのオフセットに縮小される領域 (`Asia/Tokyo`) を格納できます。これが選択されたのは、JDBC 4.2 では、これらのタイプに対して `OffsetTime` と `OffsetDateTime` のみが標準化されており、`ZonedDateTime` のドライバー サポートが異なるためです。

今後のJDBC仕様または対象のドライバー（Jaybird、ojdbc）が、`getObject(int, Class)`と`setObject`を通じて一貫して対応するようになった場合に、`ZonedDateTime`の採用を再検討してください。変更には次の対応が必要です。

- `TIMESTAMP WITH TIME ZONE` の値クラスとしての `ZonedDateTime`、または地域を格納するDialectのDialectごとのハンドラー
- オフセットに加えて領域(`[Asia/Tokyo]`)を書き込むテキスト形式
- 領域を復元できない、オフセットのみを保存するDialectの決定
- リージョン値の実際のエンジンのラウンドトリップ テスト

## 残りの検証 {#remaining-verification}

各ドライバーの `getObject(int, Class)` を介した実際のエンジンの往復は、Firebird、PostgreSQL、Oracle、SQL Server、および H2 に対しては実行されていません。各データベースがタイム ゾーン リテラルで `Z` を受け入れるかどうかも検証されていません。この動作は変更以前のものです。共有テストは、テキスト変換、ハンドラー呼び出し、および HSQLDB メモリ内ラウンドトリップを対象としています。
