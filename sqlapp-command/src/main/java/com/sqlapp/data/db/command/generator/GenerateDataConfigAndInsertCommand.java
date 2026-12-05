/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package com.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.sqlapp.data.db.command.generator.GenerateDataInsertCommand.RowMonitor;
import com.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import com.sqlapp.data.db.command.properties.BatchesPerCommitProperty;
import com.sqlapp.jdbc.ReleaseConnectionHandler;
import com.sqlapp.jdbc.bulk.BulkInsertMethod;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.FileUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generate Config and Data Insert Command
 */
@Getter
@Setter
public class GenerateDataConfigAndInsertCommand extends GenerateDataConfigCommand implements BatchesPerCommitProperty {
	/** query commit interval */
	private long batchesPerCommit = Long.MAX_VALUE;
	private boolean countRowsBeforeInsert = true;
	private boolean preview = false;
	private int previewLimit = 10;
	@Setter(lombok.AccessLevel.NONE)
	private List<GeneratorPreviewRow> previewRows = List.of();
	@Setter(lombok.AccessLevel.NONE)
	private List<GeneratorPreviewDiagnostic> previewDiagnostics = List.of();
	private Long randomSeed;
	private java.time.LocalDateTime baseTime;
	private boolean isCloseDataSourceInternal;
	/** Whether the insert step, which closes the DataSource, has been started. */
	@lombok.Getter(lombok.AccessLevel.NONE)
	@lombok.Setter(lombok.AccessLevel.NONE)
	private boolean insertStepStarted;
	/** Temporary directory for configuration files written during a preview. */
	@lombok.Getter(lombok.AccessLevel.NONE)
	@lombok.Setter(lombok.AccessLevel.NONE)
	private File previewDirectory;
	/** JDBC batch size. Defaults to the same value as GenerateDataInsertCommand. */
	private int dmlBatchSize = 500;
	/** How rows are written; see GenerateDataInsertCommand#setInsertMethod. */
	private BulkInsertMethod insertMethod = BulkInsertMethod.JDBC_BATCH;

	public void setInsertMethod(BulkInsertMethod insertMethod) {
		this.insertMethod = insertMethod == null ? BulkInsertMethod.JDBC_BATCH : insertMethod;
	}

	public void setInsertMethod(String insertMethod) {
		final GenerateDataInsertCommand parser = new GenerateDataInsertCommand();
		parser.setInsertMethod(insertMethod);
		this.insertMethod = parser.getInsertMethod();
	}

	/** JDBC fetch size for startValueSql and lookup queries. */
	private int fetchSize = 10000;
	private Consumer<TableGeneratorConfig> generatorConfigConsumer = t -> {
	};
	private RowMonitor rowMonitor = new RowMonitor();
	private BiConsumer<GenerateDataInsertCommand, List<File>> after = (command, files) -> {
	};

	@Override
	protected void initialize() {
		previewRows = List.of();
		previewDiagnostics = List.of();
		if (preview && previewLimit <= 0) {
			throw new IllegalArgumentException("previewLimit must be greater than zero");
		}
		super.initializeContext();
		isCloseDataSourceInternal = isCloseDataSource();
		this.setCloseDataSource(false);
	}

	@Override
	protected void doRunAfter(List<File> files) {
		GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		// The configuration step keeps the DataSource open; the insert step is the last
		// step and applies the caller's closeDataSource setting.
		insertStepStarted = true;
		command.setReleaseConnectionHandler(getReleaseConnectionHandler());
		command.setReleaseConnectionAndCloseDataSourceHandler(getReleaseConnectionAndCloseDataSourceHandler());
		command.setCloseDataSource(isCloseDataSourceInternal);
		final Map<String, List<TableGeneratorConfig>> map = CommonUtils.map();
		for (File file : files) {
			if (!command.getFileFilter().test(file)) {
				continue;
			}
			final TableGeneratorConfig config = this.getGeneratorConfigFactory().fromFile(file);
			generatorConfigConsumer.accept(config);
			command.addTableGeneratorConfig(config, map);
		}
		command.setTableConfigs(map);
		command.setDataSource(getDataSource());
		command.setCountRowsBeforeInsert(countRowsBeforeInsert);
		command.setPreview(preview);
		command.setPreviewLimit(previewLimit);
		command.setRandomSeed(randomSeed);
		command.setBaseTime(baseTime);
		command.setBatchesPerCommit(this.getBatchesPerCommit());
		command.setDmlBatchSize(dmlBatchSize);
		command.setCommitLogEnabled(this.isCommitLogEnabled());
		// Messages of the insert step go to the same destination as this command's.
		command.setOut(this.getOut());
		command.setErr(this.getErr());
		command.setConsoleOutputLevel(this.getConsoleOutputLevel());
		command.setFetchSize(this.getFetchSize());
		command.setInsertMethod(this.getInsertMethod());
		command.setRowMonitor(this.getRowMonitor());
		try {
			command.run();
		} finally {
			previewRows = command.getPreviewRows();
			previewDiagnostics = command.getPreviewDiagnostics();
		}
		after.accept(command, files);
	}

	@Override
	protected void doRun() {
		insertStepStarted = false;
		previewDirectory = null;
		Throwable failure = null;
		try {
			if (preview) {
				// Preview must not change configuration files in outputDirectory. Existing
				// files are still read when overwriteMode is SKIP.
				previewDirectory = Files.createTempDirectory("sqlapp-generator-preview").toFile();
			}
			super.doRun();
		} catch (IOException e) {
			failure = e;
			throw new UncheckedIOException(e);
		} catch (RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			if (previewDirectory != null) {
				FileUtils.remove(previewDirectory);
				previewDirectory = null;
			}
			this.setCloseDataSource(isCloseDataSourceInternal);
			if (!insertStepStarted && isCloseDataSourceInternal) {
				closeDataSourceQuietly(failure);
			}
		}
	}

	@Override
	protected File getWriteDirectory(File outputDirectory) {
		return previewDirectory != null ? previewDirectory : outputDirectory;
	}

	/**
	 * Closes the DataSource when the configuration step failed before the insert
	 * step, which would otherwise have closed it.
	 */
	private void closeDataSourceQuietly(Throwable failure) {
		final ReleaseConnectionHandler handler = getReleaseConnectionAndCloseDataSourceHandler();
		if (handler == null || getDataSource() == null) {
			return;
		}
		try {
			handler.accept(getDataSource(), null);
		} catch (SQLException | RuntimeException e) {
			if (failure != null) {
				failure.addSuppressed(e);
			} else {
				logger.warn("Failed to close DataSource", e);
			}
		}
	}

	/**
	 * JDBCのバッチ実行のサイズを設定します
	 * 
	 * @param dmlBatchSize JDBCのバッチ実行のサイズ
	 */
	public void setDmlBatchSize(int dmlBatchSize) {
		this.dmlBatchSize = dmlBatchSize;
	}
}
