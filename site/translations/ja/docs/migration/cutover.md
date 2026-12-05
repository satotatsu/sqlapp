# 移行カットオーバーの評価と承認 {#migration-cutover-assessment-and-approval}

[ドキュメント一覧](../README.md) · [移行ワークフロー](README.md)

## カットオーバーの評価と承認 {#cutover-assessment-and-approval}

カットオーバーの前に、`assessCutover(checks, lastVerifiedAt,
maximumVerificationAge)` はソースとターゲットのウォーターマークを比較し、古い検証を拒否します。レポート パスを渡して、アトミック JSON と同じ決定と測定を保持します。オーバーロードは `maxCutoverReportFileSizeBytes` も受け入れます。 `getCutoverReportFingerprint()` は書き込まれたバイトの SHA-256 値を返すため、展開の承認を正確なカットオーバーの証拠に結び付けることができます。デプロイメント境界で、`approveCutover(reportFile,
expectedReportFingerprint, maximumReportAge, maxCutoverReportFileSizeBytes)` を呼び出します。正確な最近の `READY` レポートのみを受け入れ、将来のタイムスタンプと期限切れの決定を拒否し、受け入れられた SHA-256 値を `getApprovedCutoverReportFingerprint()` を通じて公開します。この検証はファイルのみであり、ソースまたはターゲットのデータベース接続は開きません。

### 検証レポートの使用 {#using-a-verification-report}

検証時間を手動で指定しないようにするには、`assessCutover(checks, verificationReport, maximumVerificationAge,
cutoverReport)` を使用します。プランのフィンガープリントがライブ マイグレーション プランと一致する成功した検証レポートが必要であり、そのレポートの `generatedAt` を検証時間として使用します。高度なオーバーロードは、予期される検証レポート SHA-256 値と独立した入力/出力サイズ制限を受け入れます。 `getApprovedVerificationReportFingerprint()` は、既存のカットオーバー レポートの形式を変更せずに、評価で使用される正確な検証証拠を特定します。

### ポータブルなカットオーバーの証拠 {#portable-cutover-evidence}

ポータブル展開ゲートの場合は、`assessCutoverAndWriteEvidence(checks, verificationReport,
maximumVerificationAge, cutoverReport, evidenceFile)` に電話してください。追加の証拠ファイルは、マシン固有のファイル パスを埋め込むことなく、成功した検証レポート、その計画フィンガープリント、および SHA-256 によるカットオーバーの決定をリンクします。高度なオーバーロードにより、予想される検証 SHA-256 値と、3 つのファイルすべてに独立したサイズ制限が追加されます。デプロイメントステージに渡される値として `getCutoverEvidenceFingerprint()` を使用します。そのステージは `approveCutoverEvidence(evidenceFile, expectedEvidenceFingerprint,
verificationReport, cutoverReport, maximumReportAge, ...)` を呼び出します。承認は、証拠ファイルが正確で、両方の参照ファイルに記録されたバイトとメタデータがまだ残っており、検証が成功し、カットオーバーの決定が最近であり、`READY` である場合にのみ成功します。受け入れられる SHA 値は、`getApprovedCutoverEvidenceFingerprint()`、`getApprovedVerificationReportFingerprint()`、および `getApprovedCutoverReportFingerprint()` を通じて公開されます。承認はファイルのみであり、データベース接続は開きません。外部システムが 2 つのレポート間の関係をすでに保存している場合には、より単純なカットオーバー API が引き続き適しています。

### カットオーバー成果物パッケージ {#cutover-artifact-packages}

ディレクトリを成果物として転送する CI/CD システムの場合、`assessCutoverPackage(checks, verificationReport, maximumVerificationAge,
packageDirectory)` は、`verification.json`、`cutover.json`、および `evidence.json` を含む新しいディレクトリを公開します。ファイルは兄弟ステージング ディレクトリで準備され、完成したディレクトリは所定の場所に移動されます。既存の出力ディレクトリは上書きされずに拒否されます。返された `CutoverPackage.evidenceFingerprint()` は、展開の承認に含める値です。レビュー担当者は、何も承認したりデータベース接続を開いたりすることなく、`inspectCutoverPackage(packageDirectory)` を呼び出して、証拠、検証概要、カットオーバー測定値、パッケージ SHA-256 値をクロスチェックして読み取ることができます。 `approveCutoverPackage(packageDirectory,
expectedEvidenceFingerprint, maximumReportAge)` は、データベースにアクセスせずに完全なパッケージを検証します。文書化された 3 つの通常のファイルが必要であり、レポートの内容を読み取る前に欠落しているエントリ、余分なエントリ、およびシンボリック リンクの置換を拒否します。高度なオーバーロードは、予想される入力検証 SHA-256 値と独立したサイズ制限を提供します。このパッケージ API はオプションです。ファイルを個別に管理する成果物 ストアでは、個別レポート API を引き続き使用できます。すべてのファイルのみの検査および承認動作は、`MigrationCutoverArtifactService` によって実装されます。ファサードを使用しないアプリケーションは、そのサービスを直接呼び出して、同じパッケージ インベントリ、フィンガープリント、タイムスタンプ、成功検証、および `READY` チェックを保持できます。
