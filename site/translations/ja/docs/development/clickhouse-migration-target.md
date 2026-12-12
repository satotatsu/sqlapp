# ClickHouse を移行先・移行元とする Schema 変換 {#schema-conversion-with-clickhouse-as-migration-target-and-source}

状態: 実装済み。PostgreSQL 17.9 を移行元とする統合検証は ClickHouse 24.8 と 25.8 で確認済み。起草・改訂: 2026-12-05。

本書はレビュー用に書いた仕様である。ここに記載する型名・設定名・ruleId は
新規 API の提案であり、既存 API の存在を示さない。

## 1. 目的と原則 {#1-purpose-and-principles}

異種 DB から ClickHouse への移行で、PK・制約・索引・パーティションを持つ
普通の表を扱えるようにする。あわせて、ClickHouse を移行元とするときの
`String` 列の扱いを選べるようにする。

- **近似・省略して進むことと、同等性を保証することを混同しない。**
  変換・省略した内容、失われる保証、利用者の判断が必要な事項を区別して報告する。
- **通常の CREATE は厳密なまま。** `ClickHouseCreateTableFactory` は、CHECK 以外の
  制約・`clickhouse.type` のない索引・`partitioning` を今後も例外にする。
  変換は異種 DB 移行の候補 Schema を作る境界でだけ行う。
- **元の Schema を保持する。** 元 Schema は書き換えず、変換後の候補 Schema と
  診断を別に持ち、両方をレビューできるようにする。
- 既存の `compatibilityPolicy`（WARN / ERROR）と既定値移行
  （[Default value migration](default-value-migration.md)）の考え方に合わせる。

## 2. 適用範囲と差し込み位置 {#2-scope-and-insertion-point}

対象は、移行元の製品が ClickHouse 以外で、移行先が ClickHouse の場合とする。
ClickHouse から ClickHouse への移行は、従来どおり読み取った完全な定義を使い、
本仕様の変換を行わない。

`TransferSchemaPreparation.plan` は現在、移行元の表を複製して `remapped` を作り、
FK の付け替え、既定値の変換（`TransferDefaultConversions`）、CHECK の変換
（`TransferCheckConversions`）を行ったあと、移行先 Dialect の SQL Factory で
CREATE を生成している。本仕様の変換は CHECK 変換の後、SQL 生成の前に入れる。

```text
Original Schema (unchanged)
  -> copy, rename, re-target FKs
  -> default value conversion -> CHECK conversion
  -> target table conversion (this specification)   ... candidate Schema + structured diagnostics
  -> existing SQL Factory (strict CREATE)
```

表単位の変換は移行先 Dialect が担当する。提案として、
`Dialect` に既定では何もしない表単位のフックを追加し、ClickHouse がこれを
オーバーライドする（列単位の既存フック `convertColumnForMigration` と同じ考え方）。
製品固有の判断は `sqlapp-core-clickhouse` に置き、設定ファイル・レポート・
transfer への組み込みは `sqlapp-command` に置く。新しいモジュール依存は追加しない。

初版の対象は transfer の候補 Schema 準備（CREATE_MISSING）とする。
assessment の `MigrationTargetDdlGenerator` と APPLY_DIFFERENCES の異種 DB 差分は
後続とする（§7）。

## 3. 既定の変換 {#3-default-conversions}

| 元の定義 | 既定の扱い | 診断の区分 |
|---|---|---|
| PK（全列 NOT NULL） | PK 列の順で `ORDER BY` に変換。ClickHouse の `PRIMARY KEY` は明示しない | 変換＋失われる保証（一意性） |
| PK（NULL 可能な列を含む） | NOT NULL へ勝手に変更しない。`ORDER BY tuple()` にして理由を報告 | 要判断＋失われる保証 |
| UNIQUE 制約・一意索引 | 生成しない | 失われる保証（一意性） |
| FK | 生成しない | 失われる保証（参照整合性） |
| その他の制約（EXCLUDE など） | 生成しない | 失われる保証 |
| CHECK | 既存の CHECK 変換の結果を使う（ClickHouse は INSERT 時に評価する） | 既存の CHECK 変換の診断 |
| 一意でない通常の索引 | 生成しない。補助索引への変換は任意指定（§4） | 変換（省略） |
| パーティション | 生成しない。元の境界から月次・日次を推測しない | 要判断 |
| identity・自動採番の列 | 列は残し、候補から identity 属性を外す。既存値はコピーする | 失われる保証（以後の自動採番） |
| エンジン | `MergeTree` | 診断なし（既定の明示は候補 Schema の specifics で確認できる） |

補足:

- PK の変換結果は候補表の `clickhouse.order_by` に入れ、候補表から PK 制約を外す。
  候補表を通常の CREATE に渡しても厳密なチェックに引っかからない形にする。
- NULL 可能な PK 列は、SQLite・Access など PK 列に NULL を許す移行元で起こりうる。
  `allow_nullable_key` は自動で有効にしない。報告には、列マッピングで明示的に
  NOT NULL にする、または ORDER BY を明示指定する、という対処を示す。
- PK のない表は `ORDER BY tuple()` とする（現在の CREATE の既定と同じ）。
- NULL 可能な PK 以外の列は、従来どおり `Nullable(T)` にする。意味を保つためで、
  本仕様では変更しない。
- 移行元の identity 列は、候補では通常の列（型は列変換の結果）とし、identity 属性を外す。
  現行の `ClickHouseSqlBuilder` は identity を拒否するため、外さないと CREATE できない。
  既存値はそのままコピーするが、移行後の INSERT で値が自動採番されることは保証しないと報告する。
  採番カウンターの同期は ClickHouse 側に対象がないため行わず、その旨も同じ報告に含める。
- シーケンスを参照する既定値（serial の `nextval(...)` など）は、既存の既定値変換の
  経路で扱う。identity 属性を外したことと同じ事実を二重に報告しないよう、同じ列の
  診断は変換 ID で関連付ける。
- `SchemaMode.CREATE_MISSING_WITH_IDENTITY` は ClickHouse が identity 列を
  持たないため、移行先が ClickHouse の場合は設定エラーとする。

### 再開と再試行 {#resume-and-retry}

移行先に一意性がなくなるため、チャンクを再投入しても DB は重複行を拒否しない。
現行の transfer は非トランザクションの移行先への自動チャンク再開・再試行を
無効にしている（`TransferJobPreparationService` の `NON_TRANSACTIONAL_TARGET`）。
本仕様はこの制限を維持し、警告を出して再開を許可する方式は取らない。
重複防止の方式は後続の仕様とする（§7）。

## 4. 任意指定の変換 {#4-optional-conversions}

既定では行わず、設定した場合だけ行う。どちらも近似であり、報告では
「変換」として記録する。失われる保証の報告は取り消さない。

### 補助索引（skip index）への変換 {#conversion-to-secondary-indexes-skip-index}

一意でない、列だけからなる索引だけを、指定した型の skip index に変換する。
一意索引は設定にかかわらず変換せず、常に省略する（`CHMIG004`）。

```yaml
targetConversion:
  clickhouse:
    indexes:
      mode: SKIP_INDEX        # OMIT (default) | SKIP_INDEX
      type: minmax            # e.g. minmax, bloom_filter, set(100)
      granularity: 1
```

- 式索引・部分索引・INCLUDE 付き索引は変換せず、省略として報告する。
- 既存パートへの適用（`MATERIALIZE INDEX`）は行わない。CREATE 時点の表には
  既存パートがないため、初回 CREATE では影響しない。

### パーティション式の明示指定 {#explicit-partition-expressions}

表ごとに、利用者が書いたパーティション式をそのまま使う。sqlapp は推測しない。

```yaml
targetConversion:
  clickhouse:
    tables:
      orders:
        partitionBy: toYYYYMM(order_date)
        orderBy: (customer_id, order_id)   # optional; takes precedence over the PK conversion
```

初版で受け付ける構文と、静的な確認の範囲は次のとおりとする。

| 設定 | 初版で受け付ける形 | 静的な確認 |
|---|---|---|
| `orderBy` | 列名の並び（列名一つ、または `(a, b)` の形）だけ | 各列が候補表に存在するかを確認。存在しなければ設定エラー |
| `partitionBy` | 任意の式（一文・区切り記号なし、既存の SQL 分割器で一文と判定できるもの） | 参照列の存在は判定不能（INDETERMINATE）として記録する |

- 任意式の解析は行わない。`partitionBy` の妥当性は、DB に CREATE を適用した時点で
  初めて確認される。診断には「静的には判定不能」と「DB での適用結果」を別々に記録し、
  静的確認を DB 側の検証の代わりとして扱わない。
- 式の意味（元のパーティション境界と一致するか）は検証しない。
- `orderBy` に式を書きたい場合の対応は後続とする。

## 5. 診断 {#5-diagnostics}

### 区分と既定の重要度 {#categories-and-default-severity}

各診断は次の区分のどれか一つを持つ。一つの元定義から複数の診断が出てよい
（例: PK → ORDER BY は「変換」と「失われる保証」の二件）。
同じ元定義から出た診断は共通の変換 ID で関連付ける。

| 区分 | 意味 | WARN | ERROR（厳密） |
|---|---|---|---|
| `CONVERSION` | 変換・省略した内容 | 続行 | 続行 |
| `LOST_GUARANTEE` | 移行先で保証されなくなる性質 | 続行 | 解析は最後まで行い、計画を適用不可にする |
| `DECISION_REQUIRED` | 利用者の判断が必要な事項 | 続行 | 同上 |

既定値移行と同じく、問題が一件見つかった時点で解析を止めず、全件を集計する。

**適用範囲の限定。** 「全件を解析してから適用不可にする」動作は、本仕様の
`CHMIG` 診断だけに適用する追加仕様である。既存の `compatibilityPolicy` の動作
（`TransferSchemaPreparation.compatibility` が ERROR のとき即時に
`ValidationException` を投げる方式）は一括変更しない。そのため ERROR では、
本仕様の変換より前に実行される既存の検査（`ordinary` によるパーティション表の検査など）が
先に例外を投げ、`CHMIG` の解析まで到達しないことがある。

### 初版の ruleId {#ruleids-of-the-first-release}

ruleId は初版公開後に変更・再利用しない。

| ruleId | 条件 | 区分 |
|---|---|---|
| `CHMIG001` | PK を ORDER BY に変換 | CONVERSION |
| `CHMIG002` | PK の一意性が保証されない | LOST_GUARANTEE |
| `CHMIG003` | NULL 可能な PK 列のため ORDER BY tuple() に退避 | DECISION_REQUIRED |
| `CHMIG004` | UNIQUE 制約・一意索引を省略 | LOST_GUARANTEE |
| `CHMIG005` | FK を省略 | LOST_GUARANTEE |
| `CHMIG006` | その他の制約を省略 | LOST_GUARANTEE |
| `CHMIG007` | 一意でない索引を省略 | CONVERSION |
| `CHMIG008` | 索引を skip index に変換（任意指定） | CONVERSION |
| `CHMIG009` | パーティションを省略 | DECISION_REQUIRED |
| `CHMIG010` | パーティション式・ORDER BY を明示指定どおりに適用（静的確認の結果を併記） | CONVERSION |
| `CHMIG011` | identity 属性を外した（既存値はコピー、以後の自動採番は保証しない） | LOST_GUARANTEE |

各診断には、元・候補の表の構造化 ID、元定義の名前と列、候補での扱い、
理由、推奨対応を持たせる。

### 既存の診断との関係 {#relation-to-existing-diagnostics}

transfer の `Plan` は現在、文字列の `warnings` と、構造化された既定値変換の結果
（`TransferDefaultConversion` の一覧）を持つ。本仕様の診断は、既定値変換と同じく
`Plan` に構造化された一覧として追加し、`warnings` にも同じ内容の文字列を残す
（既存の表示・レポートとの互換のため）。

承認済み・未実装の共通診断契約（[DDL risk diagnostics](ddl-risk-diagnostics-design.md)、
`com.sqlapp.data.diagnostics`）が実装されたら、adapter で変換できるようにする。
本仕様のためにその実装を前倒しはしない。

## 6. ClickHouse の String をテキストとして読む（移行元の設定） {#6-reading-clickhouse-string-as-text-source-setting}

移行先の変換設定とは独立した、移行元側の設定とする。

- **Reader の既定は変えない。** `String` / `FixedString` は従来どおり VARBINARY として
  読み、バイト列を正確に保持する。
- 移行元が ClickHouse の場合、transfer の設定でテキスト扱いを選べる。

```yaml
sourceOptions:
  clickhouse:
    stringType: TEXT          # BINARY (default) | TEXT
```

- 対象は `String`、`Nullable(String)`、`LowCardinality(String)`、
  `LowCardinality(Nullable(String))` とする。`FixedString` は初版では対象外（§8）。
  `Array(String)` など入れ子の中の String はネイティブ型のまま扱い、対象外として報告する。
- 候補 Schema での型は、移行先 Dialect の長さ上限のない文字列型とする。
  データから長さを推測しない。
- **転送は 16 進のまま行い、Java 側で厳密に UTF-8 を復号する。**
  ドライバの文字列取得は不正なバイトを置換しうるため使わない。
  `CodingErrorAction.REPORT` 相当で復号し、不正な UTF-8 は置換も切り捨てもせず
  エラーにする（既存の `ClickHouseScalarConverter` の byte[] 復号と同じ方針）。
- エラーには既定で表・列と、値を含まない行の位置（読み取り順の行番号など）を出す。
  キー値も機密データになりうるため、キー値・値そのものは既定で出力しない。
  キー値の出力は必須にしない。
- この設定は計画の fingerprint に含める。
- 検証（verify）は復号後のテキストと移行先の値を比較する。

## 7. 範囲外（後続） {#7-out-of-scope-later}

- ReplicatedMergeTree、`ON CLUSTER`、MergeTree 以外のエンジンの既定化
- APPLY_DIFFERENCES での異種 DB 差分、assessment の DDL 生成への組み込み
- Nullable 列を減らすなど、性能のための型の調整
- チャンクの再開・再試行時の重複防止方式（対象範囲の削除、`insert_deduplication_token`
  など）。§3 の「再開と再試行」のとおり、初版では再開・再試行を許可しない
- DateTime64 の精度を移行先に引き継ぐ改善（レビュー指摘 5）と、
  タイムゾーンなしの値の解釈（指摘 6）は別の変更として扱う

## 8. 未決事項 {#8-open-questions}

1. **FixedString のテキスト扱い。** 末尾の NUL 埋めを除くかどうかは値の変換に当たる。
   また NUL を含む文字列を拒否する移行先がある。初版では対象外とし、別途決める。

## 9. 必要なテスト {#9-required-tests}

単体テスト（`sqlapp-core-clickhouse` と `sqlapp-command`）:

- §3 の各行の変換と診断（区分・ruleId・関連付け）
- NULL 可能な PK 列での退避と、`allow_nullable_key` を有効にしないこと
- WARN では続行し、ERROR では解析を完了したうえで計画が適用不可になること
- 元 Schema が変更されないこと、候補 Schema を XML で往復できること
- 通常の CREATE が引き続き制約・索引・パーティションを拒否すること
- `CREATE_MISSING_WITH_IDENTITY` が設定エラーになること
- 移行元の identity 列から identity 属性が外れ、`CHMIG011` が出ること
- 移行先が ClickHouse のとき、自動チャンク再開・再試行が無効のままであること
- ERROR で、`CHMIG` 診断は全件集計後に適用不可となり、既存の検査は従来どおり即時例外になること
- 任意指定の skip index（一意索引は変換されないこと）
- `orderBy` の列名の並びと、存在しない列での設定エラー。式を書いた `orderBy` の拒否
- `partitionBy` の静的判定が INDETERMINATE として記録され、DB の適用結果と区別されること
- `stringType: TEXT` での厳密な復号と、不正な UTF-8 のエラー（キー値・値を出力しないこと）

Docker テスト（`sqlapp-core-dialect-test`、24.8 / 25.8）:

- PostgreSQL から ClickHouse へ: PK・UNIQUE・FK・索引・パーティション・identity 列を持つ表の
  CREATE_MISSING と転送・検証
- SQLite から ClickHouse へ: NULL 可能な PK 列の退避
- ClickHouse から PostgreSQL へ: `stringType: TEXT` での転送と、不正な UTF-8 を
  含む行でのエラー
