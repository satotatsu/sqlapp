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

package com.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;

import com.sqlapp.data.db.command.AbstractCommand;
import com.sqlapp.data.db.command.dataconfig.ConfigFileType;
import com.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import com.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import com.sqlapp.data.db.command.properties.DirectoryProperty;
import com.sqlapp.data.db.command.properties.FileFilterProperty;
import com.sqlapp.data.db.command.properties.FileTypeProperty;
import com.sqlapp.data.db.command.properties.FilesProperty;
import com.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
import com.sqlapp.data.db.command.properties.OutputDirectoryProperty;
import com.sqlapp.data.db.command.properties.RecursiveProperty;
import com.sqlapp.data.db.command.properties.RemoveOriginalFileProperty;
import com.sqlapp.exceptions.InvalidPropertyException;
import com.sqlapp.util.CommonUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generate Data and Insert Command
 */
@Getter
@Setter
public class ConvertGeneratorConfigCommand extends AbstractCommand
		implements DirectoryProperty, OutputDirectoryProperty, FileFilterProperty, GeneratorConfigFactoryProperty,
		RecursiveProperty, RemoveOriginalFileProperty, FilesProperty, FileTypeProperty {
	/** input files */
	private List<File> files = null;
	/** input file directory */
	private File directory = null;
	/** input file directory */
	private File outputDirectory;
	/** TableDataGeneratorConfigFactory */
	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();
	/** recursive */
	private boolean recursive = false;
	/** deleteOriginalFile */
	private boolean removeOriginalFile = false;
	/** file filter */
	private Predicate<File> fileFilter = f -> true;
	/** fileType */
	private String fileType = "xlsx";
	/** locale */
	private Locale locale = Locale.getDefault();

	public ConvertGeneratorConfigCommand() {
	}

	@Override
	protected void doRun() {
		final List<TableGeneratorConfig> tableConfigs;
		final ConfigFileType configFileType = ConfigFileType.parse(this.getFileType());
		if (configFileType == null) {
			throw new InvalidPropertyException("fileType", this.getFileType());
		}
		try {
			tableConfigs = readConfig();
		} catch (EncryptedDocumentException | InvalidFormatException | IOException e) {
			throw new RuntimeException(e);
		}
		if (tableConfigs.isEmpty()) {
			if (directory != null) {
				info("File not found. configDirectory=" + directory.getAbsolutePath());
			} else {
				info("File not found.");
			}
			return;
		}
		if (this.getFileType() == null) {
			info("Convert file type is null.");
			return;
		}
		for (TableGeneratorConfig config : tableConfigs) {
			if (config.getFileType() == configFileType) {
				continue;
			}
			final File original = config.getFile();
			try {
				config.setFileType(configFileType);
				final File outputDir = resolveOutputDirectory(original.getParentFile());
				final File written = generatorConfigFactory.writeFile(outputDir, locale, config, baseName(original));
				if (isRemoveOriginalFile() && !isSameFile(original, written)) {
					Files.delete(original.toPath());
				}
			} catch (IOException e) {
				logger.error(e.getMessage(), e);
				getExceptionHandler().handle(e);
			}
		}
	}

	/**
	 * Keeps the file name (without extension) so that a configuration whose file
	 * name differs from the table name, such as SCHEMA.TABLE, is not merged with
	 * another one.
	 */
	private static String baseName(File file) {
		final String name = file.getName();
		final int index = name.lastIndexOf('.');
		return index > 0 ? name.substring(0, index) : name;
	}

	private static boolean isSameFile(File a, File b) throws IOException {
		if (!a.exists() || !b.exists()) {
			return false;
		}
		return Files.isSameFile(a.toPath(), b.toPath());
	}

	/**
	 * Resolves the output directory, keeping the relative directory below
	 * {@code directory} when converting recursively.
	 */
	private File resolveOutputDirectory(File configDir) {
		if (this.outputDirectory == null) {
			return configDir;
		}
		if (this.directory == null) {
			return this.outputDirectory;
		}
		final Path base = this.directory.toPath().toAbsolutePath().normalize();
		final Path current = configDir.toPath().toAbsolutePath().normalize();
		if (!current.startsWith(base)) {
			return this.outputDirectory;
		}
		final Path relative = base.relativize(current);
		if (relative.toString().isEmpty()) {
			return this.outputDirectory;
		}
		return this.outputDirectory.toPath().resolve(relative).toFile();
	}

	private List<TableGeneratorConfig> readConfig()
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		if (this.getFiles() != null) {
			// ファイルがある場合はファイル優先
			final List<TableGeneratorConfig> ret = CommonUtils.list();
			for (File file : files) {
				addTableGeneratorConfig(file, ret);
			}
			return ret;
		}
		if (this.getDirectory() == null) {
			return Collections.emptyList();
		}
		final File[] files = this.getDirectory().listFiles();
		if (files == null) {
			return Collections.emptyList();
		}
		final List<TableGeneratorConfig> ret = CommonUtils.list();
		for (File file : files) {
			addTableGeneratorConfig(file, ret);
		}
		return ret;
	}

	private void addTableGeneratorConfig(File file, final List<TableGeneratorConfig> list) {
		if (file.isFile()) {
			if (!this.getFileFilter().test(file)) {
				return;
			}
			final TableGeneratorConfig config = this.getGeneratorConfigFactory().fromFile(file);
			if (config != null) {
				list.add(config);
			}
		} else {
			if (!this.isRecursive()) {
				return;
			}
			final File[] children = file.listFiles();
			if (children == null) {
				return;
			}
			for (File child : children) {
				addTableGeneratorConfig(child, list);
			}
		}
	}

	@Override
	public Predicate<File> getFileFilter() {
		return fileFilter;
	}

	@Override
	public void setFileFilter(Predicate<File> fileFilter) {
		this.fileFilter = fileFilter;
	}

	@Override
	public void setFileType(String fileType) {
		this.fileType = fileType;
	}

	public void setFileType(ConfigFileType fileType) {
		this.fileType = fileType.toString();
	}
}
