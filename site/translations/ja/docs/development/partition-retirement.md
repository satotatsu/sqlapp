# パーティションの引退: ARCHIVE と DROP {#partition-retirement-archive-and-drop}

状態: 合意済みの設計、2026-12-12。PostgreSQL 10 以降と、条件付きで YugabyteDB YSQL 15
(下記参照)に実装済み。期限切れの第1段階(NORMAL DETACH)、第2段階(CONCURRENTLY)、
記録に基づく FINALIZE の上に作っています。Codex のレビュー(2026-12-12)を反映済みです。

## 対象 {#scope}

切り離したパーティションは通常の表になります。引退は、その表を後の実行で扱います。

- ARCHIVE は表を別のスキーマへ移します(`ALTER TABLE ... SET SCHEMA`)。
- DROP は表を削除します(`DROP TABLE ... RESTRICT`。`CASCADE` は使いません)。

扱うのは sqlapp が切り離した表だけです。手で切り離した表や、記録が別の記録ディレクトリにある
実行で切り離した表は、自動では退避も削除もしません。

## ポリシー {#policy}

```yaml
expiry:
  action: DETACH
  mode: NORMAL
  maxPerRun: 1
  archive:
    schema: archive        # must exist; not created by sqlapp
    maxPerRun: 1           # default 1
  drop:
    after: {months: 3}     # days or months, counted from detachedAt
    maxPerRun: 1           # default 1
```

`archive` と `drop` は任意で、互いに独立しています。適用側でも許可が必要で、
`allowedExpiryOperations` に `ARCHIVE` と `DROP` を指定します。設定した操作を適用側が
許可していなければ `NOT_ALLOWED` になり、実行は失敗します。

## 対象になる表 {#eligible-tables}

次のすべてを満たす表だけが候補です。

1. 同じ記録ディレクトリにある以前の実行の記録が、sqlapp が切り離したことを確認している。
   つまり切り離しを確認した DETACH の対象(`APPLIED` または `VERIFIED_APPLIED`)か、
   成功した FINALIZE。保留中、失敗、結果不明の切り離しは数えません。現在の実行の記録は
   数えないので、この実行で切り離した表は後の実行で引退し、実行前に作った計画にも同じ操作が載ります。
2. 記録がデータベースの識別情報と親の OID に一致する。
3. OID で探した表が存在し、記録した名前のままで、通常の表(`relkind r`)であり、パーティションでなく、
   継承の親も子もなく、記録したスキーマか退避先のスキーマにある。
4. 同じ OID の DROP が成功した記録がない(DROP の後に OID が再利用されても古い表とは見なしません)。
   また、その表の ARCHIVE や DROP が終わっていないか結果不明のまま
   (`STARTED`、`COMMIT_UNCERTAIN`、`NEEDS_REVIEW`)になっていない。
   その場合は手で確認する必要があります。

記録が読めないときは、その表については何も退避も削除もしません(FINALIZE と同じです)。
理由と手での手順は結果に入ります。

記録した境界は履歴です。表がいまどの行を持っているかを保証するものではありません。
切り離した表に書き込んだり、別の用途に使ったりする場合は、所有者が名前を変えるか、
記録したスキーマの外へ移してください。そうすれば引退の対象から外れます(規則 3)。

### detachedAt {#detachedat}

`detachedAt` は sqlapp が切り離しを最初に確認した時刻です(時計の確認の後の、適用側の時計)。
DETACH や FINALIZE の結果に表ごとに書き、後の実行、ARCHIVE、再実行で変えることはありません。
同じ OID に複数の記録があるときは、いちばん早い確認を使います。`detachedAt` のない記録は、
ARCHIVE はできますが DROP はできません(警告)。

## ARCHIVE と DROP の規則 {#archive-and-drop-rules}

- ARCHIVE の候補: 記録した(元の)スキーマにある表。`detachedAt` の古い順、次に境界と名前の順で、
  最大 `archive.maxPerRun` 件。
- DROP の候補: `detachedAt + drop.after` が現在以前の表。古い順で、最大 `drop.maxPerRun` 件。
  `archive` を設定しているときは、すでに退避先のスキーマにある表だけを削除します。
  ARCHIVE が失敗した、許可されていない、順番待ちであるなどの理由で退避していない表は削除しません。
  このバージョンには、これを飛ばす設定はありません。ある実行での DROP は、その表の ARCHIVE が
  成功したか、することがなかったときだけ行います。許可されていない、適用されなかった、
  失敗したときは、DROP は `NOT_APPLIED` です。
- 1 回の実行で表が進むのは 1 段階だけです(ある実行で ARCHIVE、後の実行で DROP)。
  そのため、承認済みの計画には適用で実行する DDL がすべて載ります。
- ARCHIVE は、`SET SCHEMA` で一緒に移るもの(表、そのインデックス、列が所有するシーケンス
  (serial と identity)、行型と配列型)について、退避先のスキーマでの名前の衝突を確認します。
  衝突や退避先のスキーマがないことは、その表の計画のエラーです。
- 固定の `baseTime` では期限切れの操作は実行せず、DETACH と同じく時計の確認(`maxClockSkew`)に
  通る必要があります。

## 適用 {#apply}

表の中での順番: FINALIZE、作成、DETACH、ARCHIVE、DROP。ARCHIVE と DROP は、
その表の作成と期限切れの操作が成功したときだけ行います。失敗や結果不明の段階があると、
その表の後の段階は止まります。

表ごとに個別のトランザクションで行います。

1. タイムアウトを設定し、親を解決し、実行ロック(トランザクションのアドバイザリーロック。
   ほかの段階と同じキー)を待たずに取る。
2. OID で表を読み、規則 3 を確認する。
3. `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE`(`lock_timeout` で上限)。
   アドバイザリーロックはほかのプログラムを止めないためです。
4. OID で表を読み直し、規則 3、名前の衝突(ARCHIVE)、権限を確認する。
5. 開始を記録し、DDL を実行してコミットする。

権限は厳しく確認します。ユーザーには表の所有者の権限(PostgreSQL ではスキーマの所有者も
削除できますが、sqlapp はそれに頼りません)、表のスキーマの USAGE、ARCHIVE では退避先の
スキーマの CREATE が必要です。

失敗するとその表の残りは止まります。コミットの結果がわからないときは、既存の手順に従います。
接続を捨て、新しい接続を開き、データベースの識別情報を確認し、`verificationLockWait` で
実行ロックを取ってから、OID で表を読みます。ARCHIVE は、表が退避先のスキーマにあれば
`VERIFIED_APPLIED`、元のスキーマのままなら `VERIFIED_NOT_APPLIED` です。DROP は、
これらの手順の後に OID がなくなっているときだけ `VERIFIED_APPLIED`、表が残っていれば
`VERIFIED_NOT_APPLIED` です。それ以外は `NEEDS_REVIEW` です。

## 計画と承認 {#plan-and-approval}

`planPartitionMaintenance` は同じ記録ディレクトリ(既定は
`partition-maintenance/runs`。適用と同じく、コマンドではポリシーファイルの隣、
Gradle タスクではプロジェクトディレクトリ)を読み、切り離しの後に
`ARCHIVE_TABLE` と `DROP_TABLE` の操作を、表の OID、現在のスキーマと名前、記録した境界とともに
出力します。承認済みの計画があると、適用はこれらの操作を厳密に比べます。計画の後に期限が来た
DROP などの違いがあれば `NOT_APPLIED` になり、計画を作り直す必要があります。

## 結果 {#results}

表の結果には、`expiry` と並んで `archive` と `drop` があり、状態は同じです。
それぞれ、扱った表を結果と時刻とともに列挙します。成功の数え方は期限切れと同じで、
`NONE`、`APPLIED`、`NO_CHANGE`、`VERIFIED_APPLIED` です。`maxPerRun` で残した表は
実行を失敗させません。

## YugabyteDB {#yugabytedb}

Docker の YugabyteDB 2025.2.0.0 と 2026.1.2.0(YSQL 15)で確認しました。パーティションの保守は
YSQL 15 の Dialect で条件付きで有効です。YSQL 11 は無効のままです。

- 適用は `yb_ddl_transaction_block_enabled` がオンのときだけ始めます(タブレットサーバーの
  `ysql_yb_ddl_transaction_block_enabled` フラグ。2025.1 以降)。そうでなければ、その実行の
  変更はすべて理由とともに `NOT_APPLIED` になります。計画は作ります。オンのときは、DETACH、
  SET SCHEMA、DROP がトランザクションとともにロールバックされます(確認済み)。
- ARCHIVE と DROP にはテーブル単位のロック(マスターとタブレットサーバーの
  `enable_object_locking_for_table_locks`)が必要です。ないと
  `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE` が `0A000` で失敗し、表は何も変わらずに
  `FAILED` になります。
- 2025.2 では、ロック待ちは `lock_timeout` を無視します。`LOCK TABLE` と `pg_advisory_xact_lock` は
  約 2 秒後に `XX000`("Timed out waiting ...")で終わり、sqlapp はこれを `LOCK_TIMEOUT` に
  分類します。2026.1.2 では、`LOCK TABLE` は `lock_timeout` で `55P03` になります。コミットの確認での実行ロックの待ち(`verificationLockWait`)は、代わりに
  `pg_try_advisory_xact_lock` を繰り返します。
- `CONCURRENTLY` と `FINALIZE` は提供しません(`FINALIZE` は `0A000` で失敗し、並行の
  切り離しは検証していません)。そのため `mode: CONCURRENTLY` のポリシーは
  `UNSUPPORTED_OPERATION` です。
- 未確認: 複数ノードのクラスター(別のノード経由で読む `pg_control_system()` の識別情報が違うと、
  コミットの確認は `COMMIT_UNCERTAIN` になります)と、2025.2.0.0 と 2026.1.2.0 以外のバージョン。

## 対象外 {#not-covered}

- ほかのデータベース。Aurora、AlloyDB(クラウドと Omni)、EDB は無効のままです
  (`docs/development/TODO.md` を参照)。CockroachDB には対応していません。
- 退避した表の復元。
