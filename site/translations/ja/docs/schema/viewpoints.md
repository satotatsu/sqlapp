# Schema Viewpoints {#schema-viewpoints}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

Schema Viewpointsは、sqlappのSchemaモデルから、安定して再利用できるテーブルの部分集合を定義します。
同じYAMLファイルを使って、HTMLドキュメントとレガシーローダー生成の対象テーブルを選択できます。

```yaml
format: sqlapp-schema-viewpoints
version: 1
viewpoints:
  - id: company-migration
    name: Company migration
    description: Tables used by the company hierarchy migration
    color: "#dbeafe"
    tables:
      - PUBLIC.COMPANY_MASTER
      - PUBLIC.EMPLOYEE_LIST

  - id: payroll
    name: Payroll
    description: Tables used by payroll processing
    tables:
      - PUBLIC.EMPLOYEE_LIST
      - PUBLIC.PAYROLL_INFO
```

`id`は公開設定の識別子であり、一意で安定している必要があります。
テーブルの参照には`table`、`schema.table`、`catalog.schema.table`を使用できます。
修飾しない名前は、解決先がちょうど1テーブルになる場合だけ受け付けます。参照先がない場合や曖昧な場合はエラーになります。
ひとつのテーブルを複数のViewpointに所属させることができます。

## HTMLドキュメント {#html-documentation}

`GenerateHtmlDocsCommand`の`viewpointsFile`を設定します。
生成ドキュメントにはCatalogのすべてのテーブルが残ります。リレーションページには、Viewpointごとのタブ、論理名・全列のER図、説明が追加されます。
Catalog全体のタブでは、既存の簡易・全列および物理名・論理名の切替を引き続き使用できます。
テーブルの詳細ページにも、そのテーブルを含むすべてのViewpointと、対応する説明・ER図が表示されます。

ひとつのViewpointセクションだけを生成するときは`viewpointId`を指定します。Gradleタスクも同じプロパティを公開します。

## レガシーローダーの生成 {#legacy-loader-generation}

`GenerateLegacyRdbLoaderCommand`と`GenerateLegacyRdbLoaderTask`では、`viewpointsFile`と`viewpointId`でひとつのViewpointを選択します。
必要な階層の祖先は既定で追加されます。Loader固有の`includeViewpointAncestors`を`false`にすると、祖先の不足をエラーとして扱います。

生成するロード計画には次の情報を記録します。

- ViewpointのID。
- Viewpointファイルのパスとフィンガープリント。
- 直接解決したテーブルの識別情報。
- 祖先を補完した後の最終的なデータセットID。

`LoadLegacyHierarchyCommand`は、記録されたViewpointファイルのフィンガープリントを検証します。
そのため、選択条件の変更を既存のロード計画に黙って適用することはできません。
