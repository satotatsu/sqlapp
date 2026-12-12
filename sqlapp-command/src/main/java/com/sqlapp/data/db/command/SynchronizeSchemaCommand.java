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

package com.sqlapp.data.db.command;

import java.io.File;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.Options;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * スキーマ同期コマンド
 * <p>
 * The database is the schema before the change and the Schema XML is the schema
 * after it. With {@code EXPLICIT} and a declaration file, declared columns are
 * renamed instead of dropped and added. The declarations are checked against
 * every object before any SQL runs.
 * </p>
 *
 * @author tatsuo satoh
 * 
 */
@Getter
@Setter
public class SynchronizeSchemaCommand extends AbstractSynchronizeCommand {

	/**
	 * NONE, INFER or EXPLICIT; {@code null} keeps the mode of the equals handler.
	 */
	private ColumnRenameDetection columnRenameDetection;

	/**
	 * Column rename declarations (YAML), used with EXPLICIT; {@code null} keeps the
	 * declarations of the equals handler.
	 */
	private File columnRenamesFile;

	/** Result of checking the declarations in the last run. */
	@Setter(AccessLevel.NONE)
	private ColumnRenameDeclarations.Check columnRenameCheck = ColumnRenameDeclarations.Check.EMPTY;

	/** The handler of the current run, with the rename settings applied. */
	@Getter(AccessLevel.NONE)
	@Setter(AccessLevel.NONE)
	private EqualsHandler runEqualsHandler;

	public SynchronizeSchemaCommand() {
		this.setEqualsHandler(new DefaultSchemaEqualsHandler());
	}

	@Override
	protected EqualsHandler diffEqualsHandler() {
		runEqualsHandler = ColumnRenamesFile.apply(getEqualsHandler(), columnRenameDetection, columnRenamesFile);
		return runEqualsHandler;
	}

	@Override
	protected List<DbObjectDifference> getTarget(final List<DbCommonObject<?>> totalObjects,
			final Connection connection, final Dialect dialect) {
		columnRenameCheck = ColumnRenameDeclarations.Check.EMPTY;
		final List<DbObjectDifference> diffList = super.getTarget(totalObjects, connection, dialect);
		final List<DbCommonObject<?>> originals = new ArrayList<>();
		final List<DbCommonObject<?>> targets = new ArrayList<>();
		for (final DbObjectDifference diff : diffList) {
			if (diff.getOriginal() != null) {
				originals.add(diff.getOriginal());
			}
			if (diff.getTarget() != null) {
				targets.add(diff.getTarget());
			}
		}
		columnRenameCheck = runEqualsHandler.getColumnRenameDeclarations().checkAll(originals, targets);
		for (final ColumnRenameDeclarations.Warning warning : columnRenameCheck.warnings()) {
			this.warn(warning.code() + ": " + warning.message());
		}
		return diffList;
	}

	@Override
	protected void handle(final DbObjectDifference diff, final SqlFactoryRegistry operationRegistry,
			final Connection connection, final Dialect dialect) throws Exception {
		final SqlFactory<?> operation;
		if (diff.getOriginal() == null) {
			operation = operationRegistry.getSqlFactory(diff.getTarget(), SqlType.CREATE);
		} else {
			operation = operationRegistry.getSqlFactory(diff, SqlType.ALTER);
		}
		final Options operationOption = operation.getOptions().clone();
		operation.setOptions(operationOption);
		final List<SqlOperation> operations = operation.createDiffSql(diff);
		getSqlExecutor().execute(operations);
	}
}
