/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.schemas;

import static com.sqlapp.util.CommonUtils.cast;
import static com.sqlapp.util.CommonUtils.cloneMap;
import static com.sqlapp.util.CommonUtils.isEmpty;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.xml.stream.XMLStreamException;

import com.sqlapp.data.converter.ConvertObject;
import com.sqlapp.data.converter.Converter;
import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.converter.DefaultConverter;
import com.sqlapp.data.converter.Formatter;
import com.sqlapp.data.converter.IntervalColumnConverter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.MetaType;
import com.sqlapp.data.schemas.properties.CheckProperty;
import com.sqlapp.data.schemas.properties.HiddenProperty;
import com.sqlapp.data.schemas.properties.MaskingFunctionProperty;
import com.sqlapp.data.schemas.properties.OnUpdateProperty;
import com.sqlapp.data.schemas.properties.PrimaryKeyGetter;
import com.sqlapp.data.schemas.properties.TableNameProperty;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.StaxWriter;
import com.sqlapp.util.ToStringBuilder;
import com.sqlapp.util.xml.AbstractSetValue;
import com.sqlapp.util.xml.EmptyTextSkipHandler;
import com.sqlapp.util.xml.MapHandler;

/**
 * DataColumn
 * 
 */
public final class Column extends AbstractColumn<Column>
		implements HasParent<ColumnCollection>, TableNameProperty<Column>, HiddenProperty<Column>,
		OnUpdateProperty<Column>, PrimaryKeyGetter, CheckProperty<Column>, MaskingFunctionProperty<Column> {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 7183150115593442021L;

	public Column() {
	}

	/**
	 * コンストラクタ
	 * 
	 * @param columnName
	 */
	public Column(final String columnName) {
		super(columnName);
	}

	@Override
	protected Supplier<Column> newInstance() {
		return () -> new Column();
	}

	/**
	 * テーブル名
	 */
	private String tableName = null;
	/** on update */
	private String onUpdate = null;
	/** チェック制約 */
	private CheckConstraint checkConstraint = null;
	/** コンバーター */
	private ConvertObject<?> converter = null;
	/** コンバーターの変数名 */
	public static final String CONVERTER = "converter";
	/** コンバーター */
	private Formatter<?> formatter = null;
	/** コンバーターの変数名 */
	public static final String FORMATTER = "formatter";
	/** 拡張プロパティ */
	private Map<String, Object> extendedProperties = null;
	/** 拡張プロパティの変数名 */
	protected static final String EXTENDED_PROPERTIES = "extendedProperties";
	/** 非表示の変数 */
	private boolean hidden = false;
	/** MaskingFunction */
	private String maskingFunction = null;
	private Domain domain;
	private String domainColumnName;
	private transient DomainColumn domainColumn;

	public String getDomainColumnName() {
		if (domainColumn != null)
			return domainColumn.getName();
		if (getDomain() != null && domainColumnName != null) {
			domainColumn = getDomain().getColumns().get(domainColumnName);
		}
		return domainColumn == null ? domainColumnName : domainColumn.getName();
	}

	public Column setDomainColumnName(String name) {
		domainColumnName = name;
		domainColumn = null;
		getDomainColumnName();
		return this;
	}

	/**
	 * Resolves within this catalog/schema and retains the canonical object for
	 * rename propagation.
	 */
	public Domain getDomain() {
		if (domain != null)
			domain = SchemaUtils.getDomainFromParent(domain, this);
		return domain;
	}

	@Override
	protected void validate() {
		super.validate();
		getDomain();
		getDomainColumnName();
	}

	public Column setDomain(Domain domain) {
		this.domain = domain;
		domainColumn = null;
		if (domain == null)
			domainColumnName = null;
		return this;
	}

	public String getDomainName() {
		return getDomain() == null ? null : getDomain().getName();
	}

	public String getDomainSchemaName() {
		return getDomain() == null ? null : getDomain().getSchemaName();
	}

	public Column setDomainName(String name) {
		// Naming the domain already set keeps its definition (data type, length...).
		if (domain != null && name != null && name.equals(domain.getName())) {
			return this;
		}
		String schema = getDomainSchemaName();
		domain = name == null ? null : new Domain(name).setSchemaName(schema);
		domainColumn = null;
		if (name == null)
			domainColumnName = null;
		return this;
	}

	public Column setDomainSchemaName(String schema) {
		if (domain != null && java.util.Objects.equals(schema, domain.getSchemaName())) {
			return this;
		}
		String name = getDomainName();
		domain = new Domain(name).setSchemaName(schema);
		domainColumn = null;
		return this;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractColumn#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj, final EqualsHandler equalsHandler) {
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		if (!(obj instanceof Column)) {
			return false;
		}
		final Column val = (Column) obj;
		if (!equals("domainName", val, getDomainName(), val.getDomainName(), equalsHandler)
				|| !equals("domainSchemaName", val, getDomainSchemaName(), val.getDomainSchemaName(), equalsHandler)
				|| !equals("domainColumnName", val, getDomainColumnName(), val.getDomainColumnName(), equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.CHECK, val, equalsHandler)) {
			return false;
		}
		if (!equals("checkConstraint", val, getCheckConstraint(), val.getCheckConstraint(), equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.MASKING_FUNCTION, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.HIDDEN, val, equalsHandler)) {
			return false;
		}
		if (!equals(SchemaProperties.ON_UPDATE, val, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	@Override
	public String getCheck() {
		if (this.getCheckConstraint() == null) {
			return null;
		}
		return this.getCheckConstraint().getExpression();
	}

	@Override
	protected void cloneProperties(final Column clone) {
		super.cloneProperties(clone);
		clone.setConverter(this.getConverter());
		clone.setExtendedProperties(cloneMap(getExtendedProperties()));
		clone.setCheckConstraint(this.getCheckConstraint() == null ? null : this.getCheckConstraint().clone());
		clone.domain = getDomain() == null ? null : new Domain(getDomainName()).setSchemaName(getDomainSchemaName());
		clone.domainColumnName = getDomainColumnName();
	}

	@SuppressWarnings("rawtypes")
	public ConvertObject getConverter() {
		if (converter == null) {
			if (getDialect() != null) {
				converter = getDialect().getColumnValueConverter(this);
			}
		}
		if (converter == null) {
			if (this.getArrayDimension() > 0) {
				converter = new DefaultConverter();
			} else if (this.getDataType() != null) {
				converter = Converters.getDefault().getConverter(this.getDataType().getDefaultClass());
				if (this.getDataType().getMetaTtype() == MetaType.INTERVAL) {
					converter = new IntervalColumnConverter((Converter<?>) converter);
				}
			}
			if (converter == null) {
				converter = new DefaultConverter();
			}
		}
		return converter;
	}

	@SuppressWarnings("rawtypes")
	public Formatter getFormatter() {
		if (formatter == null) {
			if (getDialect() != null) {
				formatter = getDialect().getColumnValueConverter(this);
			}
		}
		if (formatter == null) {
			if (this.getDataType() != null) {
				formatter = Converters.getDefault().getConverter(this.getDataType().getDefaultClass());
				if (this.getDataType().getMetaTtype() == MetaType.INTERVAL) {
					formatter = new IntervalColumnConverter((Converter<?>) formatter);
				}
			}
			if (formatter == null) {
				formatter = new DefaultConverter();
			}
		}
		return formatter;
	}

	public Column setConverter(final ConvertObject<?> converter) {
		this.converter = converter;
		return this;
	}

	public Column setFormatter(final Formatter<?> formatter) {
		this.formatter = formatter;
		return this;
	}

	public Map<String, Object> getExtendedProperties() {
		if (extendedProperties == null) {
			extendedProperties = new HashMap<String, Object>();
		}
		return extendedProperties;
	}

	public Column setExtendedProperties(final Map<String, Object> extendedProperties) {
		this.extendedProperties = extendedProperties;
		return this;
	}

	@Override
	public ColumnCollection getParent() {
		return cast(super.getParent());
	}

	protected Column setColumns(final ColumnCollection columns) {
		this.setParent(columns);
		return this;
	}

	@Override
	public Column setArrayDimension(final int dimension) {
		if (getArrayDimension() != dimension) {
			super.setArrayDimension(dimension);
			converter = null;
		}
		return this;
	}

	@Override
	public Column setDataType(final DataType type) {
		final DataType oldType = this.getDataType();
		if (oldType != type) {
			super.setDataType(type);
			this.converter = null;
			final Table table = this.getTable();
			if (table != null && oldType != type) {
				if (table.getRows().getRowIteratorHandler() instanceof DefaultRowIteratorHandler) {
					for (final Row row : table.getRows()) {
						final Object obj = row.get(this);
						row.put(this, obj);
					}
				}
			}
		}
		return instance();
	}

	/**
	 * カラムの属するテーブルの取得
	 * 
	 */
	public Table getTable() {
		return this.getAncestor(Table.class);
	}

	@Override
	protected void toStringDetail(final ToStringBuilder builder) {
		super.toStringDetail(builder);
		if (!isEmpty(this.getCheckConstraint())) {
			builder.add(SchemaProperties.CHECK, this.getCheck());
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.schemas.DbCommonObject#toStringSimple()
	 */
	@Override
	public String toStringSimple() {
		final ToStringBuilder builder = new ToStringBuilder(this.getSimpleName());
		if (this.getParent() == null) {
			builder.add(SchemaProperties.CATALOG_NAME, this.getCatalogName());
			builder.add(SchemaProperties.SCHEMA_NAME, this.getSchemaName());
			builder.add(SchemaProperties.TABLE_NAME, this.getTableName());
		}
		builder.add(SchemaProperties.NAME.getLabel(), this.getName());
		return builder.toString();
	}

	public CheckConstraint getCheckConstraint() {
		return checkConstraint;
	}

	public Column setCheckConstraint(final CheckConstraint checkConstraint) {
		if (checkConstraint != null) {
			checkConstraint.setColumn(this);
		}
		this.checkConstraint = checkConstraint;
		return this;
	}

	@Override
	public Column setCheck(final String check) {
		if (check != null) {
			if (this.checkConstraint != null) {
				this.checkConstraint.setExpression(check);
			} else {
				this.checkConstraint = new CheckConstraint(this);
				this.checkConstraint.setExpression(check);
			}
		} else {
			this.checkConstraint = null;
		}
		return this;
	}

	/**
	 * @return カタログ名を取得します
	 */
	@Override
	public String getCatalogName() {
		final Table table = this.getTable();
		if (table != null) {
			return table.getCatalogName();
		}
		return super.getCatalogName();
	}

	/**
	 * @return スキーマ名を取得します
	 */
	@Override
	public String getSchemaName() {
		final Table table = this.getTable();
		if (table != null) {
			return table.getSchemaName();
		}
		return super.getSchemaName();
	}

	/**
	 * テーブル名を取得します。
	 * 
	 */
	@Override
	public String getTableName() {
		final Table table = this.getTable();
		if (table != null) {
			return table.getName();
		}
		return tableName;
	}

	/**
	 * テーブル名を設定します。
	 * 
	 * @param tableName
	 */
	@Override
	public Column setTableName(final String tableName) {
		this.tableName = tableName;
		return instance();
	}

	@Override
	public String getOnUpdate() {
		return onUpdate;
	}

	@Override
	public Column setOnUpdate(final String onUpdate) {
		this.onUpdate = onUpdate;
		return instance();
	}

	/**
	 * @return the hidden
	 */
	@Override
	public boolean isHidden() {
		return hidden;
	}

	@Override
	public String getMaskingFunction() {
		return maskingFunction;
	}

	@Override
	public Column setMaskingFunction(final String maskingFunction) {
		this.maskingFunction = maskingFunction;
		return instance();
	}

	/**
	 * @param hidden the hidden to set
	 */
	@Override
	public Column setHidden(final boolean hidden) {
		this.hidden = hidden;
		return instance();
	}

	private boolean hasDetailedCheckConstraint() {
		CheckConstraint check = getCheckConstraint();
		return check != null && (!isEmpty(check.getName()) || !check.isEnable() || !check.getSpecifics().isEmpty()
				|| check.getDeferrability() != null || !isEmpty(check.getRemarks()));
	}

	@Override
	protected void writeXmlOptionalAttributes(final StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalAttributes(stax);
		if (!hasDetailedCheckConstraint())
			stax.writeAttribute(SchemaProperties.CHECK, this);
		stax.writeAttribute(SchemaProperties.MASKING_FUNCTION, this);
		stax.writeAttribute(SchemaProperties.ON_UPDATE, this);
		stax.writeAttribute("domainName", getDomainName());
		stax.writeAttribute("domainSchemaName", getDomainSchemaName());
		stax.writeAttribute("domainColumnName", getDomainColumnName());
		if (this.isHidden()) {
			stax.writeAttribute(SchemaProperties.HIDDEN, this);
		}
	}

	@Override
	protected void writeXmlOptionalValues(final StaxWriter stax) throws XMLStreamException {
		super.writeXmlOptionalValues(stax);
		if (hasDetailedCheckConstraint())
			getCheckConstraint().writeXml(stax);
		if (!isEmpty(this.getExtendedProperties())) {
			stax.newLine();
			stax.indent();
			stax.writeElement(EXTENDED_PROPERTIES, this.getExtendedProperties());
		}
	}

	@Override
	protected AbstractNamedObjectXmlReaderHandler<Column> getDbObjectXmlReaderHandler() {
		return new AbstractNamedObjectXmlReaderHandler<Column>(this.newInstance()) {
			@Override
			protected void initializeSetValue() {
				super.initializeSetValue();
				register("domainName", new AbstractSetValue<Column, String>() {
					@Override
					public void setValue(Column target, String name, String value) {
						target.setDomainName(value);
					}
				});
				register("domainSchemaName", new AbstractSetValue<Column, String>() {
					@Override
					public void setValue(Column target, String name, String value) {
						target.setDomainSchemaName(value);
					}
				});
				register("domainColumnName", new AbstractSetValue<Column, String>() {
					@Override
					public void setValue(Column target, String name, String value) {
						target.setDomainColumnName(value);
					}
				});
				register("checkConstraint", new AbstractSetValue<Column, CheckConstraint>() {
					@Override
					public void setValue(Column target, String name, CheckConstraint value) throws XMLStreamException {
						target.setCheckConstraint(value);
					}
				});
				registerChild(new CheckConstraint().getDbObjectXmlReaderHandler().setSetParent(false));
				// Other
				final String keyName = Column.EXTENDED_PROPERTIES;
				register(keyName, new AbstractSetValue<Column, Map<String, Object>>() {
					@Override
					public void setValue(final Column target, final String name, final Map<String, Object> setValue)
							throws XMLStreamException {
						target.setExtendedProperties(setValue);
					}
				});
				registerTransparent(keyName, new MapHandler(), new EmptyTextSkipHandler());
			}

			@Override
			protected ColumnCollection toParent(final Object parentObject) {
				ColumnCollection parent = null;
				if (parentObject instanceof ColumnCollection) {
					parent = (ColumnCollection) parentObject;
				}
				return parent;
			}
		};
	}

	@Override
	public boolean isPrimaryKey() {
		if (this.getTable() == null) {
			return false;
		}
		final UniqueConstraint uc = this.getTable().getConstraints().getPrimaryKeyConstraint();
		if (uc == null) {
			return false;
		}
		for (final ReferenceColumn column : uc.getColumns()) {
			if (column.getColumn() != null) {
				if (CommonUtils.eq(this.getName(), column.getColumn().getName())) {
					return true;
				}
			} else {
				if (CommonUtils.eq(this.getName(), column.getName())) {
					return true;
				}
			}
		}
		return false;
	}

	public boolean isForeignKey() {
		if (this.getTable() == null) {
			return false;
		}
		for (final ForeignKeyConstraint fk : this.getTable().getConstraints().getForeignKeyConstraints()) {
			for (final Column column : fk.getColumns()) {
				if (CommonUtils.eq(this.getName(), column.getName())) {
					return true;
				}
			}
		}
		return false;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.schemas.AbstractDbObject#like(com.sqlapp.data.schemas
	 * .AbstractDbObject)
	 */
	@Override
	public boolean like(final Object obj) {
		if (equals(obj, IncludeFilterEqualsHandler.EQUALS_NAME_HANDLER)) {
			return true;
		} else {
			if (!equals(obj, ExcludeFilterEqualsHandler.EQUALS_WITHOUT_NAME_HANDLER)) {
				return false;
			}
			final Column column = (Column) obj;
			if (this.getOrdinal() != column.getOrdinal()) {
				return false;
			}
			if (this.getParent() == null || column.getParent() == null) {
				return true;
			}
			// 他に同じ名前のがある場合はそちらを優先
			Column eqName = column.getParent().get(this.getName());
			if (eqName != null) {
				return false;
			}
			eqName = this.getParent().get(column.getName());
			if (eqName != null) {
				return false;
			}
			return true;
		}
	}

	@Override
	public Column setName(final String name) {
		final String origianlName = this.getName();
		if (CommonUtils.eq(name, origianlName)) {
			return instance();
		}
		final Table table = this.getTable();
		if (table != null) {
			// change child relation
			final List<ReferenceColumnCollection> childColumnsList = table.getChildRelations().stream()
					.filter(fk -> fk.getRelatedColumns() != null).filter(obj -> {
						for (final ReferenceColumn refColumn : obj.getRelatedColumns()) {
							if (CommonUtils.eq(refColumn.getName(), origianlName)) {
								return true;
							}
						}
						return false;
					}).map(fk -> fk.getRelatedColumns()).collect(Collectors.toList());
			changeReferenceColumnName(origianlName, name, childColumnsList);
			// change parent relation
			final List<List<Column>> parentColumnsList = table.getConstraints().getForeignKeyConstraints().stream()
					.filter(fk -> fk.getColumns() != null).filter(obj -> {
						for (final Column column : obj.getColumns()) {
							if (CommonUtils.eq(column.getName(), origianlName)) {
								return true;
							}
						}
						return false;
					}).map(fk -> fk.getColumns()).collect(Collectors.toList());
			changeColumnName(origianlName, name, parentColumnsList);
			// change index columns
			final List<ReferenceColumnCollection> indexColumnsList = table.getIndexes().stream().filter(obj -> {
				for (final ReferenceColumn refColumn : obj.getColumns()) {
					if (CommonUtils.eq(refColumn.getName(), origianlName)) {
						return true;
					}
				}
				return false;
			}).map(obj -> obj.getColumns()).collect(Collectors.toList());
			changeReferenceColumnName(origianlName, name, indexColumnsList);
			// change index include columns
			final List<ReferenceColumnCollection> indexIncludesColumnsList = table.getIndexes().stream().filter(obj -> {
				for (final ReferenceColumn refColumn : obj.getIncludes()) {
					if (CommonUtils.eq(refColumn.getName(), origianlName)) {
						return true;
					}
				}
				return false;
			}).map(obj -> obj.getColumns()).collect(Collectors.toList());
			changeReferenceColumnName(origianlName, name, indexIncludesColumnsList);
			// change unique constraint columns
			final List<ReferenceColumnCollection> ucColumnsList = table.getConstraints().getUniqueConstraints().stream()
					.filter(obj -> {
						for (final ReferenceColumn refColumn : obj.getColumns()) {
							if (CommonUtils.eq(refColumn.getName(), origianlName)) {
								return true;
							}
						}
						return false;
					}).map(obj -> obj.getColumns()).collect(Collectors.toList());
			changeReferenceColumnName(origianlName, name, ucColumnsList);
			// change unique constraint columns
			final List<ReferenceColumnCollection> ecColumnsList = table.getConstraints().getExcludeConstraints()
					.stream().filter(obj -> {
						for (final ReferenceColumn refColumn : obj.getColumns()) {
							if (CommonUtils.eq(refColumn.getName(), origianlName)) {
								return true;
							}
						}
						return false;
					}).map(obj -> obj.getColumns()).collect(Collectors.toList());
			changeReferenceColumnName(origianlName, name, ecColumnsList);
			// change partitioning columns
			changeReferenceColumnName(origianlName, name, ecColumnsList);
			if (table.getPartitioning() != null) {
				changeReferenceColumnName(origianlName, name, table.getPartitioning().getPartitioningColumns());
				changeReferenceColumnName(origianlName, name, table.getPartitioning().getSubPartitioningColumns());
			}
			// change index partitioning columns
			table.getIndexes().stream().filter(obj -> obj.getPartitioning() != null).map(obj -> obj.getPartitioning())
					.forEach(p -> {
						changeReferenceColumnName(origianlName, name, p.getPartitioningColumns());
						changeReferenceColumnName(origianlName, name, p.getSubPartitioningColumns());
					});
			// change temporal period columns
			table.getTemporalPeriods().forEach(period -> {
				if (CommonUtils.eq(period.getStartColumnName(), origianlName)) {
					period.setStartColumnName(name);
				}
				if (CommonUtils.eq(period.getEndColumnName(), origianlName)) {
					period.setEndColumnName(name);
				}
			});
			if (table.getSystemVersioning() != null
					&& CommonUtils.eq(table.getSystemVersioning().getTransactionIdColumnName(), origianlName)) {
				table.getSystemVersioning().setTransactionIdColumnName(name);
			}
		}
		super.setName(name);
		return instance();
	}

	private void changeReferenceColumnName(final String originalName, final String name,
			final List<ReferenceColumnCollection> columnsList) {
		if (CommonUtils.isEmpty(columnsList)) {
			return;
		}
		columnsList.forEach(cc -> {
			cc.forEach(c -> {
				if (CommonUtils.eq(c.getName(), originalName)) {
					c.setName(name);
				}
			});
		});
		columnsList.forEach(cc -> {
			cc.renew();
		});
	}

	private void changeReferenceColumnName(final String originalName, final String name,
			final ReferenceColumnCollection columns) {
		if (CommonUtils.isEmpty(columns)) {
			return;
		}
		columns.forEach(c -> {
			if (CommonUtils.eq(c.getName(), originalName)) {
				c.setName(name);
			}
		});
		columns.renew();
	}

	private void changeColumnName(final String originalName, final String name, final List<List<Column>> columnsList) {
		if (columnsList == null) {
			return;
		}
		columnsList.forEach(cc -> {
			for (final Column column : cc) {
				if (column != this && CommonUtils.eq(column.getName(), originalName)) {
					column.setName(name);
				}
			}
		});
	}
}
