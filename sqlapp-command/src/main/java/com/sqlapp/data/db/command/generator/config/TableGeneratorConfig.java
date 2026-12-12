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

package com.sqlapp.data.db.command.generator.config;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.command.dataconfig.ConfigFileType;
import com.sqlapp.data.db.command.exceptions.InvalidExpressionResultTypeException;
import com.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import com.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import com.sqlapp.data.parameter.ParameterDefinition;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.exceptions.ExpressionExecutionException;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.eval.CachedEvaluator;

import lombok.Getter;
import lombok.Setter;

/**
 * テーブルデータ生成設定
 */
@Getter
@Setter
public class TableGeneratorConfig {
	/** Schema Name */
	@JsonProperty(index = 0)
	private String schemaName;
	/** Optional seed for lookup selection. */
	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
	private Long randomSeed;
	/** Fixed date/time available to generation expressions as _baseTime. */
	@JsonIgnore
	private java.time.LocalDateTime baseTime;
	@JsonIgnore
	private final Map<Object, Map<String, Object>> selectedRows = new java.util.IdentityHashMap<>();

	public java.util.Random createSelectionRandom(String group) {
		if (randomSeed == null) {
			return new java.util.Random();
		}
		String identity = String.valueOf(table == null ? schemaName : table.getSchemaName()) + ":" + name + ":" + group;
		long seed = randomSeed;
		for (int i = 0; i < identity.length(); i++) {
			seed = seed * 31 + identity.charAt(i);
		}
		return new java.util.Random(seed);
	}

	/** Table Name */
	@JsonProperty(index = 1)
	private String name;
	/** Setup SQL */
	@JsonProperty(index = 2)
	private String startCountSql;
	/** Start Value SQL */
	@JsonProperty(index = 3)
	private String dataSourceExpression;
	/** data mapping */
	@JsonProperty(index = 4)
	private String columnMappingExpression;
	/** Start Value SQL */
	@JsonProperty(index = 5)
	private String startValueSql;
	/** Setup SQL */
	@JsonProperty(index = 6)
	private String initializeSql;
	/** Insert SQL */
	@JsonProperty(index = 7)
	private String insertSql;
	/** Finalize SQL */
	@JsonProperty(index = 8)
	private String finalizeSql;
	/** Setup SQL */
	@JsonProperty(index = 9)
	private String finishCountSql;
	@JsonProperty(index = 10)
	private Map<String, ColumnGeneratorConfig> columns = CommonUtils.caseInsensitiveLinkedMap();
	@JsonProperty(index = 11)
	private Map<String, QueryGeneratorConfig> queries = new LinkedHashMap<>();
	@JsonProperty(index = 12)
	private Map<String, FileGeneratorConfig> files = new LinkedHashMap<>();
	@JsonIgnore
	private CachedEvaluator evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
	@JsonIgnore
	private List<ColumnGeneratorConfig> formatColumns = CommonUtils.list();

	@JsonIgnore
	private final ParametersContext startValues = new ParametersContext();
	@JsonIgnore
	private final ParametersContext minValues = new ParametersContext();
	@JsonIgnore
	private final ParametersContext maxValues = new ParametersContext();
	@JsonIgnore
	private Map<String, Object> previousValues = Collections.emptyMap();
	@JsonIgnore
	private Table table;
	@JsonIgnore
	private File file;
	@JsonIgnore
	private ConfigFileType fileType;

	public void clear() {
		name = null;
		initializeSql = null;
		startValueSql = null;
		insertSql = null;
		finalizeSql = null;
		columns = null;
		queries = null;
		previousValues = null;
		formatColumns = null;
		table = null;
	}

	/**
	 * 現在のコンテキストの値の「キー
	 */
	@JsonIgnore
	public static final String VALUE = "_value";
	/**
	 * 最小値参照時のキー
	 */
	@JsonIgnore
	public static final String MIN_KEY = "_min";
	/**
	 * 最大値参照時のキー
	 */
	@JsonIgnore
	public static final String MAX_KEY = "_max";
	/**
	 * インデックス参照時のキー
	 */
	@JsonIgnore
	public static final String INDEX_KEY = "_index";
	/**
	 * インデックス参照時のキー
	 */
	@JsonIgnore
	public static final String ROW_NO_KEY = "_row_number";
	/**
	 * 前の値参照時のキー
	 */
	@JsonIgnore
	public static final String PREVIOUS_KEY = "_previous";

	@JsonIgnore
	private long generateCount = 0;
	/** First non-null value generated for each column in this run. */
	@JsonIgnore
	private final Map<String, Object> firstValues = CommonUtils.caseInsensitiveMap();
	/** Column keys whose start value came from the current startValueSql row. */
	@JsonIgnore
	private final Set<String> sqlStartValueKeys = CommonUtils.caseInsensitiveLinkedSet();

	/**
	 * Column names are matched without regard to case, also for configurations read
	 * from JSON, YAML or TOML.
	 */
	public void setColumns(Map<String, ColumnGeneratorConfig> columns) {
		final Map<String, ColumnGeneratorConfig> map = CommonUtils.caseInsensitiveLinkedMap();
		if (columns != null) {
			map.putAll(columns);
		}
		this.columns = map;
	}

	public void addColumn(ColumnGeneratorConfig col) {
		if (!CommonUtils.isBlank(col.getFormatExpression())) {
			formatColumns.add(col);
		}
		columns.put(col.getName(), col);
	}

	public void addQueryDefinition(QueryGeneratorConfig obj) {
		queries.put(obj.getGenerationGroup(), obj);
		obj.setTableGeneratorConfig(this);
	}

	public void addFileDefinition(FileGeneratorConfig obj) {
		files.put(obj.getLookupGroup(), obj);
		obj.setTableGeneratorConfig(this);
	}

	@JsonIgnore
	public File getParentDirectory() {
		return this.getFile().getParentFile();
	}

	/**
	 * 値のチェックを行います。
	 */
	public void check() {
		formatColumns.clear();
		columns.values().stream().filter(c -> !CommonUtils.isBlank(c.getFormatExpression()))
				.forEach(formatColumns::add);
		queries.values().forEach(q -> {
			validateLookup(q.getGenerationGroup(), q.getLimit(), q.getOffset(), q.getSelectionStrategy());
			if (CommonUtils.isBlank(q.getSelectSql())) {
				throw invalid("Query selectSql is required: " + q.getGenerationGroup());
			}
			q.setTableGeneratorConfig(this);
		});
		files.values().forEach(f -> {
			validateLookup(f.getLookupGroup(), f.getLimit(), f.getOffset(), f.getSelectionStrategy());
			if (CommonUtils.isBlank(f.getDataSourceExpression())) {
				throw invalid("File dataSourceExpression is required: " + f.getLookupGroup());
			}
			f.setTableGeneratorConfig(this);
		});
		columns.entrySet().forEach(entry -> {
			final String genGroup = entry.getValue().getLookupGroup();
			entry.getValue().setQueryGeneratorConfig(null);
			entry.getValue().setFileGeneratorConfig(null);
			if (!CommonUtils.isEmpty(genGroup)) {
				if (queries.containsKey(genGroup) == files.containsKey(genGroup)) {
					throw invalid("Column " + entry.getKey() + ": lookupGroup must identify exactly one query or file: "
							+ genGroup);
				}
				final QueryGeneratorConfig queryDef = queries.get(genGroup);
				if (queryDef != null) {
					entry.getValue().setQueryGeneratorConfig(queryDef);
				}
				final FileGeneratorConfig fileDef = files.get(genGroup);
				if (fileDef != null) {
					entry.getValue().setFileGeneratorConfig(fileDef);
				}
			}
		});
	}

	/**
	 * Compiles every expression of this configuration so that syntax errors are
	 * reported before initialization SQL and INSERT. Unknown functions and
	 * variables are only detected when the expression is evaluated.
	 */
	public void validateExpressions() {
		if (!(evaluator instanceof com.sqlapp.util.eval.AbstractCachedEvaluator cached)) {
			return;
		}
		compile(cached, "dataSourceExpression", dataSourceExpression);
		compile(cached, "columnMappingExpression", columnMappingExpression);
		columns.values().forEach(c -> {
			final String prefix = "Column " + c.getName() + " ";
			compile(cached, prefix + "minValue", c.getMinValue());
			compile(cached, prefix + "maxValue", c.getMaxValue());
			compile(cached, prefix + "nextValue", c.getNextValue());
			compile(cached, prefix + "formatExpression", c.getFormatExpression());
		});
		queries.values().forEach(q -> {
			final String prefix = "Query " + q.getGenerationGroup() + " ";
			compile(cached, prefix + "columnMappingExpression", q.getColumnMappingExpression());
			compile(cached, prefix + "selectionStrategyWeightExpression", q.getSelectionStrategyWeightExpression());
		});
		files.values().forEach(f -> {
			final String prefix = "File " + f.getLookupGroup() + " ";
			compile(cached, prefix + "dataSourceExpression", f.getDataSourceExpression());
			compile(cached, prefix + "columnMappingExpression", f.getColumnMappingExpression());
			compile(cached, prefix + "selectionStrategyWeightExpression", f.getSelectionStrategyWeightExpression());
		});
	}

	private void compile(com.sqlapp.util.eval.AbstractCachedEvaluator cached, String path, String expression) {
		if (CommonUtils.isBlank(expression)) {
			return;
		}
		try {
			cached.compile(expression);
		} catch (RuntimeException e) {
			throw invalid(path + " is not a valid expression: [" + expression + "]. " + e.getMessage());
		}
	}

	/**
	 * Returns NOT NULL columns without a default that have no generator setting.
	 * They are only valid if columnMappingExpression or a custom insertSql supplies
	 * them.
	 */
	public List<String> getUnconfiguredRequiredColumns(Table table) {
		return table.getColumns().stream()
				.filter(c -> c.isNotNull() && !c.isIdentity() && CommonUtils.isBlank(c.getDefaultValue())
						&& CommonUtils.isBlank(c.getFormula()) && !columns.containsKey(c.getName()))
				.map(Column::getName).collect(Collectors.toList());
	}

	private IllegalArgumentException invalid(String message) {
		return new IllegalArgumentException(
				"Generator table=" + schemaName + "." + name + ", file=" + file + ": " + message);
	}

	private void validateLookup(String group, int limit, int offset,
			com.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy strategy) {
		if (limit <= 0 || offset < 0 || strategy == null) {
			throw invalid("Lookup " + group + " requires limit > 0, offset >= 0 and selectionStrategy");
		}
	}

	/** Validate loaded lookup data before initialization SQL and INSERT. */
	public void validateLoadedData() {
		columns.values().forEach(c -> {
			List<Map<String, Object>> values = c.getQueryGeneratorConfig() != null
					? c.getQueryGeneratorConfig().getValues()
					: c.getFileGeneratorConfig() != null ? c.getFileGeneratorConfig().getValues() : null;
			if (!CommonUtils.isEmpty(c.getLookupGroup()) && CommonUtils.isEmpty(values)) {
				throw invalid("Column " + c.getName() + ": empty lookupGroup " + c.getLookupGroup());
			}
		});
	}

	/** Reset generation state, evaluate initial values and validate bounds. */
	public synchronized void calculateInitialObjectValues() {
		previousValues = CommonUtils.map();
		sqlStartValueKeys.clear();
		firstValues.clear();
		startValues.clear();
		minValues.clear();
		maxValues.clear();
		selectedRows.clear();
		generateCount = 0;
		for (Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
			final ColumnGeneratorConfig colConfig = entry.getValue();
			final String expression = colConfig.getMinValue();
			if (!CommonUtils.isEmpty(expression)) {
				try {
					Object value = eval(expression, Collections.emptyMap());
					colConfig.setMinValueObject(value);
					colConfig.setStartValueObject(value);
					minValues.put(colConfig.getName(), value);
					startValues.put(colConfig.getName(), value);
				} catch (RuntimeException e) {
					throw new ExpressionExecutionException("Generator table=" + schemaName + "." + name + ", column="
							+ colConfig.getName() + ", phase=minValue, expression=[" + expression + "]", e);
				}
			}
		}
		minValues.remove(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME);
		startValues.remove(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME);
		final Map<String, Object> map = CommonUtils.map();
		map.put(MIN_KEY, minValues);
		for (Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
			final ColumnGeneratorConfig colConfig = entry.getValue();
			String expression = colConfig.getMaxValue();
			if (!CommonUtils.isEmpty(expression)) {
				try {
					Object value = eval(expression, map);
					colConfig.setMaxValueObject(value);
					maxValues.put(colConfig.getName(), value);
				} catch (RuntimeException e) {
					throw new ExpressionExecutionException("Generator table=" + schemaName + "." + name + ", column="
							+ colConfig.getName() + ", phase=maxValue, expression=[" + expression + "]", e);
				}
			}
		}
		maxValues.remove(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME);
		columns.values().forEach(c -> {
			if (c.getMinValueObject() != null && c.getMaxValueObject() != null
					&& compare(c.getMaxValueObject(), c.getMinValueObject()) < 0) {
				throw invalid("Column " + c.getName() + ": minValue exceeds maxValue");
			}
		});
	}

	@SuppressWarnings("unchecked")
	protected <S> S eval(String expression) {
		return (S) evaluator.eval(expression, expressionContext());
	}

	@SuppressWarnings("unchecked")
	protected <S> S eval(String expression, Object arg) {
		if (arg instanceof Map<?, ?> values) {
			// Avoid copying the whole row for every expression.
			return (S) evaluator.eval(expression, new ExpressionContextMap(values, expressionContext()));
		}
		return (S) evaluator.eval(expression, arg);
	}

	private Map<String, Object> expressionContext() {
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("_baseTime", baseTime);
		return context;
	}

	public void setSqlStartValue(final Map<String, Object> map) {
		sqlStartValueKeys.clear();
		// Carry over only column values generated for the previous start row so that
		// sequences continue across start rows. Context keys such as _previous are not
		// copied to avoid self-referencing maps.
		for (final String key : columns.keySet()) {
			if (previousValues.containsKey(key)) {
				startValues.put(key, previousValues.get(key));
			}
		}
		for (Map.Entry<String, Object> entry : map.entrySet()) {
			if (entry.getValue() != null) {
				startValues.put(entry.getKey(), entry.getValue());// DBからSELECTした初期値を入れる
				sqlStartValueKeys.add(entry.getKey());
			}
		}
		for (final Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
			final String key = entry.getKey();
			final ColumnGeneratorConfig colConfig = entry.getValue();
			final Object obj = map.get(key);
			if (obj == null) {
				continue;
			}
			if (colConfig.isPrimaryKeyOrIdentityColumn()) {
				// PKもしくはIDENTITYの場合はインクリメントを継続する
				continue;
			}
			final Object typeSample = colConfig.getMinValueObject() != null ? colConfig.getMinValueObject()
					: colConfig.getMaxValueObject();
			if (typeSample == null) {
				continue;
			}
			final Object converted = Converters.getDefault().convertObject(obj, typeSample.getClass());
			colConfig.setStartValueObject(converted);
			startValues.put(key, converted);
		}
		generateCount = 0;
	}

	/**
	 * 値を生成します
	 * 
	 * @param rowNumber 行順番
	 * @param index     生成順番
	 * @return 生成した値
	 */
	public Map<String, Object> generateValue(long rowNumber, long index) {
		selectedRows.clear();
		final Map<String, Object> map = CommonUtils.linkedMap();
		map.put("_baseTime", baseTime);
		map.put(ROW_NO_KEY, rowNumber);
		map.put(INDEX_KEY, index);
		previousValues.remove(PREVIOUS_KEY);
		previousValues.remove(MIN_KEY);
		previousValues.remove(MAX_KEY);
		map.put(MIN_KEY, minValues);
		map.put(MAX_KEY, maxValues);
		if (generateCount == 0) {
			map.put(PREVIOUS_KEY, startValues);
			final boolean firstOverall = previousValues.isEmpty();
			for (final Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
				final ColumnGeneratorConfig colConfig = entry.getValue();
				final Object obj = startValues.get(colConfig.getName());
				final boolean fromSql = sqlStartValueKeys.contains(colConfig.getName());
				final boolean useStartValueAsIs = obj != null && colConfig.getQueryGeneratorConfig() == null
						&& colConfig.getFileGeneratorConfig() == null && CommonUtils.isEmpty(colConfig.getValues())
						&& (CommonUtils.isEmpty(colConfig.getNextValue()) || (firstOverall && !fromSql)
						// Parent key values selected for a primary-key foreign key are the values
						// themselves, not previous values.
								|| (fromSql && colConfig.isPrimaryKeyAndForeignKeyColumn()));
				if (useStartValueAsIs) {
					// The initial minValue is the first value. Values selected by startValueSql
					// or carried over from the previous start row are previous values.
					map.put(colConfig.getName(), obj);
				} else {
					ResultHolder resultHolder = generateInternal(index, colConfig, map);
					if (resultHolder.isPresent()) {
						map.put(colConfig.getName(), resultHolder.get());
					}
				}
			}
		} else {
			map.put(PREVIOUS_KEY, previousValues);
			generateInternal(index, map);
		}
		for (final String key : columns.keySet()) {
			final Object value = map.get(key);
			if (value != null) {
				firstValues.putIfAbsent(key, value);
			}
		}
		previousValues = map;
		final Map<String, Object> copy = CommonUtils.linkedMap(map);
		convertFormat(copy);
		generateCount++;
		return copy;
	}

	private void generateInternal(long rowNumber, final Map<String, Object> map) {
		for (final Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
			final String key = entry.getKey();
			final ColumnGeneratorConfig colConfig = entry.getValue();
			ResultHolder resultHolder = generateInternal(rowNumber, colConfig, map);
			if (resultHolder.isPresent()) {
				map.put(key, resultHolder.get());
			}
		}
	}

	static class ResultHolder {
		private ResultHolder(Object value) {
			this.value = value;
		}

		private static final ResultHolder EMPTY = new ResultHolder(null) {
			@Override
			public boolean isPresent() {
				return false;
			}
		};

		public static ResultHolder Of(Object value) {
			return new ResultHolder(value);
		}

		public static ResultHolder Of(Optional<?> value) {
			return new ResultHolder(value.get());
		}

		@SuppressWarnings("unchecked")
		public <T> T get() {
			return (T) value;
		}

		public boolean isPresent() {
			return true;
		}

		public static ResultHolder empty() {
			return EMPTY;
		}

		private final Object value;
	}

	private ResultHolder generateInternal(long rowNumber, final ColumnGeneratorConfig colConfig,
			final Map<String, Object> map) {
		final int intIndex = (int) (rowNumber % Integer.MAX_VALUE);
		// クエリグループから取得
		if (colConfig.getQueryGeneratorConfig() != null) {
			final Map<String, Object> queryValueMapOptional = selectedRows.computeIfAbsent(
					colConfig.getQueryGeneratorConfig(),
					k -> colConfig.getQueryGeneratorConfig().getValueMap(intIndex));
			if (queryValueMapOptional != null) {
				return ResultHolder.Of(queryValueMapOptional.get(colConfig.getName()));
			}
			return ResultHolder.empty();
		}
		// ファイルグループから取得
		if (colConfig.getFileGeneratorConfig() != null) {
			final Map<String, Object> valueMap = selectedRows.computeIfAbsent(colConfig.getFileGeneratorConfig(),
					k -> colConfig.getFileGeneratorConfig().getValueMap(intIndex));
			if (valueMap != null) {
				Object obj = valueMap.get(colConfig.getName());
				return ResultHolder.Of(obj);
			}
			return ResultHolder.empty();
		}
		// Valuesから取得
		final Optional<Object> op = colConfig.getValue(intIndex);
		if (op.isPresent()) {
			return ResultHolder.Of(op);
		}
		if (CommonUtils.isEmpty(colConfig.getNextValue())) {
			return ResultHolder.Of(colConfig.getStartValueObject());
		}
		// Next Valueから取得
		String expression = colConfig.getNextValue();
		Object value;
		try {
			value = eval(expression, map);
		} catch (RuntimeException e) {
			throw new ExpressionExecutionException("Generator table=" + schemaName + "." + name + ", column="
					+ colConfig.getName() + ", phase=nextValue, rowNumberArgument=" + map.get(ROW_NO_KEY)
					+ ", generationIndex=" + map.get(INDEX_KEY) + ", expression=[" + expression + "]", e);
		}
		if (colConfig.getMaxValueObject() != null) {
			// maxValue is exclusive: with minValue 1/1 and maxValue 3/1, the last date is
			// 2/28 or 2/29. A value that reaches maxValue wraps around.
			int comp = compare(colConfig.getMaxValueObject(), value);
			if (comp > 0) {
				return ResultHolder.Of(value);
			}
			return ResultHolder.Of(wrapValue(colConfig));
		} else {
			return ResultHolder.Of(value);
		}
	}

	/**
	 * The value used after reaching maxValue: minValue, or the first value
	 * generated for the column in this run when minValue is not set.
	 */
	private Object wrapValue(final ColumnGeneratorConfig colConfig) {
		if (colConfig.getMinValueObject() != null) {
			return colConfig.getMinValueObject();
		}
		final Object first = firstValues.get(colConfig.getName());
		if (first == null && colConfig.getColumn() != null && colConfig.getColumn().isNotNull()) {
			throw invalid("Column " + colConfig.getName()
					+ ": the value reached maxValue but there is no minValue or earlier value to wrap around to."
					+ " Set minValue.");
		}
		return first;
	}

	private void convertFormat(final Map<String, Object> map) {
		for (final ColumnGeneratorConfig colConfig : this.formatColumns) {
			final Optional<Object> optional = getFormatedValue(colConfig, map);
			if (optional.isPresent()) {
				map.put(colConfig.getName(), optional.get());
			}
		}
	}

	private Optional<Object> getFormatedValue(final ColumnGeneratorConfig colConfig, final Map<String, Object> map) {
		if (CommonUtils.isEmpty(colConfig.getFormatExpression())) {
			return Optional.empty();
		}
		final Map<Object, Object> context = new ExpressionContextMap(map, null);
		context.put(VALUE, map.get(colConfig.getName()));
		final Object formatted;
		try {
			formatted = this.getEvaluator().eval(colConfig.getFormatExpression(), context);
		} catch (RuntimeException e) {
			throw new ExpressionExecutionException("Generator table=" + schemaName + "." + name + ", column="
					+ colConfig.getName() + ", phase=formatExpression, rowNumberArgument=" + map.get(ROW_NO_KEY)
					+ ", generationIndex=" + map.get(INDEX_KEY) + ", expression=[" + colConfig.getFormatExpression()
					+ "]", e);
		}
		return Optional.of(formatted);
	}

	public void initializeTableColumnData(final Table table) {
		this.setTable(table);
		ForeignKeyConstraint fk = TableGeneratorConfigFactory.getPKFK(table);
		for (final Map.Entry<String, ColumnGeneratorConfig> entry : columns.entrySet()) {
			final ColumnGeneratorConfig colConfig = entry.getValue();
			final Column column = table.getColumns().get(entry.getKey());
			if (column == null) {
				throw invalid("Unknown column: " + entry.getKey());
			}
			colConfig.setPrimaryKeyAndForeignKeyColumn(TableGeneratorConfigFactory.isPKFKColumn(table, fk, column));
			colConfig.setColumn(column);
			if (column.isIdentity()) {
				colConfig.setPrimaryKeyOrIdentityColumn(true);
			} else if (table.getPrimaryKeyConstraint() != null
					&& table.getPrimaryKeyConstraint().getColumns().contains(column.getName())) {
				colConfig.setPrimaryKeyOrIdentityColumn(column.getDataType().isNumeric());
			}
		}
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private int compare(Object o1, Object o2) {
		if (o1 == null) {
			if (o2 == null) {
				return 0;
			} else {
				return -1;
			}
		} else {
			if (o2 == null) {
				return 1;
			}
			if (o1 instanceof Number && o2 instanceof Number) {
				return new java.math.BigDecimal(o1.toString()).compareTo(new java.math.BigDecimal(o2.toString()));
			}
			if (o1.getClass().equals(o2.getClass())) {
				if (o1 instanceof Comparable) {
					return ((Comparable) o1).compareTo(o2);
				}
			}
			Object o2conv = Converters.getDefault().convertObject(o2, o1.getClass());
			return ((Comparable) o1).compareTo(o2conv);
		}
	}

	/**
	 * DBからデータを読み込みます
	 * 
	 * @param conn DBコネクション
	 * @throws SQLException
	 */
	public void loadData(Connection conn, SQLExceptionConsumer<QueryGeneratorConfig> cons) throws SQLException {
		final Set<String> columnGroups = getColumnGroups();
		long i = 0;
		for (Map.Entry<String, QueryGeneratorConfig> entry : queries.entrySet()) {
			final QueryGeneratorConfig config = entry.getValue();
			if (columnGroups.contains(config.getGenerationGroup())) {
				cons.accept(i++, config);
			}
		}
	}

	/**
	 * ファイルからデータを読み込みます
	 * 
	 */
	public void loadFileData(SQLExceptionConsumer<FileGeneratorConfig> cons) throws SQLException {
		long i = 0;
		final Set<String> columnGroups = getColumnGroups();
		for (Map.Entry<String, FileGeneratorConfig> entry : files.entrySet()) {
			final FileGeneratorConfig config = entry.getValue();
			if (columnGroups.contains(config.getLookupGroup())) {
				cons.accept(i++, config);
			}
		}
	}

	private Set<String> getColumnGroups() {
		return columns.values().stream().map(c -> c.getLookupGroup()).collect(Collectors.toSet());
	}

	public long iterateCount() {
		Map<String, Object> map = CommonUtils.map();
		map.put("schemaName", this.getSchemaName());
		map.put("tableName", this.getName());
		map.put("_baseTime", baseTime);
		if (CommonUtils.isBlank(getDataSourceExpression())) {
			return 0;
		}
		final Object tmp = this.getEvaluator().eval(this.getDataSourceExpression(), map);
		checkTypeCheck("Table.dataSourceExpression", this.getDataSourceExpression(), tmp, Iterable.class);
		final Iterable<?> iterable = CommonUtils.cast(tmp);
		Long knownSize = iterable instanceof com.sqlapp.data.db.command.generator.util.GeneratorMvelUtils.CountedIterable counted
				? counted.size()
				: iterable instanceof java.util.Collection<?> collection ? (long) collection.size() : null;
		if (knownSize != null && knownSize == 0) {
			return 0;
		}
		java.util.Iterator<?> iterator = iterable.iterator();
		Throwable failure = null;
		try {
			long count = 0;
			while (iterator.hasNext()) {
				Object obj = iterator.next();
				if (count == 0 && !CommonUtils.isBlank(getColumnMappingExpression())) {
					Object ret = eval(getColumnMappingExpression(), obj);
					if (ret != null) {
						checkTypeCheck("Table.columnMappingExpression", getColumnMappingExpression(), ret, Map.class);
					}
				}
				if (knownSize != null) {
					return knownSize;
				}
				count++;
			}
			return count;
		} catch (RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			com.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
		}
	}

	private void checkTypeCheck(final String expressionPath, String expression, final Object obj, Class<?> clazz) {
		if (obj == null) {
			throw new InvalidExpressionResultTypeException(expressionPath, expression, null, clazz,
					"Invalid expression result type.");
		}
		if (!(clazz.isAssignableFrom(obj.getClass()))) {
			throw new InvalidExpressionResultTypeException(expressionPath, expression, obj, clazz,
					"Invalid expression result type.");
		}
	}

	@JsonIgnore
	public Iterable<Map<String, Object>> getDataSource() {
		Map<String, Object> map = CommonUtils.map();
		map.put("schemaName", this.getSchemaName());
		map.put("tableName", this.getName());
		map.put("_baseTime", baseTime);
		final Object tmp = this.getEvaluator().eval(this.getDataSourceExpression(), map);
		checkTypeCheck("Table.dataSourceExpression", this.getDataSourceExpression(), tmp, Iterable.class);
		final Iterable<Map<String, Object>> iterable = CommonUtils.cast(tmp);
		return iterable;
	}

	public Map<String, Object> convertColumnMapping(Map<String, Object> map) {
		if (CommonUtils.isBlank(getColumnMappingExpression())) {
			return map;
		}
		if (map == null) {
			return null;
		}
		try {
			// eval adds _baseTime without changing the input row.
			return eval(this.getColumnMappingExpression(), map);
		} catch (RuntimeException e) {
			throw new ExpressionExecutionException("Generator table=" + schemaName + "." + name
					+ ", phase=columnMappingExpression, expression=[" + getColumnMappingExpression() + "]", e);
		}
	}

	@FunctionalInterface
	public interface SQLExceptionConsumer<T> {

		/**
		 * Performs this operation on the given argument.
		 *
		 * @param index index
		 * @param t     the input argument
		 * @throws SQLException
		 */
		void accept(long index, T t) throws SQLException;
	}
}
