# Parquet データ ファイル {#parquet-data-files}

Parquet は、`ExportDataCommand`、`ImportDataCommand`、`TableFileReader`、`ConvertDataCommand`、およびそれらの既存の Gradle タスクによってサポートされます。エクスポート/変換には `outputFileType = 'PARQUET'` を使用します。インポートでは、`.parquet` ファイルが自動的に認識されます。各ファイルには 1 つのフラット テーブルが含まれています。

```groovy
import com.sqlapp.gradle.plugins.ConvertDataTask

tasks.register('toParquet', ConvertDataTask) {
    directory = layout.projectDirectory.dir('data/input')
    outputDirectory = layout.buildDirectory.dir('data/parquet')
    outputFileType = 'PARQUET'
    recursive = false
    removeOriginalFile = false
}
```

`./gradlew toParquet` を実行します。データベース行をエクスポートするには、既存の `ExportDataTask` 接続とテーブル選択設定を同じ `outputFileType` で使用します。インポートするには、ファイルと対象のターゲット データベースを含むディレクトリを指定して `ImportDataTask` を使用します。既存のバッチ、コミット、ロールバック、変換、および SQL 生成ポリシーは引き続き適用されます。インポートは、テーブル全体または設定されたコミット間隔にわたって自動的にアトミックな操作ではありません。

Java 呼び出し元の場合は、コマンドで `DataFormat.PARQUET` を設定します。共有エントリ ポイントは `ParquetTableIO.write(path, table)` および `FileRowIteratorFactory.create(path)` で、`table.setRowIteratorHandler(...)` とともにインストールされます。終了前に停止する場合は、閉じることができるイテレータを明示的に閉じます。コマンドは実行失敗時にリーダーを閉じます。

## 種類と安全性 {#types-and-safety}

共有 Schema モデルは、出力列タイプを提供します。型指定された空のテーブルは列を保持します。 Schema を使用しない変換の場合、既存のテキスト リーダーはデータから列を推測します。 CSV は通常、テキスト列を提供します。最初の行では、すべての列とその型を確立する必要があります。追加の列や型の変更は、省略されたり強制されたりするのではなく、拒否されます。信頼性の高い数値/日付変換を行うには、型指定されたテーブル Schema XML を変換するか、データベースから直接エクスポートします。空の型なし入力および型なしのすべての NULL 列には、明示的な Schema 型が必要です。

 | Schema値 | Parquet 表現 | 
|---|---|
 | BOOLEAN / BIT | BOOLEAN | 
 | TINYINT / SMALLINT / INT | 整数論理注釈付きの署名付き INT32 | 
 | BIGINT | INT64 | 
 | REAL | FLOAT | 
 | FLOAT / DOUBLE | DOUBLE | 
 | Characterタイプ | UTF-8 STRING;値はテキストである必要があります | 
 | バイナリ型 | BINARY;値はバイト配列である必要があります | 
 | DECIMAL / NUMERIC | 明示的な精度とスケールを備えた BINARY DECIMAL | 
 | DATE | エポック日 DATE | 
 | TIME | ローカル TIME(NANOS);小数入力 TIME は、Schema TIME 値を保持できないため拒否されます。 | 
 | TIMESTAMP / DATETIME | ローカル TIMESTAMP(NANOS)、チェックされた署名付き INT64 範囲 (約 1677 ～ 2262) | 

NULL、空のテキストと空のバイナリは区別されたままです。出力フィールドはオプションです。 Parquet は、データベース制約または元のベンダー タイプ宣言の Schema XML を置き換えません。リーダーは既存のターゲット列定義を保持し、大文字と小文字を区別しない一意の名前の前に正確な名前を解決し、欠落、あいまい、互換性のない、または重複したマッピングを拒否します。 10 進数、テキスト/バイナリの長さ、およびタイムスタンプの精度チェックにより、ターゲット列の損失が拒否されます。サポートされていない値または無効な値は、サイレントに文字列に変換されずに失敗します。

リーダーは、10 進数 INT32/INT64/バイナリ エンコーディングおよびローカル タイム/タイムスタンプ MILLIS/MICROS/NANOS を含む、サポートされているフラット Parquet 物理/論理タイプを受け入れます。ネスト/繰り返し列、符号なし整数注釈、INT96、タイムゾーン調整された時間値、およびその他の論理/ベンダー タイプはサポートされていません。タイムゾーンは推測されません。バイナリ ファイルには、Reader や任意の InputStream ではなく、シーク可能なローカル ファイル/パス入力が必要です。ゼロバイトのファイルは無効な Parquet です。

出力では、16 MiB 行グループしきい値を持つ非圧縮 Parquet を使用します。行は段階的に処理されますが、バッファリングは行の幅と辞書のサイズにも依存します。しきい値はメモリのハード制限ではありません。既存の JSON/Excel 入力リーダーは、データを個別に具体化できます。ライターは、サポートされている場合はアトミック置換を使用して、一時ファイル経由で宛先を置き換える前に正常に終了します。失敗した場合は、以前の宛先が保持されます。変換時のソースの削除は、置き換えが成功した後にのみ行われます。

## 依存関係とスコープ {#dependencies-and-scope}

`sqlapp-core` は内部的に Parquet Java 1.17.0 を使用し、参照されるランタイム クラスには Hadoop 共通および MapReduce クライアント コア 3.4.2 を使用します。これらの依存関係は、コマンド/プラグインのランタイム コンシューマーによって継承されます。これにより、配布サイズが追加されます。ローカル読み取り/書き込みは `PlainParquetConfiguration` を使用します。 Hadoop の推移的な Woodstox/StAX2 プロバイダーと SLF4J バインディングは除外されるため、Parquet を追加しても、アプリケーションの XML パーサーやロギング バインディングは置き換えられません。 Avro モデルや新しい sqlapp モジュールの依存関係は導入されません。パブリック メソッド シグネチャは、Parquet/Hadoop 型ではなく、sqlapp/JDK 型を公開します。既存の形式、デフォルト、および Schema XML は変更されません。

これは通常のファイル I/O です。 CSV 転送パッケージ、そのマニフェスト、再起動/レビュー プロトコル、および Swing 転送画面が Parquet サポートを受けないことを確認しました。クラウド ストア、パーティション データセット、追加、暗号化、圧縮構成、述語プッシュダウンは、この初期実装の範囲外です。

## 検証 {#verification}

最初にコア テストを実行し、次に直接関連するコマンドと Gradle テストを実行します。

```text
./gradlew :sqlapp-core:test
./gradlew :sqlapp-command:test --tests '*ParquetCommandsTest' --tests '*ConvertDataCommandTest' --tests '*ImportFileReadingTest'
./gradlew :sqlapp-gradle-plugin:test --tests '*ParquetDataTaskTest'
```

コマンド テストでは、埋め込み HSQLDB データベースを使用します。外部データベースは必要ありません。標準の論理エンコード フィクスチャは、sqlapp 固有のメタデータを使用せずに、Parquet Java のテスト サンプル ライターを使用します。 Spark/PyArrow の相互運用性と大きなファイルのパフォーマンスには、個別の検証が必要です。
