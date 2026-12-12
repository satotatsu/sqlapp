/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

/**
 * This file is part of sqlapp.
 *
 * sqlapp is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.command.export;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.generator.GenerateDataConfigAndInsertCommand;
import com.sqlapp.data.db.command.generator.GenerateDataInsertCommand.RowMonitor;
import com.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import com.sqlapp.data.db.command.test.AbstractDbCommandTest;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.rowiterator.DataFormat;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;
import com.zaxxer.hikari.HikariDataSource;

public class ExportDataCommandTest extends AbstractDbCommandTest {

	private String username;
	private String password;

//	private File directoryPath = new File("./");
	@TempDir
	private File directoryPath;

	public ExportDataCommandTest() {
		url = getTestProp("jdbc.url");
		username = getTestProp("jdbc.username");
		password = getTestProp("jdbc.password");
	}

	@Test
	public void testRunExcel() throws ParseException, IOException, SQLException {
		testRun(DataFormat.EXCEL);
	}

	@Test
	public void testRunCsv() throws ParseException, IOException, SQLException {
		testRun(DataFormat.CSV);
	}

	@Test
	public void testRunJson() throws ParseException, IOException, SQLException {
		testRun(DataFormat.JSON);
	}

	@Test
	public void testRunJsonl() throws ParseException, IOException, SQLException {
		testRun(DataFormat.JSONL);
	}

	// @Test
	public void testRunYaml() throws ParseException, IOException, SQLException {
		testRun(DataFormat.YAML);
	}

	private void testRun(DataFormat outputFileType) throws ParseException, IOException, SQLException {
		if (CommonUtils.isEmpty(this.getUrl())) {
			return;
		}
		HikariDataSource ds = newInternalDataSource();
		generetaInsert(ds, dataSource -> {
			final ExportDataCommand command = new ExportDataCommand();
			command.setOutputFileType(outputFileType);
			command.setDataSource(dataSource);
			command.setOutputDirectory(directoryPath);
			command.setUseSchemaNameDirectory(false);
			command.setIncludeSchemas("PUBLIC");
			command.setIncludeTables("TAB1");
			command.setOnlyCurrentSchema(false);
			command.setCloseDataSource(false);
			command.run();
		});
	}

	private String createSql = """
			CREATE TABLE TAB1
			(
			    DATE_COL DATE
			    , TIME_COL TIME
			    , TIMESTAMP_COL TIMESTAMP
			    , TINYINT_COL TINYINT
			    , SMALLINT_COL SMALLINT
			    , INTEGER_COL INTEGER
			    , BIGINT_COL BIGINT
			    , NUMERIC_COL NUMERIC(5,3)
			    , FLOAT_COL FLOAT
			    , DOUBLE_COL DOUBLE
			    , BOOLEAN_COL BOOLEAN
			    , CHAR_COL CHAR(10)
			    , VARCHAR_COL VARCHAR(15)
			    , INTEGER_VALUES_COL INTEGER
			    , NUMERIC_VALUES_COL NUMERIC(10,3)
			    , DOUBLE_VALUES_COL DOUBLE
			    , VARCHAR_VALUES_COL VARCHAR(20)
			    , INTEGER_GROUP_COL INTEGER
			    , VARCHAR_GROUP_COL VARCHAR(12)
			    , VARCHAR_EXPRESSION VARCHAR(15)
			    , CONSTRAINT PK_TAB1 PRIMARY KEY( INTEGER_COL )
			)
			""";

	private void generetaInsert(HikariDataSource ds, Consumer<DataSource> cons) throws SQLException {
		try {
			GenerateDataConfigAndInsertCommand command = new GenerateDataConfigAndInsertCommand();
			command.setDataSource(ds);
			command.setDmlBatchSize(1);
			// ds is used after run() and closed in finally.
			command.setCloseDataSource(false);
			command.setIncludeTables("TAB1");
			command.setOutputDirectory(directoryPath);
			command.setRowMonitor(rowMonitor);
			this.dropTables(ds, "TAB1");
			String sql = createSql;
			this.executeSql(ds, sql);
			// command.setConsoleOutputLevel(ConsoleOutputLevel.DEBUG);
			command.run();
			cons.accept(ds);
			this.dropTables(ds, "TAB1");
		} finally {
			ds.close();
		}
	}

	private RowMonitor rowMonitor = new RowMonitor() {
		@Override
		public void handle(final TableGeneratorConfig tableConfig, final Map<String, Object> resultSetValueMap,
				long readRowCount, long dataSourceRowNumber, long generatedCount, long updatedRowCount,
				Map<String, Object> covertedColumnMapping, Map<String, Object> generatedValue, final Table startTable,
				final Table table, final List<SqlNode> insertSqlNodes) {
			System.out.println("readRowCount=" + readRowCount + ", dataSourceRowNumber=" + dataSourceRowNumber);
		}
	};

	/**
	 * @return the url
	 */
	@Override
	public String getUrl() {
		return url;
	}

	/**
	 * @return the username
	 */
	@Override
	public String getUsername() {
		return username;
	}

	/**
	 * @param username the username to set
	 */
	public void setUsername(final String username) {
		this.username = username;
	}

	/**
	 * @return the password
	 */
	@Override
	public String getPassword() {
		return password;
	}

	/**
	 * @param password the password to set
	 */
	public void setPassword(final String password) {
		this.password = password;
	}

	/**
	 * @param url the url to set
	 */
	public void setUrl(final String url) {
		this.url = url;
	}

}
