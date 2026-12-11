# sqlapp-elk-svg {#sqlapp-elk-svg}

共通SchemaモデルからSVG ER図を生成します。

```java
TableSvgCreator creator = new TableSvgCreator(SVGDrawMode.NORMAL, NameMode.LOGICAL);
TableSvgCreator.SVGResult result = creator.generateSchemaSvg(schemas);
String svg = result.getImage();
```

schemaの背景を付けずにテーブルを選択する場合は`generateSvg(tables)`を使います。
`NameMode.LOGICAL`はschema・テーブル・列のラベルに表示名を使い、未設定なら物理名へフォールバックします。
`SVGDrawMode.SIMPLE`は列の詳細を省略します。

名前、列の詳細、URLは未エスケープの通常の文字列で渡します。rendererがXMLテキストと属性をエスケープします。
カスタム列builderと`setUrlFunction`の結果も同様で、埋め込まれたマークアップはテキストとして描画されます。
SVGの数値出力はデフォルトの書式ロケールに依存しません。

要素IDには`sqlapp-elk-`という接頭辞が付きます（`sqlapp-elk-many`などのmarker、`sqlapp-elk-schema-0-PUBLIC`などのschemaグループ）。
schema名がmarkerのIDと衝突することはありません。schemaグループIDは位置ごとに一意となり、元のschema名は`data-schema`属性に入ります。
同じHTMLページへ複数の図をインライン埋め込みする場合は、`setIdPrefix`で別々のIDを指定してください。

`setColumnFilterEnabled(false)`は、描画、テーブル高、関連の接続位置に対する列フィルターを無効にします。
schemaのcanvas境界には空のschema背景も含まれ、`setPadding`が適用されます。そのため、canvas寸法は以前の出力と異なる場合があります。
公開メソッドのシグネチャと設定形式は変更されません。座標と寸法には引き続きフォントメトリクスとELKレイアウトが影響します。
