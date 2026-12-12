/**
 * Copyright (C) 2007-2025 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-gradle-plugin.
 *
 * sqlapp-gradle-plugin is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-gradle-plugin is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-gradle-plugin.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.gradle.plugins;

import org.gradle.api.Action;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import com.sqlapp.data.db.command.ColumnRenamesFile;
import com.sqlapp.data.db.command.SynchronizeSchemaCommand;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.gradle.plugins.properties.DataSourceTaskProperty;
import com.sqlapp.gradle.plugins.properties.EqualsHandlerTaskProperty;
import com.sqlapp.gradle.plugins.properties.SchemaOptionTaskProperty;
import com.sqlapp.gradle.plugins.properties.SqlExecutorTaskProperty;

@DisableCachingByDefault
public abstract class SynchronizeSchemaTask extends AbstractDirectoryTask<SynchronizeSchemaCommand> implements
		DataSourceTaskProperty, EqualsHandlerTaskProperty, SqlExecutorTaskProperty, SchemaOptionTaskProperty {

	public void call(Action<SynchronizeSchemaTask> cons) {
		cons.execute(this);
	}

	@Input
	public abstract Property<Boolean> getWithVersionDown();

	/**
	 * NONE (default), INFER or EXPLICIT. Use the same value as for generateDiffSql
	 * and diagnoseDdlRisk.
	 */
	@Input
	@Optional
	public abstract Property<String> getColumnRenameDetection();

	/**
	 * Column rename declarations (YAML), used with EXPLICIT. The database is the
	 * schema before the change.
	 */
	@InputFile
	@Optional
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getColumnRenamesFile();

	private EqualsHandler equalsHandler = new DefaultSchemaEqualsHandler();

	@Internal
	public EqualsHandler getEqualsHandler() {
		return equalsHandler;
	}

	public void setEqualsHandler(EqualsHandler equalsHandler) {
		this.equalsHandler = equalsHandler;
	}

	@Override
	protected void beforeRun(SynchronizeSchemaCommand command) {
		super.beforeRun(command);
		if (getColumnRenameDetection().isPresent()) {
			command.setColumnRenameDetection(ColumnRenamesFile.detection(getColumnRenameDetection().get()));
		}
		if (getColumnRenamesFile().isPresent()) {
			command.setColumnRenamesFile(getColumnRenamesFile().get().getAsFile());
		}
	}

	@Override
	protected SynchronizeSchemaCommand createCommand() {
		return new SynchronizeSchemaCommand();
	}
}
