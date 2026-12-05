# 値の変換(`sqlapp-core`) {#value-conversion-sqlapp-core}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

`Converters` は、スカラー値、配列、コレクション、JDBC 値、および選択された日付/時刻型を変換するための共通のエントリ ポイントです。これは、sqlapp のファイルおよびデータベースのワークフローによって使用され、アプリケーション コードから直接呼び出すこともできます。

コンバーターの設定を変更する場合は、別のインスタンスを使用してください。これにより、ローカルの書式設定とデフォルト値の選択が、共有デフォルト レジストリを使用するコードに影響を与えなくなります。

```java
import java.math.BigDecimal;
import java.util.List;

import com.sqlapp.data.converter.Converters;

Converters converters = new Converters();

Character letter = converters.convertObject("日", Character.class);
char[] text = converters.convertObject("日本語", char[].class);
boolean[] flags = converters.convertObject(
        List.of("yes", "off"), boolean[].class);
Number number = converters.convertObject("12.50", Number.class);

assert number instanceof BigDecimal;
```

`Converters.getDefault()` は、共有のデフォルト レジストリを返します。アプリケーションが組み込みの動作のみを使用する場合に適しています。コンバータを交換したりデフォルトを変更したりする前に、`new Converters()` を優先してください。

## 一般的な変換動作 {#common-conversion-behavior}

 | ターゲット | 受け入れられた入力と結果 | 
|---|---|
 | `Character` / `char` | UTF-16 コード単位を 1 つだけ含む `Character` または `CharSequence` | 
 | `Character[]` | 配列、コレクション、反復可能、JDBC 配列、または 1 つのスカラー値。 null 要素は保持されます | 
 | `char[]` | 完全な `CharSequence`、または配列、コレクション、反復可能配列、または JDBC 配列からの要素変換 | 
 | `Boolean` とブール配列 | Boolean 値と、`true`/`false`、`yes`/`no`、`1`/`0` などの設定されたテキスト/数値形式 | 
 | `Number` | 既存の `Number` 値、または構成された数値クラスに解析された他の値。デフォルトは`BigDecimal`です | 
 | Java列挙型 | レジストリの列挙型変換設定に従う列挙型名 | 
 | `MonthDay`, `Month`, `DayOfWeek` | ISO テキスト、サポートされている数値、または必須フィールドを含む日付/時刻入力 | 

プリミティブ ターゲットには null を含めることはできません。 null 要素は、`char` の場合は `\0`、`boolean` の場合は `false` など、基本的なデフォルトになります。ラッパー配列は null 要素を保持します。アレイ全体の null 入力は、設定された既定の動作に従い、別のデフォルトが指定されていない限り、null になります。

配列変換は新しい配列を返します。 `Supplier` によって提供される構成済みの配列のデフォルトは、デフォルトが要求されたときに評価され、返された配列がコピーされます。

## Character変換 {#character-conversion}

`Character` は 1 つの UTF-16 コード単位を表します。空の入力では、構成されたデフォルトが生成されます。最初は、`Character` の場合は null、`char` の場合は `\0` です。空白は文字であり、保持されます。

サロゲート ペアで表される補足 Unicode コード ポイントを含む、複数のコード単位を含む入力は、1 つの `Character` に変換できません。このようなテキストには `String` または `char[]` を使用します。

```java
Character space = converters.convertObject(" ", Character.class);
char[] supplementary = converters.convertObject("𠮷", char[].class);
```

数値入力は文字コードとして解釈されません。無効なスカラー入力では、切り捨てられるのではなく、`ConverterException` が発生します。

## Boolean 配列 {#boolean-arrays}

Boolean 配列は、すべての要素に対して構成されたスカラー `BooleanConverter` を再利用します。これにより、受け入れられる true/false トークンと、スカラー変換と配列変換の間での不明な値の処理の一貫性が維持されます。

```java
Boolean[] nullable = converters.convertObject(
        List.of("true", "0"), Boolean[].class);
boolean[] primitive = converters.convertObject(
        new String[] { "yes", "no" }, boolean[].class);
```

null 要素を false と区別できるようにする必要がある場合は、`Boolean[]` を使用します。

## 数値変換 {#number-conversion}

`Number` ターゲットは、レジストリの `NumberConverter` を使用します。既存の `Number` インスタンスは保持されます。サポートされているその他の値は、構成された数値クラスに変換され、デフォルトは `BigDecimal` になります。

```java
Number decimal = converters.convertObject("42.25", Number.class);
```

アプリケーションで別の既定の数値表現または数値形式が必要な場合は、独立した `Converters` インスタンスで `setNumberConverter(...)` を使用します。具体的な数値ターゲットへの変換では、対応するコンバーターと範囲のルールが引き続き使用されます。無効な形式の値、ターゲットが受け入れない小数部分、またはオーバーフローがある場合は、`ConverterException` が発生します。

## 月、日、曜日タイプ {#month-day-and-weekday-types}

```java
import java.time.DayOfWeek;
import java.time.Month;
import java.time.MonthDay;
import java.util.List;

MonthDay anniversary = converters.convertObject("--02-29", MonthDay.class);
Month month = converters.convertObject(12, Month.class);       // DECEMBER
DayOfWeek day = converters.convertObject(1, DayOfWeek.class); // MONDAY
MonthDay[] dates = converters.convertObject(
        List.of("--01-01", "--12-31"), MonthDay[].class);
```

`MonthDay` は、ISO `--MM-dd` テキストを使用します。 `--02-29` などの有効な閏日テキストが受け入れられます。 `--02-30` や `--04-31` などの不可能な日付は失敗します。 Null および空白のみのテキストは、構成されたデフォルト (最初は null) を返します。

`Month` は、整数 1 から 12 を受け入れます。 `DayOfWeek` は、ISO 整数 1 から 7 を受け入れます。月曜日は 1、日曜日は 7 です。 Integer テキストも受け入れられます。小数、範囲外の値、整数のオーバーフローは切り捨てられずに失敗します。

これらのタイプは、`java.sql.Date` および必要な日付フィールドを含む `TemporalAccessor` から抽出することもできます。 `OffsetDateTime` および `ZonedDateTime` のローカル日付値は保持されます。コンバーターは、`Instant` のタイム ゾーンや欠落している日付フィールド、または不完全な時間値を作成しません。

`JANUARY` や `MONDAY` などの既存の列挙名形式は引き続き使用できます。空の列挙型テキストが null になる必要がある場合は、最初に使用する前に `setEnumEmptyToNull(true)` を呼び出します。

## オプション、サプライヤー、反復可能、および JDBC 入力 {#optional-supplier-iterable-and-jdbc-input}

コンバータは、ターゲット コンバータを適用する前に、サポートされている `Optional` および `Supplier` 入力のラップを解除します。配列コンバーターは、Java 配列、コレクション、イテラブル、および `java.sql.Array` 値を受け入れます。

JDBC 配列が使用される場合、sqlapp はその要素を読み取り、成功した変換パスと失敗した変換パスの両方で JDBC 配列を解放します。呼び出し元は、JDBC 接続、結果セット、および値を生成したステートメントに対して引き続き責任を負います。

## 障害対応 {#failure-handling}

変換失敗には `ConverterException` が使用されます。アプリケーションがそのコンバーターのフォールバック/デフォルトを意図的に構成していない限り、例外を無効な入力として扱います。すべてのテキスト値がトリミングまたは強制されるとは想定しないでください。空白、空のテキスト、null、不明なブール トークン、オーバーフロー、および不完全な日付/時刻値はターゲット固有の動作をします。

ファイル変換の場合は、ソース ファイルを置き換える前に、結果のデータを検証します。 Gradle `ConvertDataTask` は、`removeOriginalFile` が有効な場合にオリジナルを削除できます。その安全な既定のワークフローとプロパティについては、[カスタムタスクとバージョン管理された移行](../gradle-plugin/custom-tasks-and-migrations.md#convert-saved-data-files) で説明されています。

## レジストリの拡張 {#extending-the-registry}

`CharacterConverter`、`MonthDayConverter`、`MonthConverter`、`DayOfWeekConverter` などの個々のコンバーター クラスは、1 つのターゲット タイプのみが必要な場合に直接使用できます。ワークフローが複数のランタイム ソースおよびターゲット タイプにわたって一貫したディスパッチを必要とする場合は、`Converters` を使用します。

アプリケーションの初期化中に、レジストリが値を処理する前に、専用レジストリにコンバータを登録または置換します。これにより、1 つのインポートまたはエクスポート操作内で異なる変換ポリシーが混在することが回避されます。

コンバータ回帰テストでは、JDBC 配列スタブを使用し、外部データベースを必要としません。リポジトリの寄稿者は、[sqlapp のビルドとテスト](../development/build-and-test.md) で説明されているように、集中的なコンバータ テストを実行できます。
