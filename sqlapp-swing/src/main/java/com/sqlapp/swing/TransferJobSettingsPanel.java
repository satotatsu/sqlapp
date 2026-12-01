/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import java.awt.*;
import java.nio.file.*;
import java.util.function.Consumer;
import javax.swing.*;
import com.sqlapp.data.db.command.migration.transfer.*;

/**
 * Offline form over the shared immutable configuration and atomic, pinned IO.
 */
final class TransferJobSettingsPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	final JTextField targetSchema = new JTextField(24);
	final FileTransferOptionsPanel fileOptions = new FileTransferOptionsPanel();
	final JCheckBox showImportSettings = new JCheckBox("Optional import settings (no target access during Export)");
	final JPanel importSettings = new JPanel(new GridLayout(0, 1, 4, 4));
	final JTextField mappingFile = new JTextField(24);
	final JButton browseMapping = new JButton("Browse…");
	final JButton editMapping = new JButton("Edit names…");
	final JButton editTables = new JButton("Edit tables…");
	final JLabel tableCount = new JLabel(" ");
	private java.util.List<String> selectedTables = java.util.List.of();
	private final JPanel mappingRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
	final JCheckBox createMissing = new JCheckBox("Create missing target tables (the schema itself must exist)");
	final JCheckBox generatedKey = new JCheckBox("Add target-only generated PK to new tables without a primary key");
	final JTextField generatedKeyColumn = new JTextField("ID", 20);
	private final JPanel generatedKeyRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
	final JCheckBox verify = new JCheckBox("Verify copied data");
	final JComboBox<com.sqlapp.jdbc.bulk.BulkInsertMethod> insertMethod = new JComboBox<>(
			com.sqlapp.jdbc.bulk.BulkInsertMethod.values());
	final JCheckBox stagedReplace = new JCheckBox("Stage and verify data before replacing existing target rows");
	final JCheckBox incremental = new JCheckBox(
			"Copy only newer rows (INCREMENTAL): replace a window per table by a cursor column");
	/**
	 * Table, cursor column and lookback of an INCREMENTAL job; an empty cursor
	 * copies the whole table.
	 */
	final javax.swing.table.DefaultTableModel cursors = new javax.swing.table.DefaultTableModel(
			new Object[] { "Table", "Cursor column", "Lookback (PT10M or a number)" }, 0) {
		private static final long serialVersionUID = 1L;

		@Override
		public boolean isCellEditable(int row, int column) {
			return column > 0;
		}
	};
	private final JScrollPane cursorTable = new JScrollPane(new JTable(cursors));
	final JCheckBox createForeignKeys = new JCheckBox(
			"Create foreign keys on created tables (clear for an engine that is reloaded)");
	final JCheckBox schemaOnly = new JCheckBox("Schema only (no row copy)");
	final JCheckBox applyDifferences = new JCheckBox(
			"Apply differences to existing selected tables (review ALTER SQL)");
	final JCheckBox allowDestructive = new JCheckBox("Allow removals and changes that may affect existing data");
	final JCheckBox strict = new JCheckBox("Treat compatibility warnings as errors");
	final JSpinner chunk = new JSpinner(new SpinnerNumberModel(10000, 1, 1000000, 1));
	final JButton save = new JButton("Save settings");
	final JButton cancel = new JButton("Cancel");
	final JLabel status = new JLabel("Loading saved job…");
	final JLabel identity = new JLabel(" ");
	private final JPanel fields = new JPanel(new GridLayout(0, 1, 4, 4));
	private final TransferJobConfigurationIO io = new TransferJobConfigurationIO();
	private final TransferJobConfiguration.DataMode mode;
	private final Consumer<TransferJobConfigurationIO.Snapshot> saved;
	private TransferJobConfigurationIO.Snapshot snapshot;
	private boolean busy;

	TransferJobSettingsPanel(TransferJobConfiguration.DataMode mode,
			Consumer<TransferJobConfigurationIO.Snapshot> saved, Runnable cancelled) {
		super(new BorderLayout(8, 8));
		this.mode = mode;
		this.saved = saved;
		setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
		add(identity, BorderLayout.NORTH);
		var tablesRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
		tablesRow.add(editTables);
		tablesRow.add(tableCount);
		fields.add(tablesRow);
		editTables.addActionListener(event -> {
			if (busy || snapshot == null)
				return;
			var route = mode == TransferJobConfiguration.DataMode.FILE ? mode
					: schemaOnly.isSelected() ? TransferJobConfiguration.DataMode.SCHEMA_ONLY
							: TransferJobConfiguration.DataMode.JDBC_DIRECT;
			var selected = TransferTableSelectionDialog.show(this, snapshot.file(), selectedTables, route);
			if (selected != null)
				updateSelectedTables(selected);
		});
		final var schemaRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
		final var label = new JLabel("Target schema (blank: current)");
		label.setLabelFor(targetSchema);
		schemaRow.add(label);
		schemaRow.add(targetSchema);
		fields.add(schemaRow);
		var mappingLabel = new JLabel("Name mapping YAML (optional)");
		mappingLabel.setLabelFor(mappingFile);
		mappingRow.add(mappingLabel);
		mappingRow.add(mappingFile);
		mappingRow.add(browseMapping);
		mappingRow.add(editMapping);
		editMapping.addActionListener(event -> {
			if (busy || snapshot == null)
				return;
			try {
				var job = snapshot.file();
				var mapping = mappingFile.getText().isBlank() ? null
						: job.getParent().resolve(mappingFile.getText()).normalize();
				var edited = TransferNameMappingDialog.show(this, job, mapping, selectedTables);
				if (edited != null) {
					mappingFile.setText(TransferMappingPaths.fromJob(job, edited));
					status.setText(
							"Mapping saved. Save job settings to attach it, then review again before execution.");
				}
			} catch (Exception failure) {
				status.setText(message(failure));
			}
		});
		fields.add(mappingRow);
		FileDropHandler.path(mappingFile, false, java.util.List.of("yaml", "yml"), () -> mappingFile.isEnabled(),
				failure -> status.setText(failure.getMessage()));
		mappingFile.setToolTipText(
				"Choose or drop one YAML file. Relative paths use the saved job folder; unspecified names stay unchanged.");
		browseMapping.addActionListener(event -> {
			var chooser = new EditorFileChooser().forFile(
					new javax.swing.filechooser.FileNameExtensionFilter("YAML mapping", "yaml", "yml"),
					snapshot == null ? mappingFile.getText()
							: TransferMappingPaths.browseHint(snapshot.file(), mappingFile.getText()));
			if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
				mappingFile.setText(chooser.getSelectedFile().getAbsolutePath());
		});
		if (mode != TransferJobConfiguration.DataMode.FILE)
			fields.add(schemaOnly);
		schemaOnly.addActionListener(event -> {
			if (!schemaOnly.isSelected())
				allowDestructive.setSelected(false);
			if (schemaOnly.isSelected()) {
				createMissing.setSelected(true);
				verify.setSelected(false);
			}
			refresh();
		});
		fields.add(createMissing);
		fields.add(generatedKey);
		var generatedKeyLabel = new JLabel("Generated PK column (default: ID)");
		generatedKeyLabel.setLabelFor(generatedKeyColumn);
		generatedKeyRow.add(generatedKeyLabel);
		generatedKeyRow.add(generatedKeyColumn);
		fields.add(generatedKeyRow);
		generatedKey.addActionListener(event -> refresh());
		createMissing.addActionListener(event -> {
			if (!createMissing.isSelected())
				generatedKey.setSelected(false);
			refresh();
		});
		fields.add(applyDifferences);
		fields.add(allowDestructive);
		applyDifferences.addActionListener(event -> {
			if (applyDifferences.isSelected())
				generatedKey.setSelected(false);
			if (!applyDifferences.isSelected())
				allowDestructive.setSelected(false);
			refresh();
		});
		stagedReplace.setToolTipText(
				"When cleared, a nonempty target stops the transfer. Replacement requires verification.");
		stagedReplace.addActionListener(event -> {
			if (stagedReplace.isSelected())
				incremental.setSelected(false);
			refresh();
		});
		fields.add(stagedReplace);
		incremental
				.setToolTipText("Tables without a cursor are replaced whole. Requires verification and a primary key.");
		incremental.addActionListener(event -> {
			if (incremental.isSelected())
				stagedReplace.setSelected(false);
			refresh();
		});
		fields.add(incremental);
		cursorTable.setPreferredSize(new Dimension(520, 110));
		fields.add(cursorTable);
		fields.add(createForeignKeys);
		fields.add(verify);
		fields.add(strict);
		final var chunkRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
		final var chunkLabel = new JLabel("Rows per chunk");
		chunkLabel.setLabelFor(chunk);
		chunkRow.add(chunkLabel);
		chunkRow.add(chunk);
		fields.add(chunkRow);
		var insertRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
		var insertLabel = new JLabel("Insert method (advanced)");
		insertLabel.setLabelFor(insertMethod);
		insertRow.add(insertLabel);
		insertRow.add(insertMethod);
		insertMethod.setToolTipText(
				"AUTO: prefer the database provider, otherwise JDBC batch. NATIVE: require the database provider. JDBC_BATCH: portable PreparedStatement batches.");
		fields.add(insertRow);
		if (mode == TransferJobConfiguration.DataMode.FILE) {
			fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
			for (var field : new Component[] { schemaRow, mappingRow, createMissing, generatedKey, generatedKeyRow,
					stagedReplace, verify, chunkRow, insertRow }) {
				fields.remove(field);
				importSettings.add(field);
			}
			importSettings.setVisible(false);
			fields.add(showImportSettings);
			fields.add(importSettings);
			showImportSettings.addActionListener(event -> {
				importSettings.setVisible(showImportSettings.isSelected());
				fields.revalidate();
				fields.repaint();
			});
		}
		fileOptions.setVisible(mode == TransferJobConfiguration.DataMode.FILE);
		fields.add(fileOptions);
		fields.add(new JLabel("Saving changes only the job, never a database or completed package."));
		fields.add(new JLabel("YAML formatting/comments are rewritten; all other settings are retained."));
		fields.add(new JLabel(mode == TransferJobConfiguration.DataMode.FILE
				? "After saving, export a new package; existing packages keep their original settings."
				: "After saving, review again in the GUI or Gradle before execution."));
		if (mode == TransferJobConfiguration.DataMode.FILE)
			for (var component : fields.getComponents())
				if (component instanceof JComponent field)
					field.setAlignmentX(Component.LEFT_ALIGNMENT);
		add(new JScrollPane(fields), BorderLayout.CENTER);
		final var footer = new JPanel(new BorderLayout(4, 4));
		footer.add(status, BorderLayout.NORTH);
		final var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
		actions.add(save);
		actions.add(cancel);
		footer.add(actions, BorderLayout.SOUTH);
		add(footer, BorderLayout.SOUTH);
		save.addActionListener(event -> save());
		cancel.addActionListener(event -> {
			if (!busy)
				cancelled.run();
		});
		refresh();
	}

	boolean isBusy() {
		return busy;
	}

	void load(Path file) {
		if (busy)
			return;
		snapshot = null;
		busy = true;
		refresh();
		new SwingWorker<TransferJobConfigurationIO.Snapshot, Void>() {
			@Override
			protected TransferJobConfigurationIO.Snapshot doInBackground() throws Exception {
				checkEditable(file);
				final var loaded = io.read(file);
				if (loaded.configuration().dataMode() != mode && !(mode == TransferJobConfiguration.DataMode.JDBC_DIRECT
						&& loaded.configuration().dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY))
					throw new IllegalArgumentException("Choose a saved job for this transfer route.");
				return loaded;
			}

			@Override
			protected void done() {
				try {
					snapshot = get();
					final var configuration = snapshot.configuration();
					selectedTables = configuration.tables();
					tableCount.setText(selectedTables.size() + " selected tables");
					schemaOnly.setSelected(configuration.dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY);
					applyDifferences.setSelected(
							configuration.schemaMode() == TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES);
					allowDestructive.setSelected(configuration.allowDestructiveSchemaChanges());
					targetSchema.setText(configuration.targetSchema() == null ? "" : configuration.targetSchema());
					mappingFile.setText(configuration.mappingFile() == null ? "" : configuration.mappingFile());
					createMissing.setSelected(
							configuration.schemaMode() != TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING);
					generatedKey.setSelected(configuration
							.schemaMode() == TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY);
					generatedKeyColumn.setText(configuration.effectiveGeneratedKeyColumn());
					verify.setSelected(configuration.verify());
					stagedReplace.setSelected(configuration
							.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.STAGED_REPLACE);
					incremental.setSelected(configuration
							.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.INCREMENTAL);
					createForeignKeys.setSelected(configuration.effectiveCreateForeignKeys());
					loadCursors(configuration.incremental());
					insertMethod.setSelectedItem(configuration.effectiveInsertMethod());
					strict.setSelected(
							configuration.compatibilityPolicy() == TransferJobConfiguration.CompatibilityPolicy.ERROR);
					chunk.setValue(configuration.chunkSize());
					if (configuration.files() != null)
						fileOptions.load(configuration.files());
					identity.setText(snapshot.file().toString());
					status.setText("Adjust settings and save, or cancel to keep the original job.");
				} catch (Exception failure) {
					status.setText(message(failure));
				} finally {
					busy = false;
					refresh();
				}
			}
		}.execute();
	}

	private void save() {
		if (busy || snapshot == null)
			return;
		final TransferJobConfiguration updated;
		try {
			chunk.commitEdit();
			final var original = snapshot.configuration();
			var files = original.files();
			if (files != null)
				files = fileOptions.settings(files.directory(), files.format(), files.unsupportedTemporalPolicy());
			updated = new TransferJobConfiguration(original.formatVersion(), original.source(), original.target(),
					selectedTables,
					schemaOnly.isSelected() && applyDifferences.isSelected()
							? TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES
							: schemaOnly.isSelected() || createMissing.isSelected()
									? generatedKey.isSelected()
											? TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY
											: TransferJobConfiguration.SchemaMode.CREATE_MISSING
									: TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING,
					original.sourceSchema(), targetSchema.getText().isBlank() ? null : targetSchema.getText(),
					mappingFile.getText().isBlank() ? null : mappingFile.getText(),
					new java.math.BigDecimal(chunk.getValue().toString()).intValueExact(),
					!schemaOnly.isSelected() && verify.isSelected(),
					mode == TransferJobConfiguration.DataMode.FILE ? mode
							: schemaOnly.isSelected() ? TransferJobConfiguration.DataMode.SCHEMA_ONLY
									: TransferJobConfiguration.DataMode.JDBC_DIRECT,
					files,
					strict.isSelected() ? TransferJobConfiguration.CompatibilityPolicy.ERROR
							: TransferJobConfiguration.CompatibilityPolicy.WARN,
					schemaOnly.isSelected() && applyDifferences.isSelected() && allowDestructive.isSelected(),
					generatedKey.isSelected() && generatedKey.isVisible() ? generatedKeyColumn.getText() : null,
					schemaOnly.isSelected()
							|| insertMethod.getSelectedItem() == com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO ? null
									: (com.sqlapp.jdbc.bulk.BulkInsertMethod) insertMethod.getSelectedItem(),
					!schemaOnly.isSelected() && stagedReplace.isSelected()
							? TransferJobConfiguration.TargetPreparation.STAGED_REPLACE
							: incrementalSelected() ? TransferJobConfiguration.TargetPreparation.INCREMENTAL
									: original
											.targetPreparation() == TransferJobConfiguration.TargetPreparation.REQUIRE_EMPTY
											&& !schemaOnly.isSelected() ? original.targetPreparation() : null,
					original.generatedKeyCounters(), original.defaultConversion(),
					// Only a direct copy that creates tables; true is the default.
					createForeignKeys.isVisible() && !createForeignKeys.isSelected() ? Boolean.FALSE : null,
					incrementalSelected() ? cursorSettings() : null);
		} catch (Exception failure) {
			status.setText(mode == TransferJobConfiguration.DataMode.FILE
					? "Check chunk size (1..1000000), target schema, generated PK column name, character encoding, header and NULL/empty-field settings before saving."
					: "Check chunk size (1..1000000), target schema, generated PK column name and the lookbacks"
							+ " (an ISO-8601 duration such as PT10M, or a number) before saving.");
			return;
		}
		final var opened = snapshot;
		busy = true;
		refresh();
		status.setText("Saving checked job settings…");
		new SwingWorker<TransferJobConfigurationIO.Snapshot, Void>() {
			@Override
			protected TransferJobConfigurationIO.Snapshot doInBackground() throws Exception {
				checkEditable(opened.file());
				return io.write(opened.file(), io.format(updated), opened.fingerprint());
			}

			@Override
			protected void done() {
				try {
					snapshot = get();
					status.setText("Settings saved. Review again before execution; CSV jobs require a new export.");
					saved.accept(snapshot);
				} catch (Exception failure) {
					status.setText(message(failure));
				} finally {
					busy = false;
					refresh();
				}
			}
		}.execute();
	}

	private static void checkEditable(Path file) throws java.io.IOException {
		final var parent = file.toAbsolutePath().normalize().getParent();
		if (parent != null && Files.exists(parent.resolve("manifest.json"))
				&& Files.exists(parent.resolve("source-schema.xml")))
			throw new java.io.IOException(
					"Completed packages cannot be edited. Open the original job and export a new package.");
	}

	void updateSelectedTables(java.util.List<String> tables) {
		if (busy || snapshot == null)
			return;
		if (tables == null || tables.isEmpty() || tables.stream().anyMatch(name -> name == null || name.isBlank())
				|| tables.stream().distinct().count() != tables.size())
			throw new IllegalArgumentException("Choose a nonempty unique table selection.");
		selectedTables = java.util.List.copyOf(tables);
		loadCursors(null);
		boolean changed = !selectedTables.equals(snapshot.configuration().tables());
		tableCount.setText(selectedTables.size() + " selected tables" + (changed ? " — not saved yet" : ""));
		status.setText(mappingFile.getText().isBlank()
				? "Table selection updated in this form. Save settings, then review again."
				: "Table selection updated in this form. Adjust name mappings for removed tables, save settings, then review again.");
	}

	private static String message(Exception failure) {
		final var cause = failure instanceof java.util.concurrent.ExecutionException ? failure.getCause() : failure;
		if ((cause instanceof java.io.IOException || cause instanceof IllegalArgumentException)
				&& cause.getMessage() != null && !cause.getMessage().isBlank())
			return cause.getMessage();
		return "Unable to load or save settings. Check the job and file permissions; no database was changed.";
	}

	private void refresh() {
		showImportSettings.setEnabled(!busy && snapshot != null);
		fileOptions.refreshEnabled(!busy && snapshot != null && snapshot.configuration().files() != null,
				snapshot != null && snapshot.configuration().files() != null ? snapshot.configuration().files().format()
						: TransferJobConfiguration.FileFormat.CSV);
		editTables.setEnabled(!busy && snapshot != null);
		mappingRow.setVisible(true);
		mappingFile.setEnabled(!busy && snapshot != null);
		browseMapping.setEnabled(mappingFile.isEnabled());
		editMapping.setEnabled(mappingFile.isEnabled());
		for (var field : new java.awt.Component[] { targetSchema, createMissing, verify, strict, chunk })
			field.setEnabled(!busy && snapshot != null);
		schemaOnly.setEnabled(!busy && snapshot != null);
		applyDifferences.setVisible(mode != TransferJobConfiguration.DataMode.FILE && schemaOnly.isSelected());
		applyDifferences.setEnabled(!busy && snapshot != null && schemaOnly.isSelected());
		allowDestructive.setVisible(applyDifferences.isVisible() && applyDifferences.isSelected());
		allowDestructive.setEnabled(applyDifferences.isEnabled() && applyDifferences.isSelected());
		generatedKey
				.setVisible(createMissing.isSelected() && !(schemaOnly.isSelected() && applyDifferences.isSelected()));
		generatedKey.setEnabled(!busy && snapshot != null && generatedKey.isVisible());
		generatedKeyRow.setVisible(generatedKey.isVisible() && generatedKey.isSelected());
		generatedKeyColumn.setEnabled(!busy && snapshot != null && generatedKeyRow.isVisible());
		insertMethod.setEnabled(!busy && snapshot != null && !schemaOnly.isSelected());
		stagedReplace.setEnabled(!busy && snapshot != null && !schemaOnly.isSelected());
		incremental.setVisible(mode == TransferJobConfiguration.DataMode.JDBC_DIRECT);
		incremental.setEnabled(!busy && snapshot != null && !schemaOnly.isSelected());
		cursorTable.setVisible(incremental.isVisible() && incremental.isSelected() && !schemaOnly.isSelected());
		cursorTable.getViewport().getView().setEnabled(!busy && snapshot != null);
		createForeignKeys.setVisible(mode == TransferJobConfiguration.DataMode.JDBC_DIRECT && !schemaOnly.isSelected()
				&& createMissing.isSelected());
		createForeignKeys.setEnabled(!busy && snapshot != null);
		if (!schemaOnly.isSelected() && (stagedReplace.isSelected() || incrementalSelected())) {
			verify.setSelected(true);
			verify.setEnabled(false);
		}
		if (incrementalSelected()) {
			insertMethod.setSelectedItem(com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO);
			insertMethod.setEnabled(false);
		}
		fields.revalidate();
		if (schemaOnly.isSelected()) {
			createMissing.setEnabled(false);
			verify.setEnabled(false);
			chunk.setEnabled(false);
		}
		save.setEnabled(!busy && snapshot != null);
		cancel.setEnabled(!busy);
	}

	private boolean incrementalSelected() {
		return incremental.isVisible() && incremental.isSelected() && !schemaOnly.isSelected();
	}

	/** One row per selected table, keeping the cursors already entered. */
	private void loadCursors(final java.util.Map<String, TransferJobConfiguration.Incremental> settings) {
		final var current = new java.util.HashMap<String, Object[]>();
		for (int i = 0; i < cursors.getRowCount(); i++)
			current.put((String) cursors.getValueAt(i, 0),
					new Object[] { cursors.getValueAt(i, 1), cursors.getValueAt(i, 2) });
		cursors.setRowCount(0);
		for (final String table : selectedTables) {
			final var setting = settings == null ? null : settings.get(table);
			final Object[] kept = current.get(table);
			cursors.addRow(setting != null
					? new Object[] { table, setting.cursor(), setting.lookback() == null ? "" : setting.lookback() }
					: kept != null ? new Object[] { table, kept[0], kept[1] } : new Object[] { table, "", "" });
		}
	}

	/** The cursor settings entered; a table without a cursor is replaced whole. */
	private java.util.Map<String, TransferJobConfiguration.Incremental> cursorSettings() {
		final var table = (JTable) cursorTable.getViewport().getView();
		if (table.isEditing())
			table.getCellEditor().stopCellEditing();
		final var settings = new java.util.LinkedHashMap<String, TransferJobConfiguration.Incremental>();
		for (int i = 0; i < cursors.getRowCount(); i++) {
			final String cursor = text(cursors.getValueAt(i, 1));
			if (!cursor.isEmpty())
				settings.put((String) cursors.getValueAt(i, 0),
						new TransferJobConfiguration.Incremental(cursor, text(cursors.getValueAt(i, 2))));
		}
		return settings;
	}

	private static String text(final Object value) {
		return value == null ? "" : value.toString().trim();
	}

}
