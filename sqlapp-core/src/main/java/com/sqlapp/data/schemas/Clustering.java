/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import java.util.function.Supplier;
import javax.xml.stream.XMLStreamException;
import com.sqlapp.data.schemas.properties.ExpressionProperty;
import com.sqlapp.data.schemas.properties.object.ReferenceColumnsProperty;
import com.sqlapp.data.schemas.properties.ClusteringModeProperty;
import com.sqlapp.data.schemas.properties.ClusteringMethodProperty;
import com.sqlapp.util.StaxWriter;
import com.sqlapp.util.ToStringBuilder;

/**
 * Optional physical clustering design, independent of indexes and partitioning.
 */
public final class Clustering extends AbstractDbObject<Clustering>
		implements OrderedReferenceColumns, HasParent<DbCommonObject<?>>, ReferenceColumnsProperty<Clustering>,
		ExpressionProperty<Clustering>, ClusteringModeProperty<Clustering>, ClusteringMethodProperty<Clustering> {
	private static final long serialVersionUID = 1L;
	private final ReferenceColumnCollection columns = new ReferenceColumnCollection(this);
	private String expression;
	private ClusteringMode clusteringMode = ClusteringMode.EXPLICIT;
	private ClusteringMethod clusteringMethod = null;

	public Clustering() {
	}

	@Override
	public int compareTo(Clustering other) {
		return 0;
	}

	@Override
	protected Supplier<Clustering> newInstance() {
		return Clustering::new;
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
	public Clustering setExpression(String value) {
		expression = PhysicalLayoutSupport.expression(value);
		return this;
	}

	@Override
	public ClusteringMode getClusteringMode() {
		return clusteringMode;
	}

	@Override
	public Clustering setClusteringMode(ClusteringMode value) {
		clusteringMode = value;
		return this;
	}

	@Override
	public ClusteringMethod getClusteringMethod() {
		return clusteringMethod;
	}

	@Override
	public Clustering setClusteringMethod(ClusteringMethod value) {
		clusteringMethod = value;
		return this;
	}

	public static Clustering byColumns(String... names) {
		var value = new Clustering();
		PhysicalLayoutSupport.add(value.columns, names);
		return value;
	}

	public static Clustering automatic() {
		return new Clustering().setClusteringMode(ClusteringMode.AUTO);
	}

	public static Clustering none() {
		return new Clustering().setClusteringMode(ClusteringMode.NONE);
	}

	public void validateDefinition(Table table) {
		if (clusteringMode == null)
			throw new IllegalArgumentException("clusteringMode is required");
		PhysicalLayoutSupport.keys(columns, expression, table, clusteringMode == ClusteringMode.EXPLICIT);
	}

	@Override
	public boolean equals(Object obj, EqualsHandler handler) {
		if (!(obj instanceof Clustering other) || !super.equals(obj, handler))
			return false;
		if (!equals(SchemaObjectProperties.REFERENCE_COLUMNS, other, handler))
			return false;
		if (!equals(SchemaProperties.EXPRESSION, other, handler))
			return false;
		if (!equals(SchemaProperties.CLUSTERING_MODE, other, handler))
			return false;
		if (!equals(SchemaProperties.CLUSTERING_METHOD, other, handler))
			return false;
		return handler.equalsResult(this, obj);
	}

	@Override
	protected void writeXmlOptionalAttributes(StaxWriter writer) throws XMLStreamException {
		super.writeXmlOptionalAttributes(writer);
		writer.writeAttribute(SchemaProperties.EXPRESSION, this);
		writer.writeAttribute(SchemaProperties.CLUSTERING_MODE, this);
		writer.writeAttribute(SchemaProperties.CLUSTERING_METHOD, this);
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
		builder.add(SchemaProperties.CLUSTERING_MODE, clusteringMode);
		builder.add(SchemaProperties.CLUSTERING_METHOD, clusteringMethod);
	}
}
