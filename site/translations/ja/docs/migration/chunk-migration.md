# 再開可能なチャンク移行 {#resumable-chunk-migration}

[ドキュメント一覧](../README.md) · [移行ワークフロー](README.md)

## 再開可能なチャンク移行 {#resumable-chunk-migration-1}

`ChunkedBulkMigrationExecutor` は、Schema `Table` 行反復子を制限されたチャンクに分割し、各チャンクを既存のバルク INSERT または UPSERT プロバイダーを通じて送信します。 `ChunkedBulkMigrationOption` は移行を識別し、操作とチャンク サイズを選択し、ソースとターゲットのフィンガープリントを保持できます。

UPSERT の重複キーの選択は、各チャンクに個別に適用されるのではなく、完全な移行に適用されます。したがって、`ERROR` は異なるチャンク内の同じ非 null キーを検出しますが、`KEEP_FIRST` と `CUSTOM` はチャンク境界を越えて選択されたソース行を保持します。これらの戦略では、メモリ内の個別の非 null キーごとに 1 つのエントリを保持します。 `KEEP_LAST` はグローバル キー セットを必要としません。後のチャンクは自然に前の行を上書きするため、大規模な入力の場合は制限付きメモリの選択肢となります。

進行状況は、チャンクの書き込みが成功した後にのみ、`BulkMigrationCheckpointStore` を通じて保存されます。同じ移行 ID と一致するフィンガープリントによる後続の実行は、次のチャンクで続行されます。 `Table` オーバーロードは、下位互換性のために、記録された数のソース行をスキップします。

変更され得る移行元や非常に大きな移行元では、`BulkMigrationKeysetSource`を実装し、それに対応する実行メソッドのオーバーロードを使用してください。チャンクが成功するたびに、実行処理は最後の行について返された不透明なトークンを保存します。再試行時にはそのトークンを`iterator`に渡します。このメソッドは、完全なキーよりも厳密に後にある行だけを問い合わせる必要があります。キーは一意かつ不変で、nullを含まず、一貫した順序で並ぶ必要があります。複合キーの各値はトークン内にまとめて符号化してください。トークンの符号化方法とDB固有の`WHERE`/`ORDER BY`のSQLは、移行元の実装が担当します。

```java
BulkMigrationKeysetSource source = new JdbcBulkMigrationKeysetSource(
		sourceConnection, customerTable); // uses the complete primary key
var result = ChunkedBulkMigrationExecutor.execute(targetConnection, source,
		options);
```

`JdbcBulkMigrationKeysetSource` は、単一または複合昇順キーのポータブル辞書編集述語を生成し、`ResultSet` をストリーミングします。主キー以外の一意のキーを使用する場合は、キー列名を明示的に渡します。既定の JSON トークン コーデックは、標準の Schema 列コンバーターをサポートします。ベンダー固有のキー タイプまたはカスタム トークン形式に `BulkMigrationKeysetCodec` を提供します。

進行状況が記録された後は、カウントとキーセットのチェックポイントを交換することはできません。キー列、順序、照合順序、またはトークン形式を変更するには、新しい移行 ID またはソース フィンガープリントが必要です。

カウントベースの再開は、スキップされたソース行を再読み込みして、`ERROR`、`KEEP_FIRST`、および `CUSTOM` に必要な重複キー履歴を再構築します。キーセット ソースは、保存されたトークンの後に厳密に開始され、その履歴を再構築することはできません。したがって、部分的に処理されたキーセット UPSERT を再開するには、`KEEP_LAST` が必要です。別の重複戦略が必要な場合は、古いチェックポイントを使用せずに新しい移行を使用します。新しいキーセットの実行では、一時停止または失敗して再開する必要があるまで、あらゆる戦略が使用されます。

カウントベースのソースを再読み取りする際、エグゼキューターは最後に完了したチャンク境界で行をハッシュし、それらを `lastChunkHash` と比較します。境界データが欠落しているか変更されており、進行状況が構成されたチャンク サイズと一致しない場合は、別のターゲット行が書き込まれる前に失敗します。チャンク サイズはチェックポイントに保存され、再開時に変更することはできません。この境界チェックは、呼び出し元が提供するソース フィンガープリントを補完します。古いチャンク内の行が変更されていないことは証明されません。

`DATABASE` は既定のチェックポイント モードです。明示的なストアを使用しないオーバーロードは、ターゲット データベースに `SQLAPP_BULK_MIGRATION_CHECKPOINT` を作成し、同じ JDBC トランザクションで各データ チャンクとそのチェックポイントをコミットします。制御テーブル名は`checkpointTableName`で変更できます。エグゼキュータはチャンクごとのトランザクション境界を所有しているため、最初に自動コミット接続が必要です。

`checkpointMode` を `FILE` に設定し、`sqlapp-command` から `FileBulkMigrationCheckpointStore` を渡して、移行ごとにアトミックに置き換えられるチェックポイント ファイルを 1 つ保持します。ファイル モードでは、ターゲットの書き込みとチェックポイントをアトミックにコミットできないため、少なくとも 1 回の再生セマンティクスが提供されます。 `CUSTOM` は呼び出し元が管理するストアを受け入れます。 `InMemoryBulkMigrationCheckpointStore` は主に埋め込みとテストを目的としています。

データベースのチェックポイント設定には明示的なストアは必要ありません。

```java
var options = ChunkedBulkMigrationOption.builder()
        .migrationId("customer-v2")
        .chunkSize(10_000)
        .build(); // checkpointMode defaults to DATABASE
var result = ChunkedBulkMigrationExecutor.execute(connection, table, options);
```

ファイルのチェックポイント設定が明示的に選択されています。

```java
var options = ChunkedBulkMigrationOption.builder()
        .migrationId("customer-v2")
        .chunkSize(10_000)
        .checkpointMode(BulkMigrationCheckpointMode.FILE)
        .build();
var store = new FileBulkMigrationCheckpointStore(checkpointDirectory);
var result = ChunkedBulkMigrationExecutor.execute(connection, table, options, store);
```

モードとストアは一致する必要があります。 `DATABASE` にはターゲット接続を使用したトランザクション ストアが必要ですが、`FILE` には外部ストアが必要です。無効な組み合わせは、最初のソース チャンクが書き込まれる前に失敗します。

カウントベースのソース反復子は、試行間で変更されない決定的な順序を生成する必要があります。 JDBC ソースの場合は、完全な主キーなどの一意の順序を使用してキーセットを再開することを優先します。ソース、ターゲットのマッピング、順序付け、または変換を変更するには、新しいフィンガープリントまたは移行 ID が必要です。

`FILE` モードでは、データ チャンクのコミットとチェックポイントの保存の間に、避けられない間隔が生じます。 UPSERT はそのチャンクを安全に再生するため、既定の移行操作になります。 INSERT と `FILE` は、重複再生が許容されるか回復可能な場合にのみ適しています。

一部の UPSERT プロバイダーは、トランザクションを中断する DDL を使用してステージング オブジェクトを作成します。このようなプロバイダーは、アトミックな再開の保証を主張する代わりに、`DATABASE` チェックポイント モードを拒否します。プロバイダーが外部管理またはトランザクションセーフなステージングを使用できるようになるまで、`FILE` モードを使用してください。現在、Oracle および SAP HANA には、UPSERT に対するこの制限があります。 Vertica UPSERT には、その一時テーブル/COPY ライフサイクルが呼び出し元のチェックポイント トランザクションとともにアトミックにロールバックされないため、同じ制限があります。 Sybase ASE は、データベース チェックポイント UPSERT も拒否します。これは、そのステージングテーブルのクリーンアップ DDL が呼び出し元所有のトランザクション内で許可されていないためです。 COPY はチェックポイント トランザクションでロールバックしないため、Vertica はデータベース チェックポイント INSERT も拒否します。 Oracle、SAP HANA、および Sybase バルク INSERT は引き続きデータベース チェックポイントの対象となります。

 | データベース | INSERT と `DATABASE` | UPSERT と `DATABASE` | 
| --- | --- | --- |
 | PostgreSQL、SQL Server、DB2、MySQL、MariaDB、SQLite、Firebird、Informix | サポートされている | サポートされている | 
 | Oracle、SAP HANA、サイベース ASE | サポートされている | `FILE`を使用してください | 
 | Vertica | `FILE`を使用してください | `FILE`を使用してください | 


キーセットの順序付けには、ソース テーブル全体で一意のキーが必要です。部分的またはフィルター処理された一意のインデックスはその保証を確立せず、別の完全なキーが一意性を証明しない限り拒否されます。

`KEEP_LAST` または `CUSTOM` を含むチャンクされた UPSERT には、`updateWhenMatched=true` が必要です。更新が無効になっている場合は、`KEEP_FIRST` または `ERROR` を使用します。そうしないと、選択された値がチャンクの境界に依存する可能性があります。スタンドアロンのバルク UPSERT は変更されていません。

`ChunkedBulkMigrationListener.beforeCheckpointCommit(migrationId)` は、チェックポイント DML の後、および完了チェックポイントと再試行を含む各管理対象コミットの直前に呼び出されます。例外によりトランザクションがロールバックされます。ジョブ リース リスナーはそこで所有権を更新し、確認します。外部チェックポイント モードでは、コールバックはチェックポイント永続化の前に実行されます。プロバイダーによってすでにコミットされたデータを元に戻すことはできません。リースの更新はアトミックなデータベース フェンシング ロックではありません。チェックとコミットの間の損失については、厳密な除外のためにデータベース レベルのフェンシングが必要です。
