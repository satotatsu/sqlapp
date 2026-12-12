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
import java.util.List;

import com.sqlapp.data.db.command.properties.EqualsHandlerProperty;
import com.sqlapp.data.db.command.properties.SchemaOptionsProperty;
import com.sqlapp.data.db.command.properties.SqlFactoryRegistryProperty;
import com.sqlapp.data.db.sql.Options;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DbObject;
import com.sqlapp.data.schemas.DbObjectCollection;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DbObjectDifferenceCollection;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.State;
import com.sqlapp.util.CommonUtils;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/**
 * 差分Operation生成コマンド
 * 
 * @author tatsuo satoh
 *
 */
@Getter
@Setter
public class GenerateDiffSqlCommand extends AbstractSqlGenerateCommand
		implements SchemaOptionsProperty, EqualsHandlerProperty, SqlFactoryRegistryProperty {
	/**
	 * Output originalFilePath
	 */
	private DbCommonObject<?> original;
	/**
	 * Output targetFilePath
	 */
	private DbCommonObject<?> target;

	private EqualsHandler equalsHandler = new DefaultSchemaEqualsHandler();

	private SqlFactoryRegistry sqlFactoryRegistry;

	private List<SqlOperation> sqlOperations = CommonUtils.list();;

	private Options schemaOptions = new Options();

	/**
	 * NONE, INFER or EXPLICIT; {@code null} keeps the mode of the equals handler.
	 */
	private ColumnRenameDetection columnRenameDetection;

	/**
	 * Column rename declarations (YAML), used with EXPLICIT; {@code null} keeps the
	 * declarations of the equals handler.
	 */
	private File columnRenamesFile;

	/** True after an odd number of {@link #swap()} calls. */
	@Setter(AccessLevel.NONE)
	private boolean swapped;

	/** Result of checking the declarations in the last run. */
	@Setter(AccessLevel.NONE)
	private ColumnRenameDeclarations.Check columnRenameCheck = ColumnRenameDeclarations.Check.EMPTY;

	@SuppressWarnings({ "rawtypes", "unchecked" })
	@Override
	protected void doRun() {
		sqlOperations = CommonUtils.list();
		final EqualsHandler equalsHandler = equalsHandler();
		if (this.getTarget() instanceof DbObject) {
			final DbObject original = (DbObject) this.getOriginal();
			final DbObject target = (DbObject) this.getTarget();
			final DbObjectDifference difference = original.diff(target, equalsHandler);
			final SqlFactoryRegistry sqlFactoryRegistry = getSqlFactoryRegistry(target);
			if (this.getSchemaOptions() != null) {
				sqlFactoryRegistry.setOptions(this.getSchemaOptions());
			}
			final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
			sqlOperations.addAll(sqlFactory.createDiffSql(difference));
		} else {
			final DbObjectCollection original = (DbObjectCollection) this.getOriginal();
			final DbObjectCollection target = (DbObjectCollection) this.getTarget();
			final DbObjectDifferenceCollection differences = original.diff(target, equalsHandler);
			final SqlFactoryRegistry sqlFactoryRegistry = getSqlFactoryRegistry(target);
			if (this.getSchemaOptions() != null) {
				sqlFactoryRegistry.setOptions(this.getSchemaOptions());
			}
			for (final DbObjectDifference difference : differences.getList(State.Deleted)) {
				final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
				sqlOperations.addAll(sqlFactory.createDiffSql(difference));
			}
			for (final DbObjectDifference difference : differences.getList(State.Added, State.Modified)) {
				final SqlFactory<?> sqlFactory = getSqlFactory(sqlFactoryRegistry, difference);
				sqlOperations.addAll(sqlFactory.createDiffSql(difference));
			}
		}
	}

	/**
	 * The handler with the rename settings applied. After {@link #swap()} the
	 * declarations are reversed, so that version-down SQL renames the columns back.
	 */
	private EqualsHandler equalsHandler() {
		EqualsHandler handler = ColumnRenamesFile.apply(getEqualsHandler(), columnRenameDetection, columnRenamesFile);
		if (swapped) {
			handler.setColumnRenameDeclarations(handler.getColumnRenameDeclarations().reversed());
		}
		columnRenameCheck = handler.getColumnRenameDeclarations().check(this.getOriginal(), this.getTarget());
		for (final ColumnRenameDeclarations.Warning warning : columnRenameCheck.warnings()) {
			this.warn(warning.code() + ": " + warning.message());
		}
		return handler;
	}

	private SqlFactory<?> getSqlFactory(final SqlFactoryRegistry sqlFactoryRegistry,
			final DbObjectDifference difference) {
		return sqlFactoryRegistry.getSqlFactory(difference);
	}

	/**
	 * swap original and target
	 */
	public void swap() {
		final DbCommonObject<?> original = this.original;
		final DbCommonObject<?> target = this.target;
		this.original = target;
		this.target = original;
		this.swapped = !this.swapped;
	}

}
