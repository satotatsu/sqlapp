import java.io.File;

import com.sqlapp.data.db.command.diagnostics.CheckSchemaDriftCommand;
import com.sqlapp.data.db.command.diagnostics.DiagnoseDdlRiskCommand;

/**
 * Runs the DDL risk diagnostics and the schema drift match check on the
 * fictional Schema XML in this directory and writes JSON, Markdown and SARIF
 * reports. No database is used.
 *
 * <p>
 * Arguments: example directory, output directory, SARIF base directory (the
 * repository root).
 * </p>
 */
public final class RunDiagnostics {
	private RunDiagnostics() {
	}

	public static void main(final String[] args) {
		final File example = new File(args[0]);
		final File output = new File(args[1]);
		final File base = new File(args[2]);

		final DiagnoseDdlRiskCommand ddlRisk = new DiagnoseDdlRiskCommand();
		ddlRisk.setBeforeSchemaFile(new File(example, "before.xml"));
		ddlRisk.setAfterSchemaFile(new File(example, "after.xml"));
		ddlRisk.setPolicyFile(new File(example, "ddl-risk-policy.yaml"));
		ddlRisk.setReportFile(new File(output, "ddl-risk.json"));
		ddlRisk.setMarkdownReportFile(new File(output, "ddl-risk.md"));
		ddlRisk.setSarifReportFile(new File(output, "ddl-risk.sarif"));
		ddlRisk.setSarifBaseDirectory(base);
		ddlRisk.run();

		final CheckSchemaDriftCommand drift = new CheckSchemaDriftCommand();
		drift.setExpectedSchemaFile(new File(example, "after.xml"));
		drift.setActualSchemaFile(new File(example, "actual.xml"));
		drift.setPolicyFile(new File(example, "schema-drift-policy.yaml"));
		drift.setReportFile(new File(output, "schema-drift.json"));
		drift.setMarkdownReportFile(new File(output, "schema-drift.md"));
		drift.setSarifReportFile(new File(output, "schema-drift.sarif"));
		drift.setSarifBaseDirectory(base);
		drift.run();

		System.out.println("DDL risk findings: " + ddlRisk.getResult().findings().size()
				+ ", schema drift findings: " + drift.getResult().findings().size() + ", reports: " + output);
	}
}
