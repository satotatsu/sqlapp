# sqlapp-gradle-pluginの開発指示 {#sqlapp-gradle-plugin-development-instructions}

この指示は、リポジトリルートの`AGENTS.md`を補足します。

## タスク設計 {#task-design}

- タスク名とプロパティを利用者向け公開APIとして扱う。
- 1.0までは、設計が良くなる場合は名前を変更・削除してよい。変更を報告し、`docs/upgrading.md`に記録する。
- コマンドプロパティには、`Property<T>`、`RegularFileProperty`、`DirectoryProperty`、`ListProperty<T>`などの適切なGradle遅延評価型を使う。
- `@Input`、`@InputFile`、`@OutputDirectory`、任意性、パスの感度に関するアノテーションを正確に宣言する。
- 任意指定やデフォルト動作には妥当なconventionを設定する。
- プロパティの対応付けは`beforeRun`で行い、業務ロジックを重複させない。
- APIの利用時は対応するGradleバージョンを考慮する。

## テスト {#testing}

- タスクの登録、convention、プロパティの対応付けをテストする。
- タスク実行やプラグイン動作の検証に必要な場合はGradle TestKitを使う。
- 対象を絞ったプラグインテストに加え、対応するコマンドテストも実行する。

## ドキュメント {#documentation}

- Gradleタスクの追加・変更時は、このリポジトリのタスクリファレンスを更新する。
- 利用者向けの変更では、`examples/gradle/`の実行可能な例を追加・更新する。
- 文書のプロパティ名、型、convention、必須条件、入力、出力を実装と一致させる。
- `examples/gradle/`は独立して実行可能に保ち、ルートのマルチプロジェクトビルドに含めない。
