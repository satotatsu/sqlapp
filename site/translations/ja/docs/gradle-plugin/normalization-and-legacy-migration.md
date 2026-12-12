# 正規化およびレガシー移行タスク Gradle タスク {#normalization-and-legacy-migration-gradle-tasks}

このページは、`com.sqlapp.db` によって登録された正規化タスクとレガシー移行タスクのプロパティ リファレンスです。 sqlapp Schema XML モデルは、タスク間で渡される正規表現です。

## 推奨されるワークフロー {#recommended-workflow}

```text
PL/I declaration or COBOL copybook
  -> pliSchemaImport / cobolSchemaImport
  -> Schema XML and migration mapping
  -> generateNormalizationPlan
  -> reviewed normalization rules
  -> columnRuleTransform / firstNormalForm
  -> normalized Schema XML and updated mapping
  -> generateLegacyMigrationContract
  -> generatePliCsvExtractor
  -> generateLegacyRdbLoader
  -> loadLegacyHierarchy
```

すべてのプロジェクトにすべての段階が必要なわけではありません。たとえば、既存の Schema XML は `generateNormalizationPlan` で開始でき、CSV 抽出はコントラクトとローダーを使用したまま sqlapp の外部で実装できます。

## `generateNormalizationPlan` {#generatenormalizationplan}

人間によるレビューまたは AI レビュー用の正規化候補を含む YAML ファイルを生成します。また、Schema XML のプレビューを生成して、HTML の前後のドキュメントと ER の図を比較することもできます。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `targetFile` | `RegularFileProperty` | はい | — | ソース Schema XML | 
 | `migrationMappingFile` | `RegularFileProperty` | no | — | 既存の移行マッピングを拡張する | 
 | `foreignKeyDefinitionDirectory` | `DirectoryProperty` | no | — | 論理的な親子関係を認識するために使用される外部仮想 FK 定義 | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | 出力ディレクトリの計画とプレビュー | 
 | `minimumColumnCount` | `Property<Integer>` | はい | `2` | 候補とみなされる最小繰り返し列数 | 
 | `variableCharacterMinimumLength` | `Property<Long>` | はい | `20` | タイプの推奨事項で使用される Character-長さのしきい値 | 
 | `previewSchemaEnabled` | `Property<Boolean>` | はい | `true` | プレビューの生成 Schema XML | 
 | `locale` | `Property<String>` | はい | JVM ロケール | レビューの質問に使用される言語タグ (`ja` や `en` など) | 

## `columnRuleTransform` {#columnruletransform}

検討した YAML 列変換ルールを Schema XML に適用します。これにより変更されるのはスキーマのメタデータのみです。データ変換は移行プロセスに属します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `targetFile` | `RegularFileProperty` | はい | — | ソース Schema XML | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | 変換された Schema XML ディレクトリ | 
 | `rulesFile` | `RegularFileProperty` | はい | — | YAML 変換ルールを確認しました | 
 | `migrationMappingEnabled` | `Property<Boolean>` | はい | `true` | 移行マッピングの生成または更新 | 
 | `migrationMappingDirectory` | `DirectoryProperty` | no | コマンドのデフォルト | マッピング出力ディレクトリ | 
 | `migrationMappingFileName` | `Property<String>` | no | コマンドのデフォルト | マッピング出力ファイル名 | 
 | `migrationMappingFile` | `RegularFileProperty` | no | — | 既存の移行マッピング | 

## `firstNormalForm` {#firstnormalform}

繰り返し列クラスターを子テーブルに分割します。複合主キーを代理キーに置き換えることもできます。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `targetFile` | `RegularFileProperty` | はい | — | ソース Schema XML | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | 正規化された Schema XML ディレクトリ | 
 | `foreignKeyDefinitionDirectory` | `DirectoryProperty` | no | — | 正規化前にロードする外部仮想 FK 定義 | 
 | `minimumColumnCount` | `Property<Integer>` | はい | `2` | 繰り返し列クラスターのしきい値 | 
 | `migrationMappingEnabled` | `Property<Boolean>` | はい | `true` | 移行マッピングの生成または更新 | 
 | `convertCompositePrimaryKey` | `Property<Boolean>` | はい | `false` | 複合主キーを代理キーに変換する | 
 | `surrogateKeyGenerationType` | `Property<SurrogateKeyGenerationType>` | はい | `IDENTITY` | サロゲートキー生成モード。 `IDENTITY` または `SEQUENCE` | 
 | `migrationMappingDirectory` | `DirectoryProperty` | no | コマンドのデフォルト | マッピング出力ディレクトリ | 
 | `migrationMappingFileName` | `Property<String>` | no | コマンドのデフォルト | マッピング出力ファイル名 | 
 | `migrationMappingFile` | `RegularFileProperty` | no | — | 既存の移行マッピング | 

変換された仮想関係は、正規化された Schema XML に書き込まれます。正規化された XML からドキュメントを生成するときに、元の正規化前の仮想 FK 定義を再度適用しないでください。

高度な名前付けおよびデータ型戦略は、タスク プロパティとして公開される Java/Groovy クロージャです。

 | プロパティ | 関数の引数 | 大会 | 
|---|---|---|
 | `childKeyColumnNameStrategy` | 子テーブル | `ROW_NO` | 
 | `childTableNameStrategy` | ソーステーブル、クラスタ番号 | `<table>_DETAIL_<cluster-number>` | 
 | `surrogatePrimaryKeyColumnNameStrategy` | テーブル | `ID` | 
 | `surrogatePrimaryKeyDataTypeStrategy` | テーブル | `INT` | 
 | `surrogateForeignKeyColumnNameStrategy` | 参照されるテーブル名、元の列名 | `PARENT_ID` | 
 | `surrogateSequenceNameStrategy` | テーブル | `SEQ_<table>` | 

これらのクロージャーは、Gradle の最新チェックのために内部としてマークされています。戦略を置き換えるビルドでは、結果のスキーマを新しく生成された成果物として扱い、移行マッピングを確認する必要があります。

## `pliSchemaImport` {#plischemaimport}

PL/I インポート構成によって選択されたレベル宣言を解析し、Schema XML および初期移行マッピングを出力します。選択した各レベルの 1 構造はルート テーブルになります。非配列グループはテーブルにフラット化されます。各配列は、親の主キーを継承し、1 から始まるオカレンス列を追加する子テーブルになります。 `2 SCORES(5) FIXED DEC(5,2)` などのスカラー配列は、値列が 1 つある子テーブルになります。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `targetFile` | `RegularFileProperty` | はい | — | PL/I ソースファイル | 
 | `configurationFile` | `RegularFileProperty` | はい | — | インポート範囲と階層構成 | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | Schema XML 出力ディレクトリ | 
 | `encoding` | `Property<String>` | はい | `UTF-8` | PL/I ソースエンコーディング | 
 | `outputFileName` | `Property<String>` | no | コマンドのデフォルト | Schema XML ファイル名 | 
 | `migrationMappingEnabled` | `Property<Boolean>` | はい | `true` | 初期移行マッピングを生成する | 
 | `migrationMappingDirectory` | `DirectoryProperty` | no | コマンドのデフォルト | マッピング出力ディレクトリ | 
 | `migrationMappingFileName` | `Property<String>` | no | コマンドのデフォルト | マッピング出力ファイル名 | 

### 設定のインポート {#import-configuration}

最小構成では、各ルート テーブルのスキーマと主キーに名前を付けます。

```yaml
schemaName: COMPANY
structures:
  - name: COMPANY_MASTER
    primaryKey: [COMPANY_ID]
```

宣言名、項目パス、および主キー列は、大文字と小文字を区別せずに照合されます。項目パスは、`COMPANY_MASTER.DEPARTMENT_GROUP.EMPLOYEE_LIST` のように、レベル 1 名からドットで区切られます。構成内のすべての名前とパスがソースに存在する必要があります。不明なエントリはエラーです。

 | キー | デフォルト | 説明 | 
|---|---|---|
 | `formatVersion` | `1` | 設定フォーマットのバージョン | 
 | `schemaName` | 必須 | ターゲットスキーマ名 | 
 | `structures[].name` | 必須 | レベル-1宣言名 | 
 | `structures[].tableName` | 宣言名 | ルートテーブル名 | 
 | `structures[].primaryKey` | 必須 | ルートテーブルの主キー列 | 
 | `includeDeclarations` | すべて`structures`で | インポートする宣言。それぞれに `structures` エントリが必要です | 
 | `excludeDeclarations` | なし | スキップする宣言 | 
 | `excludeItems` | なし | アイテムパスはインポートされません。ストレージは依然としてオフセットとしてカウントされます | 
 | `columnNames` | アイテム名 | スカラー項目パスごとの列名 (フラット化された名前の競合を解決するためなど) | 
 | `generatedTableNames` | 配列名 | 配列項目パスごとのテーブル名 | 
 | `occurrenceColumnNames` | パターン | 配列項目パスごとの出現列名 | 
 | `occurrenceColumnNamePattern` | `${groupName}_NO` | `${groupName}` は配列名、`${tableName}` は生成されたテーブル名です。 | 
 | `prefixGroupRemarks` | `true` | 列のコメントの前に配列以外のグループのコメントを付ける | 
 | `commentPlacement` | `AUTO` | `AUTO`、`TRAILING`、または `LEADING`;以下を参照してください | 
 | `margins` | 全行 | `[left, right]` ソース列。たとえば、シーケンス番号を持つソースの場合は `[2, 72]` | 
 | `bit1AsBoolean` | `true` | `BIT(1)` を `BINARY(1)` ではなく `BOOLEAN` にマップします | 

コメントは表と列の注釈になります。 `AUTO`では、項目が終了した行から始まるコメントはその項目に属し、それ以外のコメントは空行で区切らない限り次の項目に属するため、ファイルバナーは付きません。 `TRAILING` は前の項目に、`LEADING` は次の項目にコメントを付けます。アイテム内のコメントは常にそのアイテムに属します。

サポートされているデータ属性とその既定の列タイプ:

 | PL/I | 列の種類 | 
|---|---|
 | `CHAR(n)` / `CHAR(n) VARYING` / `VARYINGZ` | `CHAR(n)` / `VARCHAR(n)` | 
 | `GRAPHIC(n)`、`WIDECHAR(n)` (オプションで変化) | `NCHAR(n)` / `NVARCHAR(n)` | 
 | `BIT(1)` / `BIT(n)` | `BOOLEAN` / `BINARY(ceil(n/8))` | 
 | `FIXED BIN(p)` (`SIGNED`/`UNSIGNED`) | 値の範囲による `SMALLINT`、`INT`、`BIGINT` または `DECIMAL(20)` | 
 | `FIXED DEC(p,q)` | `DECIMAL(p,q)`; `q < 0`の場合は`DECIMAL(p-q,0)`、`q > p`の場合は`DECIMAL(q,q)` | 
 | `FLOAT BIN(p)` / `FLOAT DEC(p)` | `REAL` (ショート) または `DOUBLE` (ロング) | 
 | `PIC` 数値画像 | `DECIMAL(digits, digits after V)` | 
 | `PIC` キャラ絵（`X`、`A`、`9`） | `CHAR(n)` | 

属性は任意の順序で表示でき (`BIN FIXED(31)`)、PL/I デフォルトが適用されます (`FIXED` のみが `FIXED DEC(5)`、`FIXED BIN` が `FIXED BIN(15)`)。 `BASED`、`STATIC`、`INIT`、`DEFINED` などのストレージ属性と初期化属性は無視されます。名前のない `*` 項目はインポートされませんが、ストレージを占有します。配列では、`(n)`、`(lower:upper)`、または `DIM(...)` を使用できます。下限はマッピングに記録されます。 `%INCLUDE` は展開されず、警告として報告されます。他の非宣言ステートメントはスキップされます。

`POINTER`、`LIKE`、`UNION`、`REFER`、多次元配列、スケーリングされた `FIXED BIN(p,q)`、拡張 `FLOAT`、`BIT VARYING` など、列にできない項目はインポート時にエラーになります。必要ない場合は、`excludeItems` を使用して除外します。レベル 1 配列は拒否されます。代わりに、配列を含むレベル 1 構造体を宣言します。

移行マッピングでは、各列の `conversion.storage` (バイト単位の `offset` および `length`、さらにビット データの `bitOffset` および `bitLength`)、ルート テーブルの `details.storage.recordLength`、および `details.occurrence` の下に各アレイの `offset` および `elementLength` の下にソース ストレージ レイアウトが記録されます。オフセットは、レコード、または配列内の項目の 1 つの配列要素に対して相対的です。これらは、すべての項目がバイトまたはビットにアラインされている場合にのみ計算されます。これは、`UNALIGNED` 構造、および文字、画像、および `FIXED DEC` データの構造に当てはまります。 `UNALIGNED` のない `FIXED BIN` や `FLOAT` など、ハーフワード以上のアライメントが必要な項目は、コンパイラーの構造マッピングによって配置されます。インポートではオフセットが省略され、警告が追加されます。その場合は、コンパイラ `AGGREGATE` リストからオフセットを取得します。

## `cobolSchemaImport` {#cobolschemaimport}

COBOL コピーブックを解析し、Schema XML および移行マッピングを出力します。マッピングでは、`pliSchemaImport` と同じ場所にストレージ レイアウトが記録されます。各列の `conversion.storage` (バイト単位の `offset` および `length`、`usage`、数値項目の場合は `digits`、`scale`、`signed`、`signPosition`、および `signSeparate`)、ルート テーブルの `details.storage` (`recordLength`、`variableLength`)、および `details.occurrence` の下の各 OCCURS テーブルの `offset`、`length`、`elementLength`、`minimum`、および `dependingOn`。 OCCURS テーブル内のオフセットは 1 つの要素に対して相対的です。 `conversion` には、COBOL の名前、カテゴリ、PICTURE、およびレベル 88 の条件が記録されます。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `targetFile` | `RegularFileProperty` | はい | — | COBOL コピーブック | 
 | `configurationFile` | `RegularFileProperty` | はい | — | 設定のインポート (下記) | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | Schema XML 出力ディレクトリ | 
 | `encoding` | `Property<String>` | はい | `UTF-8` | コピーブックのテキストエンコーディング | 
 | `outputFileName` | `Property<String>` | no | コマンドのデフォルト | Schema XML ファイル名 | 
 | `migrationMappingEnabled` | `Property<Boolean>` | はい | `true` | 初期移行マッピングを生成する | 
 | `migrationMappingDirectory` | `DirectoryProperty` | no | コマンドのデフォルト | マッピング出力ディレクトリ | 
 | `migrationMappingFileName` | `Property<String>` | no | コマンドのデフォルト | マッピング出力ファイル名 | 

構成:

```yaml
formatVersion: 1
schemaName: HOST
sourceFormat: FIXED            # FIXED (columns 7-72) or FREE
replacing:                     # like COPY ... REPLACING ==:PFX:== BY ==CUST==
  ":PFX:": CUST
recordName: CUSTOMER-REC       # for a copybook without a level-01 entry; default: file name
includeRecords: []
excludeRecords: []
records:
  - name: CUSTOMER-REC
    tableName: CUSTOMER        # default: record name with '-' replaced by '_'
    primaryKey: [CUST-ID]      # COBOL or column names
  - name: ORDER-LINE-REC       # detail record that follows its header in the data set
    parent: CUSTOMER-REC       # key: the parent key and a sequence number
    sequenceColumn: LINE_NO    # default: occurrenceColumnNamePattern
  - name: TRAILER-REC          # control record: no table, layout kept for trailerChecks
    control: true
redefines:                     # redefined item (path or name): selected alternative
  BIRTH-DATE: BIRTH-DATE-N
columnNames:                   # item path: column name
  CUSTOMER-REC.ORDERS.ORDER-NO: ORDER_ID
generatedTableNames:           # OCCURS item path: table name
  CUSTOMER-REC.ORDERS: CUSTOMER_ORDER
occurrenceColumnNamePattern: ${groupName}_NO
prefixGroupRemarks: true
```

- 各レコードはテーブルになります。グループ項目はフラット化されます。 COBOL 名は、`-` が `_` に置き換えられた列名になります。 1 つのテーブル内に同じ名前を持つ 2 つの項目は拒否されます。そのうちの 1 つに `columnNames` で名前を付けます。
- レコード数と合計を含むトレーラーなど、`control: true` を含むレコードは、テーブルや契約データセットになりません。そのレイアウトは、`extractCobolCsv` の `trailerChecks` のマッピング (`options.cobolControlRecords`) に保持されます。親にしたり、テーブルを宣言したりすることはできません。
- `parent` のレコード (ヘッダーおよび詳細レコード) は、親レコードのテーブルの子テーブルになります。これは親キーを継承し、ファイル順に各親レコードの後に 1 から番号が付けられます。 `primaryKey` を宣言してはなりません。
- OCCURS の項目は、PL/I 配列と同様に、親キーとオカレンス番号をキーとする子テーブルになります。
- FILLER 項目はインポートされません。 FILLER グループ内の名前付きアイテムは次のとおりです。
- REDEFINES の場合、`redefines` が別の選択肢を選択しない限り、再定義された項目がインポートされ、再定義された項目が警告として報告されます。
- レベル 88 条件名はマッピングに記録されます。コメントはコメントになります。
- コントラクトではステージング列として使用されるため、マッピングのソース列は列名になります。 COBOL 名は `sourcePath` および `conversion.cobolName` に残ります。
- 何も一致しない構成エントリは拒否されます。

 | PICTURE / USAGE | 列の種類 | ストレージバイト | 
|---|---|---|
 | `X(n)`, `A(n)` | `CHAR(n)` | n | 
 | `N(n)` (NATIONAL), `G(n)` (DISPLAY-1) | `NCHAR(n)` | 2n | 
 | `9(p)V9(s)` DISPLAY | `DECIMAL(p+s,s)` | p+s、+1 と SIGN SEPARATE | 
 | `9(p)V9(s)` COMP-3 / PACKED-DECIMAL | `DECIMAL(p+s,s)` | (p+s)/2+1 | 
 | `9(n)` COMP / COMP-4 / BINARY | `SMALLINT` (n≤4), `INT` (n≤9), `BIGINT` (n≤18) | 2, 4, 8 | 
 | `9(n)` COMP-5 | ストレージの全バイナリ範囲を保持する型 | 2, 4, 8 | 
 | `9(p)V9(s)` COMP、COMP-5 (小数あり) | `DECIMAL(p+s,s)` | 2, 4, 8 | 
 | `9(p)P(n)` / `VP(n)9(p)` | `DECIMAL` (スケーリングされた範囲) | 上記のように | 
 | COMP-1 / COMP-2 | `REAL` / `DOUBLE` | 4 / 8 | 
 | 編集した写真 (`ZZ9.99-`、`99/99/99`) | `CHAR(display length)` 警告あり | ディスプレイの長さ | 

レイアウトが正しく計算されないため拒否されました: SYNCHRONIZED、USAGE POINTER、OCCURS DEPENDING ON の後に他の項目が続くか、別の OCCURS 内にあり、再定義する項目よりも長い再定義項目。レベル 66 RENAMES は警告とともにスキップされます。

`extractCobolCsv` はこのレイアウトでホスト データセットを読み取るため、ホスト上に抽出プログラムは必要ありません。

## `extractCobolCsv` {#extractcobolcsv}

`generatePliCsvExtractor` のホスト プログラムと同様に、バイナリで転送されたホスト データセットを読み取り、コントラクトの CSV ファイルに書き込みます。これは、`cobolSchemaImport` からのマッピングのストレージ レイアウトを使用し、コントラクトが生成されてからマッピングが変更されていないことを確認します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `contractFile` | `RegularFileProperty` | はい | — | `generateLegacyMigrationContract`からの契約 | 
 | `mappingFile` | `RegularFileProperty` | no | 契約の`mappingFile` | ストレージレイアウトを使用した移行マッピング | 
 | `configurationFile` | `RegularFileProperty` | はい | — | 抽出構成（下） | 
 | `dataFile` | `RegularFileProperty` | はい | — | ホストデータセット | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | CSV 出力ディレクトリ | 

```yaml
formatVersion: 1
recordFormat: FIXED            # FIXED, VARIABLE (RDW), VARIABLE_BLOCKED (BDW+RDW), COMPUTED
recordLength: 15               # FIXED; default: the length of a single record type
encoding:
  profile: IBM                 # IBM (JDK charset) or TABLE (conversion table files)
  charset: x-IBM939            # IBM: x-IBM939, x-IBM930, x-IBM1399, x-IBM1390, IBM037, ...
  # profile TABLE, for code sets without a JDK charset such as Fujitsu JEF:
  # singleByteTable: jef-sbcs.txt
  # doubleByteTable: jef-dbcs.txt
  # shiftOut: "28"             # hexadecimal; required for TABLE
  # shiftIn: "29"
  userDefinedCharacters: gaiji.txt   # optional, checked before the code set
  unmappable: ERROR            # or REPLACE (U+FFFD)
floatingPoint: HEXADECIMAL     # COMP-1/COMP-2: IBM hexadecimal, or IEEE
trimTrailingSpaces: true
invalidNumeric: ERROR          # or NULL
blankNumeric: ERROR            # spaces or LOW-VALUES: ERROR, NULL or ZERO
lowValueText: ERROR            # text that is all LOW-VALUES: ERROR or NULL
recordTypes:                   # several record layouts in one data set, checked in order
  - record: HEADER-REC
    when: {offset: 0, length: 1, text: H}
  - record: DETAIL-REC
    when: {offset: 0, hex: C4}
  - record: TRAILER-REC
    expression: "record.text(0, 1) == 'T'"   # MVEL: record, recordNumber
    skip: true                 # recognized but not written
recordTypeResolver: com.example.MyResolver   # CobolRecordTypeResolver, after recordTypes
unknownRecord: ERROR           # or SKIP
trailerChecks:                 # control records imported with control: true
  - record: TRAILER-REC        # needs a recordTypes entry with skip: true
    count: TRAILER-REC.REC-COUNT
    countOf: [DETAIL-REC]      # default: every record that is not a control record
    sums:
      - field: TRAILER-REC.TOTAL-QTY
        of: DETAIL-REC.QTY     # numeric item of a loaded record, outside OCCURS
    required: true             # the data set must end with this trailer
```

- `FIXED` は、レコードごとに `recordLength` バイトを読み取ります。複数のレコードタイプがある場合、各レイアウトがその長さに収まる必要があります。 `VARIABLE` および `VARIABLE_BLOCKED` はレコード記述子のワードを読み取ります。スパンレコード (VS/VBS) は拒否されます。 `SITE RDW` が使用されない限り、FTP バイナリ転送では RDW が削除されます。このようなファイルの場合、`COMPUTED` は、レイアウトと OCCURS DEPENDING ON カウンターから各レコードの長さを導出します。
- JDK には `x-IBM930` と `x-IBM939` がありますが、CCSID 1390/1399 はありません。クラスパス上に `com.ibm.icu:icu4j-charset` がある場合 (たとえば、`buildscript` 依存関係として)、`x-IBM1390` と `x-IBM1399` (`ibm-1390`、`ibm-1399` も) は同じように機能します。 € (X'E1')、𠮟、①などの文字と、930/939 が別の文字にマップされる剝などの往復文字が追加されます。コンバーターは Unicode マッピングが異なります。JDK の 939 は X'43A1' を U+FF5E (～) としてデコードし、ICU の 1399 は U+301C (～) としてデコードします。移行全体に 1 つのコンバータを使用します。
- 変換テーブルには 1 行に 1 つのエントリがあります。ホスト コードは 16 進数 (2 桁はシングルバイト、4 桁は全角) と `U+XXXX` です。 `#` がコメントを開始します。 Fujitsu JEF テーブルは出荷されません。環境の変換テーブルからそれらを構築します。
- ゾーン 10 進数、パック 10 進数、およびバイナリ項目は桁ごとにチェックされます。無効な値または空白の値は、設定で NULL にマップされていない限り、レコード番号と項目パスでの抽出を停止します。
- 詳細レコードは、最新の親レコードから親キーを取得し、各親の後に 1 から番号が付けられます。親レコードの前の詳細はエラーです。 OCCURS DEPENDING ON は、カウンターが保持する数の行を書き込みます。
- トレーラー チェックでは、トレーラーの数と合計が、同じトレーラーの前のレコード以降、またはデータセットの開始以降に読み取られたレコードと比較されるため、同じ構成は最後に 1 つのトレーラーと、グループごとに 1 つのトレーラーに適合します。不一致がある場合、レコード番号による抽出は停止します。 `required: true` では、トレーラーのないデータセット、または最後のトレーラーの後にカウントされたレコードがあるデータセットもエラーになります。 NULL 値 (`blankNumeric` または `invalidNumeric` で許可) は合計に何も追加しません。
- サポートされていません: `NUMBERED_COLUMNS` コントラクト (1NF 正規化された OCCURS) およびレコードの最後の項目ではない OCCURS DEPENDING ON。

## `generateLegacyMigrationContract` {#generatelegacymigrationcontract}

移行マッピングを明示的な CSV 抽出およびロード コントラクトに解決します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `mappingFile` | `RegularFileProperty` | はい | — | 最終的な移行マッピング | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | 契約出力ディレクトリ | 
 | `outputFileName` | `Property<String>` | no | コマンドのデフォルト | 契約ファイル名 | 
 | `encoding` | `Property<String>` | はい | `UTF-8` | CSV エンコード | 
 | `delimiter` | `Property<String>` | はい | `,` | CSV区切り文字 | 
 | `quote` | `Property<String>` | はい | `"` | CSV 引用符文字 | 
 | `nullValue` | `Property<String>` | はい | 空の文字列 | null の CSV 表現 | 
 | `header` | `Property<Boolean>` | はい | `true` | CSV ヘッダーを含める | 
 | `recordSeparator` | `Property<String>` | はい | `CRLF` | CSV レコード区切り記号 | 

## `generatePliCsvExtractor` {#generateplicsvextractor}

解決されたコントラクトから PL/I 抽出成果物を生成します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `contractFile` | `RegularFileProperty` | はい | — | 移行契約 | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | 生成された PL/I 成果物 ディレクトリ | 
 | `programName` | `Property<String>` | はい | `SQLAPEXT` | 生成されたPL/Iプログラム名 | 

生成された PL/I は、運用環境で使用する前に、ホスト コンパイラー、ソース レイアウト、エンコーディング、レコード形式、運用標準に照らしてレビューする必要があります。

## `generateLegacyRdbLoader` {#generatelegacyrdbloader}

ステージングされた階層 CSV データの再開可能なロード プランを生成します。ローダーは、sqlapp のスキーマ モデル、SQL 生成、Dialect処理、および `JdbcTreeDataSession` を使用します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `contractFile` | `RegularFileProperty` | はい | — | 移行契約 | 
 | `schemaFile` | `RegularFileProperty` | はい | — | 最終目標 Schema XML | 
 | `outputDirectory` | `DirectoryProperty` | はい | — | ロードプランの出力ディレクトリ | 
 | `tableOperationMode` | `Property<String>` | はい | `INSERT_IGNORE` | ターゲット書き込み操作 | 
 | `rootBatchSize` | `Property<Integer>` | はい | `500` | 1 つの JDBC ツリー バッチで処理されるルート行 | 
 | `commitEveryRootBatches` | `Property<Long>` | はい | `500` | ルート バッチは 1 つのトランザクションとしてコミットされます | 
 | `deleteCommittedRoots` | `Property<Boolean>` | はい | `true` | コミットされたステージング ルートを削除します。それ以外の場合はロード済みとマークします | 
 | `verifyCounts` | `Property<Boolean>` | はい | `true` | `INSERT` を使用すると、各コミットの前にステージングと挿入された行数を検証します | 
 | `stagingTablePrefix` | `Property<String>` | はい | `TMP_` | ステージングテーブルプレフィックス | 
 | `rootCursorStrategy` | `Property<String>` | はい | `DIALECT` | カーソル戦略の選択 | 

Gradle プロパティは、簡潔なビルド スクリプト構成のための文字列のままですが、コマンド境界で解析されて、型指定されたロード プラン列挙型になります。 `tableOperationMode` は、`INSERT`、`INSERT_IGNORE`、`MERGE`、または `REPLACE` を受け入れます。 `rootCursorStrategy` は、`DIALECT`、`HOLD`、または `REOPEN` を受け入れます。 生成された YAML は、それらの安定した enum 名を保存し、読み取り時に不明な値を拒否します。 生成されたトランザクション ポリシーは同じ方法で入力されます。`commitUnit` は `ROOT_BATCH`、`stagingDeleteTiming` は `BEFORE_COMMIT`、`restartUnit` は `ROOT` です。 これらの値はローダーのアトミック リスタート コントラクトを記述し、不明なポリシー名は大まかに解釈されるのではなく拒否されます。 契約およびロード計画フィールドの `action` 値も同様に、共有 `ColumnAction` 列挙型を使用します。 それらの YAML 表現は、`COPY`、`GENERATE`、`DROP` などの安定した名前のままです。不明な名前はロード中に拒否されます。 `ancestorKeys` やフィールド `indexedSources` などのコントラクト コレクション プロパティは、空の場合でも存在する必要があります。 明示的な `null` 値は、後で計画または来歴の比較中に失敗するのではなく、契約境界で拒否されます。 繰り返し列の抽出では、型指定された `occurrenceSourceMode` 値 `NUMBERED_COLUMNS` が使用されます。これは、その安定した名前によってシリアル化され、コントラクトのロード中に不明な名前も拒否されます。 オカレンス系列は 1 つの単位として検証されます。マッピングには、`OCCURRENCE_NUMBER` 変換を含む `GENERATE` 列が 1 つだけ含まれている必要があり、オカレンス設定では同じステージング列とターゲット列に名前を付け、正の最大値を宣言する必要があり、番号付きのすべてのソース列インデックスがその最大値内にある必要があります。 生成されたコントラクトを読み取るときにも同じルールが適用されるため、不完全または矛盾するオカレンス メタデータは抽出またはロード前に拒否されます。 コントラクト CSV `recordSeparator` も入力され、`CRLF` または `LF` のみを受け入れます。 Gradle およびコマンド プロパティは構成境界で文字列のままであり、コントラクトが作成される前に変換されます。 生成されたキー系統レコードは、型指定された `generationType` 値 `IDENTITY` および `SEQUENCE` を使用します。マッピングはこれらの名前を YAML に保持し、不明な値を拒否します。 生成されたキーの系統は 1 つの単位として検証されます。その列はターゲットの主キーの一部であり、`GENERATE` 列マッピングとターゲット データ型が一致する必要があります。 `SEQUENCE` はシーケンス名を必要としますが、`IDENTITY` はシーケンス名を宣言する必要はありません。 マッピング診断には、型指定された重大度、実行可能なコード/メッセージ/アクション、および有効なテーブル マッピング参照 (存在する場合) が必要です。 診断概要の数は、実際の警告、スキップ、およびエラーの収集と比較してチェックされます。 変換履歴は厳密に昇順である必要があります。 最初と最後のフィンガープリントはマッピングのソースとターゲットに一致する必要があり、境界フィンガープリントが記録された隣接するステップが連続チェーンを形成する必要があります。 マッピング ヘッダーには、移行 ID、オフセット ベースの `generatedAt`、ジェネレーター ID、およびソース/ターゲット スキーマ ファイル名とフィンガープリントが必要です。 オプションのソース定義ファイルのエントリにはパスとタイプの両方が必要であるため、不完全な来歴は後の生成ステップではなく、マッピングが読み取られるときに拒否されます。 階層関係は双方向で検証されます。すべての子 `parent` 宣言には、一致する階層関係が 1 つだけ存在する必要があり、すべての階層関係には、対応する子の親宣言が必要です。 親参照ペアは関係データを使用して検証されます。 ソースと解決された親参照のペアは、関係のソースとターゲットのキーのペアと同じ順序で一致する必要があり、構造的には有効でも意味的に異なる結合がコントラクト生成に到達するのを防ぎます。 コントラクトが `mappingFile` および `mappingFingerprint` を記録する場合、検証では、スキップされていないすべてのデータセットとそのソース/ターゲット ID、階層、キー、オカレンス設定、フィールド、および祖先結合がその正確なマッピングに対してチェックされます。 CSV ファイル名とステージングテーブル名は操作上のオーバーライドのままです。マッピングの来歴を保持したまま系統セマンティクスを変更することはできません。 ロードプランのルートでは、`targetForeignKey` または `parentJoinKeys` を宣言してはなりません。これらのプロパティは子データセットに対してのみ有効であり、不正な形式のプランはデータベース接続が開かれる前に拒否されます。
 | `databaseProductName` | `Property<String>` | no | — | オフラインDialect解決に使用される製品 | 
 | `databaseProductMajorVersion` | `Property<Integer>` | はい | `0` | 製品のメジャーバージョン | 
 | `databaseProductMinorVersion` | `Property<Integer>` | はい | `0` | 製品のマイナーバージョン | 
 | `generateRunnerTemplate` | `Property<Boolean>` | はい | `false` | オプションの Java ランナー テンプレートも生成します | 
 | `runnerClassName` | `Property<String>` | はい | `LegacyMigrationLoader` | ランナーテンプレートのクラス名 | 
 | `viewpointsFile` | `RegularFileProperty` | no | — | Schema 視点 YAML | 
 | `viewpointId` | `Property<String>` | no | — | Viewpoint は負荷範囲を制限するために使用されます | 
 | `includeViewpointAncestors` | `Property<Boolean>` | はい | `true` | 必要な階層の祖先を含める | 

コミットごとのルートの数は `rootBatchSize * commitEveryRootBatches` です。実稼働規模のデータを使用して、トランザクション サイズ、JDBC パラメータ制限、ステージング インデックスを検証します。

## `loadLegacyHierarchy` {#loadlegacyhierarchy}

構成されたデータベースに対して生成されたロード プランを実行します。

 | プロパティ | 種類 | 必須 | 大会 | 説明 | 
|---|---|---:|---|---|
 | `loadPlanFile` | `RegularFileProperty` | はい | — | 生成された負荷計画 YAML | 
 | `schemaFile` | `RegularFileProperty` | no | 計画値 | オプションの Schema XML オーバーライド | 
 | `dataSource` | ネストされた `DataSourceExtension` | はい | — | JDBC接続構成 | 

このタスクはデータベース データを変更します。生成されたプランを移行環境に対して実行する前に、使い捨てデータベースに対してテストします。

各ロード データセットは、抽出された非生成フィールドをステージング列からターゲット列にコピーします。ロードステータス列を含む他のステージング列はコピーされません。 2 つのターゲット列にマップされたステージング列は拒否されます。

このタスクは、すべてのデータセットの行数 (読み取られたステージング行、ターゲットに書き込まれた行、および JDBC ドライバーが挿入として報告した行) をログに記録します。

- `tableOperationMode: INSERT` および `verifyCounts: true` (デフォルト) では、各コミットの前に 3 つのカウントが等しくなる必要があります。不一致がある場合、またはバッチ挿入数を報告しない JDBC ドライバーがある場合、ロードが停止され、コミットされていないトランザクションがロールバックされます。以前にコミットされたルート バッチは残り、それらのステージング ルートはすでに完了しているため、それらの後に再実行が続行されます。バッチ挿入カウントのないドライバーの場合のみ、`verifyCounts` を `false` に設定します。
- `INSERT_IGNORE` では、ターゲット行がすでに存在する行は、ロードに失敗するのではなく、警告とともに無視されたものとして報告されます。
- `MERGE` および `REPLACE` は、読み取り行と書き込み行のみをレポートします。
