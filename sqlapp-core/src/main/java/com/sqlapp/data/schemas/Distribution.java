/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import java.util.function.Supplier;
import javax.xml.stream.XMLStreamException;
import com.sqlapp.data.schemas.properties.ExpressionProperty;
import com.sqlapp.data.schemas.properties.object.ReferenceColumnsProperty;
import com.sqlapp.data.schemas.properties.DistributionTypeProperty;
import com.sqlapp.data.schemas.properties.BucketCountProperty;
import com.sqlapp.util.StaxWriter;
import com.sqlapp.util.ToStringBuilder;

/**
 * Optional physical distribution design, independent of indexes and
 * partitioning.
 */
public final class Distribution extends AbstractDbObject<Distribution>
		implements OrderedReferenceColumns, HasParent<DbCommonObject<?>>, ReferenceColumnsProperty<Distribution>,
		ExpressionProperty<Distribution>, DistributionTypeProperty<Distribution>, BucketCountProperty<Distribution> {
	private static final long serialVersionUID = 1L;
	private final ReferenceColumnCollection columns = new ReferenceColumnCollection(this);
	private String expression;
	private DistributionType distributionType = null;
	private Integer bucketCount = null;

	public Distribution() {
	}

	@Override
	public int compareTo(Distribution other) {
		return 0;
	}

	@Override
	protected Supplier<Distribution> newInstance() {
		return Distribution::new;
	}

	@Override
	public DbCommonObject<?> getParent() {
		return super.getParent();
	}

	@Override
	public ReferenceColumnCollection getColumns() {
		return columns;
	}

	@Override
	public String getExpression() {
		return expression;
	}

	@Override
	public Distribution setExpression(String value) {
		expression = PhysicalLayoutSupport.expression(value);
		return this;
	}

	@Override
	public DistributionType getDistributionType() {
		return distributionType;
	}

	@Override
	public Distribution setDistributionType(DistributionType value) {
		distributionType = value;
		return this;
	}

	@Override
	public Integer getBucketCount() {
		return bucketCount;
	}

	@Override
	public Distribution setBucketCount(Integer value) {
		if (value != null && value <= 0)
			throw new IllegalArgumentException("bucketCount must be positive");
		bucketCount = value;
		return this;
	}

	public static Distribution hash(String... names) {
		var value = new Distribution().setDistributionType(DistributionType.HASH);
		PhysicalLayoutSupport.add(value.columns, names);
		return value;
	}

	public static Distribution replicated() {
		return new Distribution().setDistributionType(DistributionType.REPLICATED);
	}

	public void validateDefinition(Table table) {
		if (distributionType == null)
			throw new IllegalArgumentException("distributionType is required");
		if (distributionType == DistributionType.HASH && expression != null)
			throw new IllegalArgumentException(
					"HASH distribution requires column keys; use EXPRESSION for native expressions");
		boolean keys = distributionType == DistributionType.HASH || distributionType == DistributionType.EXPRESSION;
		PhysicalLayoutSupport.keys(columns, expression, table, keys);
		if (distributionType == DistributionType.EXPRESSION && expression == null)
			throw new IllegalArgumentException("EXPRESSION distribution requires an expression");
		if (bucketCount != null && distributionType != DistributionType.HASH)
			throw new IllegalArgumentException("bucketCount is supported only for HASH distribution");
	}

	@Override
	public boolean equals(Object obj, EqualsHandler handler) {
		if (!(obj instanceof Distribution other) || !super.equals(obj, handler))
			return false;
		if (!equals(SchemaObjectProperties.REFERENCE_COLUMNS, other, handler))
			return false;
		if (!equals(SchemaProperties.EXPRESSION, other, handler))
			return false;
		if (!equals(SchemaProperties.DISTRIBUTION_TYPE, other, handler))
			return false;
		if (!equals(SchemaProperties.BUCKET_COUNT, other, handler))
			return false;
		return handler.equalsResult(this, obj);
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter writer) throws XMLStreamException {
		super.writeXmlOptionalAttributes(writer);
		writer.writeAttribute(SchemaProperties.EXPRESSION, this);
		writer.writeAttribute(SchemaProperties.DISTRIBUTION_TYPE, this);
		writer.writeAttribute(SchemaProperties.BUCKET_COUNT, this);
	}

	@Override
	protected void writeXmlOptionalValues(StaxWriter writer) throws XMLStreamException {
		if (!columns.isEmpty())
			columns.writeXml("columns", writer);
		super.writeXmlOptionalValues(writer);
	}

	@Override
	protected void toString(ToStringBuilder builder) {
		super.toString(builder);
		builder.add(SchemaObjectProperties.REFERENCE_COLUMNS, columns);
		builder.add(SchemaProperties.EXPRESSION, expression);
		builder.add(SchemaProperties.DISTRIBUTION_TYPE, distributionType);
		builder.add(SchemaProperties.BUCKET_COUNT, bucketCount);
	}
}
