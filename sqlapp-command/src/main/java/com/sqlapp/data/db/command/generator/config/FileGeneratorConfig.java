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

import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.sqlapp.data.db.command.generator.config.strategy.AbstractValueSelectionFunction;
import com.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.iterator.IteratorCloseUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * クエリー生成設定
 */
@Getter
@Setter
public class FileGeneratorConfig {
	/** 生成タイプ */
	@JsonProperty(index = 0)
	private String lookupGroup;
	/** data expression */
	@JsonProperty(index = 1)
	private String dataSourceExpression;
	/** data mapping */
	@JsonProperty(index = 2)
	private String columnMappingExpression;
	@JsonProperty(index = 3)
	private int limit = Integer.MAX_VALUE;
	@JsonProperty(index = 4)
	private int offset = 0;
	/** ValueSelectStrateg */
	@JsonProperty(index = 5)
	private ValueSelectStrategy selectionStrategy;
	@JsonProperty(index = 6)
	private String selectionStrategyWeightExpression;
	@JsonIgnore
	private List<Map<String, Object>> values;
	@JsonIgnore
	private Column[] relationColumns;
	@JsonIgnore
	private AbstractValueSelectionFunction valueSelectionFunction;
	@JsonIgnore
	private TableGeneratorConfig tableGeneratorConfig;

	public FileGeneratorConfig() {
		selectionStrategy = ValueSelectStrategy.NEXT_VALUE;
	}

	@JsonIgnore
	public String getConditionKey() {
		// Numbers first and the text itself last, so keys cannot collide.
		return limit + ":" + offset + ":" + dataSourceExpression.trim();
	}

	/**
	 * 式でデータを読み込みます
	 * 
	 */
	public void loadData() {
		this.values = CommonUtils.list();
		long i = 0;
		final Object objTmp = tableGeneratorConfig.eval(dataSourceExpression);
		if (!(objTmp instanceof Iterable)) {
			throw new IllegalArgumentException(
					"File lookup " + lookupGroup + ": dataSourceExpression must return Iterable");
		}
		@SuppressWarnings("unchecked")
		final Iterable<Map<String, Object>> itr = (Iterable<Map<String, Object>>) objTmp;
		final Iterator<Map<String, Object>> iterator = itr.iterator();
		Throwable failure = null;
		try {
			while (values.size() < limit && iterator.hasNext()) {
				final Map<String, Object> obj = iterator.next();
				if (i < offset) {
					i++;
					continue;
				}
				values.add(internKeyMap(obj));
				i++;
			}
		} catch (RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			// Close file-backed iterators even when limit stops reading early.
			IteratorCloseUtils.close(failure, iterator);
		}
		valueSelectionFunction = selectionStrategy.createValueSelectionFunction(this.values,
				// Weights are evaluated like other expressions, with _baseTime available.
				selectionStrategyWeightExpression, (expression, row) -> this.tableGeneratorConfig.eval(expression, row),
				this.tableGeneratorConfig.createSelectionRandom("FileGeneratorConfig:" + lookupGroup));
	}

	private Map<String, Object> internKeyMap(Map<String, Object> map) {
		// Case-insensitive once at load time instead of copying for every row.
		return CommonUtils.caseInsensitiveMap(map);
	}

	/**
	 * コピー元からクエリの結果をコピーします
	 * 
	 * @param original コピー元
	 */
	public void copyData(FileGeneratorConfig original) {
		this.values = original.values;
		valueSelectionFunction = selectionStrategy.createValueSelectionFunction(original.values,
				// Weights are evaluated like other expressions, with _baseTime available.
				selectionStrategyWeightExpression, (expression, row) -> this.tableGeneratorConfig.eval(expression, row),
				this.tableGeneratorConfig.createSelectionRandom("FileGeneratorConfig:" + lookupGroup));
	}

	/**
	 * 値をインデックスを指定して取得します。
	 * 
	 * @param i
	 * @return
	 */
	public Map<String, Object> getValueMap(int i) {
		final Map<String, Object> map = valueSelectionFunction.get(i);
		if (map == null) {
			return map;
		}
		if (CommonUtils.isEmpty(columnMappingExpression)) {
			// Loaded values are already case-insensitive and are only read.
			return map;
		}
		return CommonUtils.caseInsensitiveMap(convertValue(map));
	}

	private Map<String, Object> convertValue(Map<String, Object> obj) {
		if (CommonUtils.isEmpty(columnMappingExpression)) {
			return obj;
		}
		return tableGeneratorConfig.eval(columnMappingExpression, obj);
	}

}
