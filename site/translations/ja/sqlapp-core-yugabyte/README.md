# YugabyteDB YSQL {#yugabytedb-ysql}

`com.sqlapp:sqlapp-core-yugabyte`は、PostgreSQL **11／15のYSQLエンジン**における通常のリレーショナルスキーマのメタデータ取得、SQLによる再作成、バルク移行に対応します。
`sqlapp-core`と`sqlapp-core-postgres`を再利用します。PostgreSQL互換のJDBCドライバーは別途用意してください。YCQLは対象外です。

## はじめに {#getting-started}

接続先データベースに対して、通常のResolverを使います。

```java
import java.sql.Connection;
import java.sql.SQLException;

import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.BulkUpsertOption;
import com.sqlapp.jdbc.bulk.BulkUpsertResolver;

class YsqlUsage {
    static Schema readSchema(Connection connection, String schemaName) throws SQLException {
        var dialect = DialectResolver.getInstance().getDialect(connection);
        var reader = dialect.getCatalogReader().getSchemaReader();
        reader.setSchemaName(schemaName);
        return reader.getAllFull(connection).stream()
                .filter(schema -> schemaName.equals(schema.getName()))
                .findFirst().orElseThrow();
    }

    static long copyRows(Connection target, Table table) throws SQLException {
        return BulkInsertResolver.execute(target, table, BulkOption.defaults());
    }

    static long upsertRows(Connection target, Table table) throws SQLException {
        return BulkUpsertResolver.execute(target, table, BulkUpsertOption.defaults());
    }
}
```

メタデータの読み取りでは行データを読み込みません。たとえば、明示的に選んだ移行元クエリの結果を`table.readData(resultSet)`へ渡すなどして、`table.getRows()`を設定してください。
移行先表はあらかじめ存在し、指定したSchemaモデルに一致している必要があります。
UPSERTには、モデル化された主キーまたは一意な競合キーが必要です。詳細オプションでキー、重複の扱い、INSERT／UPDATEの動作を選べます。
チェックポイント／再開、検証、修復には、例のメソッドの周囲に独自実装を追加せず、共通の[バルク移行ワークフロー](../docs/migration/README.md)を使ってください。

Resolverは、JDBCの製品名が`PostgreSQL`でも、バージョンに`-YB-`マーカーが残っていれば識別します。例は`11.2-YB-2.20.1.1-b0`と`15.2-YB-2025.1.0.0-b0`です。
追加クエリなしでJDBCメタデータから識別します。マーカーを除去するドライバーではPostgreSQLと自動で区別できません。データベース名やJDBC URLは製品の識別根拠にしません。

明示的な解決で使う`getDialect("YugabyteDB", 15, 2, null)`には、YugabyteDBのリリース番号ではなく、**PostgreSQLエンジンのバージョン**を渡します。
受け付けるエンジンのメジャーバージョンは11と15だけです。不明なメジャーバージョンや曖昧なリリース番号は拒否します。
アップグレード時には接続先エンジンを確認してください。通常のPostgreSQLの解決とキャッシュは、YSQLの識別から分離しています。

## 対応範囲と検証範囲 {#supported-and-verified-scope}

| 領域 | 両方のYSQL基準バージョンでの対応 | 制限 |
|---|---|---|
| スキーマ | 表、主キー／外部キー／一意／CHECK制約、索引、ビュー、シーケンス、コメント。メタデータ、XML、実行可能な再作成 | 任意の依存グラフや循環依存の再作成は保証しません |
| 型 | 一般的なスカラー型、enum／domain／複合型、数値・長さ・日時の修飾、bit／intervalメタデータ、修飾・引用された独自型 | 複雑な型の依存グラフや拡張型は未検証です |
| 制約・索引 | 複合キー、カバリングキー、部分索引・式索引、明示的なNULL順序、すべてのFKアクション、MATCH FULL／SIMPLE、遅延FK、NOT VALID CHECK／FK | 遅延PRIMARY KEY／UNIQUEは未対応、継承は対象外です |
| ルーチン | オーバーロードの識別、複雑な引数、既定値・OUT／INOUT／VARIADIC／TABLE引数、実行可能な定義、ローカルSET、コメント、EXECUTE権限の生成 | 所有者・ACLの自動再現はしません。シグネチャ変更は明示的な移行が必要です |
| ルーチン差分 | 揮発性、NULL入力時の動作、セキュリティ、コメント。クローンまたは独立したXMLスナップショットから、カタログに基づくSQL／PLpgSQL本体の置換を検証 | ヘッダーと本体を同時に変更すると拒否します。実DBのドリフト確認はしません |
| トリガー・ビュー | タイミング・状態・WHEN、文単位／TRUNCATE／ビューのINSTEAD OFトリガー、ビューのCHECK OPTION／security_barrier、列コメント | DDLのトランザクション保証と、RLS・述語の情報漏えい防止は対象外です |
| バルク | COPY、ステージングを使うON CONFLICT UPSERT、NULL／空値／Unicode／バイナリ／小数、IDENTITY、検証済みの配列 | 後述するトランザクション所有権と配列の制限があります |
| 移行 | チェックポイント／再開、複合キーセット、親子の生成キー、検証／修復、リースによるフェンシング、savepoint、書き込み競合 | 単一ノードの機能検証です。複数ノードのフェイルオーバーや性能は保証しません |
| 配置 | 表領域のレプリカポリシー、表・索引の参照、Colocation、グループ化したHashキー、Rangeキー、分割句のXML・CREATE再現 | 移行先のトポロジーとcolocatedデータベースが必要です。稼働中のノード・タブレットIDは再現しません |

スキーマ全体の受け入れテストは、メタデータと行を読み、XMLを往復し、標準のCREATEレジストリでスキーマを削除・再作成します。
親から子の順に行をコピーしてUPSERTし、データとメタデータを再確認します。再作成した関数、依存ビュー、トリガー、FK、domainの制約も実行します。
[受け入れテストの証跡](../docs/compatibility-history.md#whole-schema-and-data-acceptance-on-ysql)を参照してください。

| バージョンによる動作の違い | YSQL 11 | YSQL 15 |
|---|---|---|
| NULLS NOT DISTINCTオプション | 無視し、通常のUNIQUEのNULL動作を維持します | 再作成し、制約を適用します |
| security_invokerビュー | 通常の所有者に基づく動作です | 呼び出し元の基底表への権限チェックを検証済みです |
| 負または精度を超える数値スケール | 未対応となる構文の境界を検証済みです | 丸めとオーバーフローを検証済みです |
| プロシージャのセキュリティ・本体変更 | SQL生成前に拒否します。コメントには対応します | 生成と呼び出しに成功しています |
| SQL MERGE | 生成するマージはON CONFLICTを使います | 生成するマージはON CONFLICTを使います |

ルーチン本体の置換には、検証されたカタログDDLと一致するヘッダーが必要です。本体変更と同時にCOST、SET、シグネチャ、言語を変更すると失敗します。
両方のスナップショットが期待する状態を表している必要があり、実行時のドリフト確認やトランザクションは保証しません。
[本体の置換](../docs/compatibility-history.md#verified-postgresql-and-ysql-routine-body-replacement)と[独立したスナップショット](../docs/compatibility-history.md#independent-routine-snapshots-for-body-differences)を参照してください。
ルーチンのGRANT／REVOKE生成には、付与者のコンテキストと可視性の制限があります。[EXECUTE権限](../docs/compatibility-history.md#routine-execute-privilege-round-trip)を参照してください。

## バルクトランザクションと制限 {#bulk-transactions-and-limits}

YSQLは専用のバルクProviderを登録します。COPYは、YSQLのトランザクションラッパー内でPostgreSQL実装を使います。
自動コミット接続では、1回の呼び出しが1つのトランザクションを所有し、成功時にコミット、失敗時にロールバックし、自動コミットを復元します。
複数の呼び出しが自動で1つのトランザクションになることはありません。親子のコピーをまとめて原子的に実行する場合は、呼び出し側でトランザクションを所有してください。
既存のトランザクションがある場合、Executorはコミットもロールバックもしません。失敗後は呼び出し側でロールバックする必要があります。

UPSERTは一時ステージング表へコピーして`INSERT ... ON CONFLICT`を実行します。生成するマージSQLもON CONFLICTを使い、モデル化された主キーまたは一意キーが必要です。
集合演算によるSCD2スナップショットの高速化は有効にしていません。共通の移植可能なスナップショット経路を使ってください。
分散実行のSQLExceptionは呼び出し側へ伝播し、呼び出し側のトランザクションは再実行しません。
リースストアは、自身が所有するトランザクションに限り、ロールバック後に上限回数を設けて40001／40P01を再試行します。

配列のテストでは、入れ子のinteger／text、プリミティブbyteのsmallint配列、1次元・2次元のbytea／UUID／numeric／boolean／date／timestamp配列、2次元varchar配列を確認しています。
SQL NULL、空配列、NULL要素を含みます。他の要素型、任意の次元数、既定と異なる下限は未検証です。
組み込み型・enumのスカラー型と配列型を基底に持つdomainは検証済みです。任意の依存関係、domainの照合順序やinterval修飾は未検証です。
domainの複数のCHECKは個別の名前を保持せず、1つの式にまとめます。複合型のALTERと削除済み属性の再作成は未検証です。

シーケンスのメタデータは、設定、コメント、範囲を保持します。現在位置や所有権の移行は保持しません。
ロール・所有者・ACLの自動再現、RLS、トポロジーの自動変換、拡張の動作、複数ノードのフェイルオーバーと性能検証は対象外です。
DDLテストは呼び出し側トランザクションの外で実行し、PostgreSQLと同じtransactional DDLの意味は保証しません。実際のデプロイ環境は別途検証してください。

## 配置メタデータとCREATE DDL {#placement-metadata-and-create-ddl}

YSQLのReaderは配置設定を既存の`specifics`マップに保持し、参照には既存の表・索引の`tableSpaceName`プロパティを使います。共通モデルやXML形式の変更は不要です。
CatalogReaderはTableSpaceオブジェクトを取得します。Schemaだけのスナップショットには参照は含まれますが、TableSpaceの定義は含まれません。
必要なユーザー表領域を個別に、またはCatalogモデル経由で読み、表の前に作成してください。組み込みの`pg_default`／`pg_global`は作成対象にしません。

| オブジェクト | Specificsのキー | 意味 |
|---|---|---|
| TableSpace | `YSQL_REPLICA_PLACEMENT` | カタログのJSON配置ポリシー。存在する場合はレプリカ・ゾーン・リーダーの優先設定も含みます |
| Table | `YSQL_COLOCATION` | 明示的な`true`または`false` |
| Table／Index | `YSQL_SPLIT_INTO` | 読み取り時のHashタブレット数を、初期の`SPLIT INTO`として出力します |
| Table／Index | `YSQL_SPLIT_AT_BASE64` | カタログの`SPLIT AT VALUES`句をUTF-8／base64で保持し、引用や改行の境界をXML往復で保ちます |
| Constraint／Index | `YSQL_HASH_COLUMNS` | 先頭にあるグループ化したHashキー列の数。0は明示的なRange順序を表します |
| UniqueConstraint | `YSQL_TABLESPACE` | 表から独立している場合の裏付け索引の表領域参照 |

制約のスナップショットには裏付け索引の分割設定も保持し、CREATE時に配置済みの一意索引を作り、`UNIQUE USING INDEX`で結び付けます。
主キーは表のストレージを共有するため、表の分割・表領域設定を使い、重複する主キー索引は生成しません。
カタログから読む表レベルのHash数は補助メタデータで、キーDDLはConstraint／Indexに基づきます。

移行先トポロジーが異なる場合は、SQL生成前にSchemaモデルを編集します。
`table.setTableSpaceName("target_space")`を設定し、必要に応じて索引・制約の参照を更新し、`tableSpace.getSpecifics().put("YSQL_REPLICA_PLACEMENT", targetJson)`で希望する移行先ポリシーを`put`します。
リージョン・ゾーンの自動マッピングやクラスターの構築はしません。ユーザー作成のTableSpaceには配置JSONが必要で、なければ対処方法を示す生成エラーになります。

colocated表には、あらかじめcolocatedとして構成した移行先データベースが必要です。
生成する操作にデータベースの事前条件を含め、互換性のない移行先では`COLOCATION=true`を黙って無視せず失敗します。
colocatedリレーションには分割句を指定できません。分割設定の競合、不正な真偽値・件数、過剰なHashキー数は生成時に拒否します。返された操作はすべて保持してください。

分割スナップショットは、自動分割を含め、読み取り時点の配置を表します。元のCREATE時の初期数を復元することはできません。
復元した件数・境界は初期条件であり、稼働中の配置が固定されることを保証しません。
稼働中のタブレットID、ノードアドレス、tablegroup／colocation ID、既存データの自動ALTER・移動、SQLパーティション親の配置は対象外です。
Colocationは移行先データベース・tablegroupの動作を継承し、個別の独自tablegroupは再構成しません。分散実行の性能や複数ノードの配置は検証していません。

[配置の実装と検証](../docs/compatibility-history.md#ysql-placement-metadata-and-create-ddl)を参照してください。

## 検証 {#verification}

配置の回帰テストは、ローカルエンジンごとに**64件**、合計128件の実DBテストが成功し、失敗・エラーは0件でした。
Yugabyteモジュールは通常テスト10件が成功し、任意の外部DBテスト1件をスキップしました。PostgreSQL、Command、Gradleプラグインの検査は880件の成功を維持しています（変更のないタスクはup-to-dateでした）。Yugabyteのassembleも成功しています。
[配置のコマンドと結果](../docs/compatibility-history.md#ysql-placement-metadata-and-create-ddl)を参照してください。
それ以前の広い回帰テストでは通常テスト2,738件が成功しています。[スキーマ全体の受け入れ記録](../docs/compatibility-history.md#whole-schema-and-data-acceptance-on-ysql)を参照してください。

固定の基準構成では、PostgreSQL JDBC `42.7.11`と使い捨ての単一ノードコンテナを使い、外部の認証情報やホストデータのボリュームは使いません。

- YSQL 11：`yugabytedb/yugabyte:2024.2.11.0-b36`。
- YSQL 15：`yugabytedb/yugabyte:2026.1.2.0-b137`。

```shell
./gradlew :sqlapp-core-yugabyte:test :sqlapp-core-dialect-test:yugabyteCompatibilityTest
```

モジュールのテストではSPI・解決、エンジンの境界、PostgreSQL／YSQLの共存、Provider選択、生成SQLを確認します。
任意の外部テスト`YugabyteMetadataRoundTripTest`には、`SQLAPP_YSQL_JDBC_URL`、`SQLAPP_YSQL_USER`、`SQLAPP_YSQL_PASSWORD`が必要です。
ランダムなスキーマを作成・削除するため、明示的に許可された使い捨てDBに対してだけ実行してください。
このマトリクスでは過去のPostgreSQLサーバーや、他のYugabyteDBリリースは検証していません。
エンジン別や対象を絞ったコマンドは[統合テストガイド](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility)を参照してください。
以前の詳細なバッチ検証の証跡は[互換性の注記](../docs/compatibility.md)にあります。

対象の表・索引の配置メタデータは、Range分割境界を含めて1つの集合取得クエリで取得します。
シーケンスの設定は、両方のYSQL基準エンジンで、共通の単一クエリPostgreSQL Readerを使います。
クエリ数の検証とHASHグループ化の保持については[メタデータ監査の修正](../docs/compatibility-history.md#postgresql-family-metadata-audit-fixes-2026-10-11)を参照してください。

## sqlapp Transform {#sqlapp-transform}

VIEW、TABLE、INCREMENTALモデルは、**PG15 YSQLエンジン**上で共通のPostgreSQL Executorを使い、製品固有の所有権コメントを記録します。
PG11 YSQLは従来のメタデータとSQLの対応を維持しますが、TransformのProviderはありません。

既定の`replacement=AUTO`はYSQLではDELETEへ解決します。明示的なTRUNCATEは非トランザクション操作なので、出力の変更前に拒否します。
サーバーは`yb_ddl_transaction_block_enabled`と`yb_enable_advisory_locks`を公開して有効にし、`yb_disable_ddl_transaction_block_for_read_committed=off`にする必要があります。
sqlappはサーバーのフラグを有効化せず、これらの機能を確認します。transactional DDLはYugabyteDBのearly-access機能です。
CDCの制限を含め、ベンダーがサポートする条件でのみ有効にしてください。[transactional DDL](https://docs.yugabyte.com/stable/architecture/transactions/transactional-ddl/)を参照してください。

Runnerは実行全体に対して1つのトランザクションを所有します。YSQLはDDLとsavepointの併用を制限するため、モデルごとのsavepointは使いません。
モデルまたはデータテストに失敗した場合は、実行全体をロールバックしてください。Executorの失敗を捕捉して、同じトランザクション上でモデルの作成を続けないでください。
互換性のある既存表は、リレーションの同一性、索引、権限、依存ビューを保持します。構造の再構築と、PostgreSQL出力の未対応機能は拒否します。
ネイティブのトランザクション単位advisory lockで、sqlappの出力への書き込み実行どうしを調整します。他のアプリケーションとは調整しません。

PostgreSQLのローカルXIDでは、分散DocDBトランザクションの結果を**判定できません**。
そのため、証跡にはトランザクションIDや状態照会クエリを含めません。コミット応答を失った場合は結果が不確実なので、確認なしの再試行ではなく照合が必要です。
新たなモジュール依存やYAML形式は導入していません。

専用の使い捨てコンテナテストでは、transactional DDLを明示的に有効にした`yugabytedb/yugabyte:2026.1.2.0-b137`を使います。
製品のリリース番号はPG15エンジンのバージョンとは別です。複数ノードやマネージドサービスの動作は、別途検証する必要があります。
