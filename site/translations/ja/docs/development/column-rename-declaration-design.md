# 列の rename の明示宣言 {#explicit-column-rename-declarations}

状態: 実装済み。承認・実装日: 2026-12-12。

本書は承認済みの仕様である。§11 に実装との差分をまとめる。前提は [設計方針](design-principles.md) の
「スキーマ差分は既定で列の rename を推定しない」と、
[DDL リスク診断の設計](ddl-risk-diagnostics-design.md) である。

## 1. 目的 {#1-purpose}

`ColumnRenameDetection.NONE` を既定にしたことで、意図しない rename による
「意味の違う列に古い値が残る」問題はなくなった。代わりに、本当に rename したい
場合を表す方法がない。現状の手段は `INFER`（位置による推測）だけで、推測を誤った
ときの問題がそのまま戻る。

本仕様は、利用者が rename を明示的に宣言し、宣言した組だけを rename として扱う
`ColumnRenameDetection.EXPLICIT` を追加する。目的は次の3つである。

- rename を推測ではなく宣言として、レビューできる形で残す。
- 生成 SQL・DDL リスク診断・差分表示が同じ宣言で同じ結果になる。
- 宣言が古くなったり実態と合わなくなったりしたら、黙って無視せず知らせる。

## 2. 宣言をどこに置くか（決定事項） {#2-where-declarations-live-decided}

候補は2つある。

| 案 | 内容 | 長所 | 短所 |
|---|---|---|---|
| A. 外部の宣言ファイル | `renames.yaml` などに「どのテーブルのどの列をどの名前へ」を書き、差分の入力として渡す | 両方の Schema XML が `exportSchemaXml` の出力でも使える。XML の形式を変えない | Schema XML とは別のファイルを管理する |
| B. Schema XML の列属性 | 変更後の XML の列に `renamedFrom="OLD_NAME"` を書く | 目標スキーマと一緒に管理できる | DB から出力した XML には入らない（DB は旧名を覚えていない）。再出力で消える。XML 形式の変更が必要 |

sqlapp の典型的な使い方は「ベースラインを出力 → 開発 DB を変更 → 再出力して比較」
で、比較する両方の XML が DB からの出力である。この場合 B は使えない。

**決定（2026-12-12）：A（外部の宣言ファイル）とする。** Schema XML に rename の
宣言は入れない（B は採らない）。

## 3. 宣言ファイルの形式（案） {#3-declaration-file-format-proposal}

```yaml
formatVersion: 1
columns:
  - table:
      catalog: null
      schema: PUBLIC
      name: CUSTOMERS
    from: FAX_NUMBER
    to: FAX
    note: Shortened while the fax screen was redesigned
```

- `table` は DDL リスク診断の target と同じく、部分ごとに完全一致で比較する。
  `null` や省略は「未設定」を意味し、ワイルドカードではない。
- `from` と `to` は大文字小文字を含めて完全一致。短い名前の曖昧な解決はしない。
- `note` は任意。レポートに転記する。
- 未知のキーはエラー。`tables:`（テーブルの rename）は将来のために予約し、
  初版では指定するとエラーにする。
- Java API では同じ内容を `ColumnRenameDeclarations`（不変のリスト）として渡す。
  YAML の読み込みは command が担当する（DDL リスク診断と同じ分担）。

## 4. 差分での扱い {#4-treatment-in-the-diff}

`ColumnRenameDetection.EXPLICIT` のとき、列の差分は次の順で決める。

1. 宣言された組を先に対応付ける。変更前に `from` があり変更後にない、かつ
   変更後に `to` があり変更前にない場合、`from` → `to` の Modified（名前の変更）にする。
   型や NULL 可否などの他の変更も同じ組の差分として扱う。
2. 残りの列は `NONE` と同じに扱う。同じ名前の列は対にし、それ以外は DROP と ADD。
   位置による推測はしない。

宣言と入力の関係は、次のように判定する。

| 状態 | 扱い |
|---|---|
| `from` が変更前にあり、`to` が変更後にある（上記の条件を満たす） | rename として適用 |
| `from` が変更前になく、`to` が変更前と変更後の両方にある | 適用済みとみなし、警告 `RENAME_ALREADY_APPLIED` |
| テーブルが見つからない、`from` も `to` も見つからない | 警告 `RENAME_UNUSED`（テーブルや列の名前が変わった可能性） |
| `from` が変更後にも残っている、または `to` が変更前にもある | エラー（rename と矛盾） |
| 同じ `from` または同じ `to` が複数ある | エラー |
| 同じ差分で連鎖する宣言（a→b と b→c）や入れ替え（a↔b） | 初版ではエラー |

**決定（2026-12-12）：** 宣言した組だけを rename にし、残りは `NONE` と同じに扱う。
適用済みと未使用の宣言は警告とし、生成 SQL には影響させない（適用後に宣言
ファイルを片付け忘れる運用は普通に起こるため）。矛盾・重複・連鎖・入れ替えは
エラーとする。厳しく運用したい場合は、DDL リスク診断の失敗条件（重要度の閾値）で
警告を失敗にできる。

**決定（2026-12-12）：** 宣言を渡したのにモードが `NONE` や `INFER` の場合は、
設定エラーにする。宣言だけで自動的に `EXPLICIT` にはしない。黙って無視すると
rename のつもりが DROP＋ADD になり、自動で切り替えるとモードと宣言のどちらが
効いているかが設定から読み取れなくなるためである。

`EXPLICIT` と `INFER` は排他とし、初版では併用しない。推測に頼らないために宣言を
使うので、併用すると推測を誤ったときの問題が戻るためである。

## 5. SQL 生成 {#5-sql-generation}

宣言で対になった列は、今の `INFER` の組と同じ `Modified`（名前の変更）なので、
既存の `addRenameOrAlterColumn` と各 Dialect の rename の生成をそのまま使う。
名前の変更と型の変更が同時にある場合の Dialect 固有の制約（安全でない組み合わせを
拒否するなど）も、今と同じに適用する。

Firebird と H2 の「DROP と ADD が同時にあれば rename の可能性があるので拒否する」
検査は、`EXPLICIT` では `NONE` と同じく働かせない。宣言がない組は意図した DROP と
ADD だからである。

## 6. DDL リスク診断 {#6-ddl-risk-diagnostics}

- 宣言で対になった変更は `RENAME_COLUMN` として記録し、note に「宣言による
  rename」と宣言の `note` を残す。`INFER` の推測による rename とは区別する
  （例：`renameSource: DECLARED / INFERRED`）。
- 名前の変更自体ではデータを失わないので、DDL002 は出さない。型や NULL 可否の
  変更があれば、DDL003・DDL004 を同じ組に対して評価する。
- `RENAME_ALREADY_APPLIED` と `RENAME_UNUSED` は、未使用の抑止と同じく設定の診断
  として出し、抑止できない。
- 宣言ファイルは入力として、パスと SHA-256 をレポートに記録する。

## 7. 利用経路 {#7-entry-points}

同じ宣言ファイルを、差分を使うすべての入口で指定できるようにする。生成 SQL と
診断で別の宣言を使うことを防ぐためである。

| 入口 | 追加する設定（案） |
|---|---|
| `generateDiffSql` / `GenerateDiffSqlCommand` | `columnRenameDetection`、`columnRenamesFile` |
| `diffSchemaXml` / `DiffCommand` | 同上 |
| `diagnoseDdlRisk` / `DiagnoseDdlRiskCommand` | 同上（設定ファイルのキーも追加） |
| `synchronizeSchema` / `SynchronizeSchemaCommand` | 同上（§11 を参照） |

Java API では `DefaultSchemaEqualsHandler` に宣言を持たせ、
`setColumnRenameDetection(EXPLICIT)` と一緒に設定する案とする。差分は今と同じ
equals handler で決まり、生成 SQL と診断が同じ結果になる。

## 8. 範囲外 {#8-out-of-scope}

- テーブル・インデックス・制約の rename の宣言（形式だけ予約する）。
- Schema XML の `renamedFrom` 属性（案 B）。採らないと決めた。
- 列の位置の変更（rename とは独立。多くの DB で位置は変えられない）。
- rename の自動提案（`INFER` が推測した組を宣言ファイルの下書きとして出力する機能は、
  後続の候補として有用）。

## 9. 受入条件（案） {#9-acceptance-criteria-proposal}

- 宣言した列は、位置に関係なく rename になる。宣言していない名前の変更は DROP と ADD。
- 宣言と型変更の組み合わせで、各 Dialect の rename と型変更の SQL が今の `INFER`
  と同じになる。
- 適用済み・未使用・矛盾・重複・連鎖・入れ替えを、それぞれ警告またはエラーにする。
- 宣言を渡してモードが `EXPLICIT` でない場合はエラー。
- 同じ宣言で `generateDiffSql` と `diagnoseDdlRisk` の変更一覧が一致する。
- 識別子の大文字小文字、引用が必要な名前、ドットを含む名前を検証する。

## 10. 決定事項 {#10-decisions}

1. ~~宣言の置き場所~~：外部ファイル（案 A）に決定。
2. ~~適用済み・未使用の宣言の扱い~~：警告に決定。矛盾・重複・連鎖・入れ替えはエラー。
3. ~~宣言を渡したときのモード~~：`EXPLICIT` の明示を求める。自動では切り替えない。
4. ~~`INFER` と宣言の併用~~：初版では併用しない（排他）。

## 11. 実装メモ（2026-12-12） {#11-implementation-notes-2026-12-12}

- core: `ColumnRenameDetection.EXPLICIT`、`ColumnRenameDeclaration`（1件の宣言）、
  `ColumnRenameDeclarations`（不変のリスト。重複・連鎖・入れ替えを生成時に拒否し、
  `check(before, after)` で適用・警告・エラーを判定）、`ColumnRenameDeclarationException`。
  列の差分は、まず `NONE` と同じに DROP と ADD を作り、宣言した組をその DROP の
  位置で1つの Modified に置き換える。
- 宣言は §7 の案と違い、`DefaultSchemaEqualsHandler` ではなく基底の `EqualsHandler`
  に持たせた（`getColumnRenameDeclarations` / `setColumnRenameDeclarations`）。
  モードと同じ場所にあり、差分は `EqualsHandler` しか受け取らないためである。
  宣言があってモードが `EXPLICIT` でなければ、差分の実行時にもエラーにする。
- §4 の表にない「`from` が変更前だけにあり、`to` が変更後にない」場合はエラーに
  した。rename の意図が黙って DROP になるためである。
- DDL リスク診断の設定の診断コードは、既存の `CONFIG_UNUSED_SUPPRESSION` に合わせて
  `CONFIG_RENAME_ALREADY_APPLIED` と `CONFIG_RENAME_UNUSED` とした。`SchemaChange`
  に `renameSource`（`DECLARED` / `INFERRED`）を加え、JSON レポートの `inputs` に
  `columnRenamesFile` のパスと SHA-256 を記録する。宣言ファイルがあるときだけ、
  その SHA-256 を `configurationFingerprint` に含める（宣言のない実行の値は変えない）。
- command: `ColumnRenamesFile`（YAML の読み込みと、equals handler の複製への適用）。
  `GenerateDiffSqlCommand`、`DiffCommand`、`DiagnoseDdlRiskCommand` に
  `columnRenameDetection` と `columnRenamesFile` を追加した。共有の equals handler は
  変更しない。
- `generateDiffSql` の `withVersionDown` は、`swap()` の後も `beforeRun` が
  Schema XML を元の向きで読み直していたため、バージョンダウンの SQL が順方向と同じに
  なっていた（既存の不具合）。読み込みを入れ替えの向きに合わせて直し、宣言は逆向きに
  適用する。
- `synchronizeSchema`（`SynchronizeSchemaCommand`）にも `columnRenameDetection` と
  `columnRenamesFile` を追加した（2026-12-12）。変更前はデータベースから読んだ
  スキーマ、変更後は Schema XML である。宣言は、その実行のすべてのオブジェクトの
  差分を作った後、SQL を流す前に `check` でまとめて検査する。矛盾があれば
  データベースを変えずに失敗し、警告はログに出す。複数のオブジェクトをまとめて
  検査するため、`ColumnRenameDeclarations.checkAll`（`Iterable` を受け取る）を加えた。
  `AbstractSynchronizeCommand` は、1回の実行で使う equals handler を
  `diffEqualsHandler()` で1度だけ決め、各オブジェクトの差分に渡す。
- 利用者向けの説明は [列の rename の宣言](../gradle-plugin/column-renames.md)。
