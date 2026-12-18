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

/**
 * スキーマ比較用のデフォルトのハンドラー
 * 
 * @author 竜夫
 *
 */
public class DefaultSchemaEqualsHandler extends ExcludeFilterEqualsHandler {

	public static final DefaultSchemaEqualsHandler DEFAULT_INSTANCE = new DefaultSchemaEqualsHandler();

	/**
	 * Next sequence/identity values. They advance with every insert, so comparing
	 * them by default would report a difference between any two live databases.
	 */
	private static final java.util.Set<String> SEQUENCE_VALUE_PROPERTIES = java.util.Set.of(
			SchemaProperties.LAST_VALUE.getLabel(), SchemaProperties.IDENTITY_LAST_VALUE.getLabel());

	/** Whether next sequence/identity values are compared. */
	private boolean compareSequenceValues = false;

	/**
	 * Whether the partitions of a partitioned table that exists on both sides take
	 * part in the comparison.
	 */
	private boolean comparePartitions = false;

	/**
	 * Whether partition changes that SQL cannot be generated for are left out with
	 * a warning instead of stopping the SQL generation.
	 */
	private boolean skipPartitionChanges = false;

	public DefaultSchemaEqualsHandler() {
		super(SchemaProperties.CREATED_AT.getLabel(), SchemaProperties.LAST_ALTERED_AT.getLabel(),
				SchemaProperties.STATISTICS.getLabel(), SchemaProperties.DISPLAY_NAME.getLabel(),
				SchemaProperties.DISPLAY_REMARKS.getLabel(), SchemaProperties.VIRTUAL.getLabel(),
				SchemaProperties.OCTET_LENGTH.getLabel(), SchemaObjectProperties.ROWS.getLabel());
	}

	/**
	 * @return true when {@code lastValue} and {@code identityLastValue} take part in
	 *         the comparison. Defaults to false.
	 */
	public boolean isCompareSequenceValues() {
		return compareSequenceValues;
	}

	/**
	 * Includes the next sequence/identity values in the comparison, for example to
	 * verify a migration or to generate RESTART statements. Do not change the
	 * shared {@link #DEFAULT_INSTANCE}; use a new instance instead.
	 *
	 * @param compareSequenceValues true to compare next values
	 */
	public DefaultSchemaEqualsHandler setCompareSequenceValues(final boolean compareSequenceValues) {
		this.compareSequenceValues = compareSequenceValues;
		return this;
	}

	/**
	 * @return true when the partitions of partitioned tables take part in the
	 *         comparison. Defaults to false.
	 */
	public boolean isComparePartitions() {
		return comparePartitions;
	}

	/**
	 * Includes the partitions of partitioned tables in the comparison, so that a
	 * schema difference adds, changes and drops them. By default they are left
	 * out: partitions are maintained with a partition policy
	 * ({@code planPartitionMaintenance} and {@code applyPartitionMaintenance}),
	 * and a difference against a fixed schema would otherwise drop the partitions
	 * that the maintenance created, with their rows.
	 * <p>
	 * Left out are, for a partitioned table on both sides, its partitions as
	 * tables (PostgreSQL {@code PARTITION OF}) and the {@link Partition} and
	 * {@link SubPartition} elements of its {@link Partitioning}. A new partitioned
	 * table is still created with its partitions, and the partition key of a
	 * table is still compared. Do not change the shared
	 * {@link #DEFAULT_INSTANCE}; use a new instance instead.
	 * </p>
	 *
	 * @param comparePartitions true to compare partitions
	 * @return this
	 */
	public DefaultSchemaEqualsHandler setComparePartitions(final boolean comparePartitions) {
		this.comparePartitions = comparePartitions;
		return this;
	}

	/**
	 * @param difference a difference
	 * @return true when the difference was computed with a
	 *         {@link DefaultSchemaEqualsHandler} that compares partitions, or
	 *         with another equals handler
	 */
	public static boolean isComparePartitions(final DbObjectDifference difference) {
		return difference == null || !(difference.getUsedEqualsHandler() instanceof DefaultSchemaEqualsHandler handler)
				|| handler.isComparePartitions();
	}

	@Override
	protected boolean excludes(final DbObjectCollection<?> originals, final DbObjectCollection<?> targets,
			final Object original, final Object target) {
		if (comparePartitions) {
			return false;
		}
		if (original instanceof AbstractPartition || target instanceof AbstractPartition) {
			// a partition element of a partitioning that exists on both sides
			return originals != null && targets != null;
		}
		final Table before = original instanceof Table table ? table : null;
		final Table after = target instanceof Table table ? table : null;
		if (before == null && after == null) {
			return false;
		}
		final PartitionParent beforeParent = before != null ? before.getPartitionParent() : null;
		final PartitionParent afterParent = after != null ? after.getPartitionParent() : null;
		if (isEmpty(beforeParent) && isEmpty(afterParent)) {
			return false;
		}
		// a partition as a table: left out while its partitioned table is on both
		// sides; with a new or dropped partitioned table it goes with that table
		final PartitionParent parent = !isEmpty(beforeParent) ? beforeParent : afterParent;
		return hasTable(originals, parent) && hasTable(targets, parent);
	}

	private static boolean isEmpty(final PartitionParent parent) {
		return parent == null || parent.getTableName() == null;
	}

	/**
	 * @return true when the partitioned table of {@code parent} is in the schema of
	 *         {@code tables} or in another schema of its catalog
	 */
	private static boolean hasTable(final DbObjectCollection<?> tables, final PartitionParent parent) {
		if (!(tables instanceof TableCollection collection)) {
			return false;
		}
		final Schema schema = collection.getParent();
		final String schemaName = parent.getSchemaName();
		if (schema == null || schemaName == null || schemaName.equalsIgnoreCase(schema.getName())) {
			if (collection.get(parent.getTableName()) != null) {
				return true;
			}
			if (schema == null || schemaName == null) {
				return false;
			}
		}
		final Catalog catalog = schema.getCatalog();
		if (catalog == null) {
			return false;
		}
		final Schema other = catalog.getSchemas().get(schemaName);
		return other != null && other.getTables().get(parent.getTableName()) != null;
	}

	/**
	 * @return true when partition changes that SQL cannot be generated for, such
	 *         as a changed partition bound, are left out with a warning. Defaults
	 *         to false: the SQL generation stops with an
	 *         {@link IllegalArgumentException} that lists the changes.
	 */
	public boolean isSkipPartitionChanges() {
		return skipPartitionChanges;
	}

	/**
	 * Leaves out partition changes that SQL cannot be generated for, such as a
	 * changed bound or parent of a partition, or a changed partition key of a
	 * partitioned table. The differences still appear in the comparison; the
	 * dialect writes a warning ({@code SqlType.COMMENT}) for each of them instead
	 * of stopping the SQL generation. Do not change the shared
	 * {@link #DEFAULT_INSTANCE}; use a new instance instead.
	 *
	 * @param skipPartitionChanges true to leave the changes out with a warning
	 * @return this
	 */
	public DefaultSchemaEqualsHandler setSkipPartitionChanges(final boolean skipPartitionChanges) {
		this.skipPartitionChanges = skipPartitionChanges;
		return this;
	}

	/**
	 * @param difference a difference
	 * @return true when the difference was computed with a
	 *         {@link DefaultSchemaEqualsHandler} that skips partition changes
	 */
	public static boolean isSkipPartitionChanges(final DbObjectDifference difference) {
		return difference != null && difference.getUsedEqualsHandler() instanceof DefaultSchemaEqualsHandler handler
				&& handler.isSkipPartitionChanges();
	}

	@Override
	public boolean valueEquals(final String propertyName, final Object object1, final Object object2,
			final Object value1, final Object value2, final java.util.function.BooleanSupplier p) {
		if (!compareSequenceValues && SEQUENCE_VALUE_PROPERTIES.contains(propertyName)) {
			return true;
		}
		if (!comparePartitions && object1 instanceof Partitioning before && object2 instanceof Partitioning after) {
			if (SchemaObjectProperties.PARTITIONS.getLabel().equals(propertyName)) {
				return true;
			}
			// the number of listed partitions; a number set alone (HASH) is compared
			if (SchemaProperties.PARTITION_SIZE.getLabel().equals(propertyName) && !before.getPartitions().isEmpty()
					&& !after.getPartitions().isEmpty()) {
				return true;
			}
		}
		return super.valueEquals(propertyName, object1, object2, value1, value2, p);
	}

	@Override
	public DefaultSchemaEqualsHandler setColumnRenameDetection(final ColumnRenameDetection columnRenameDetection) {
		super.setColumnRenameDetection(columnRenameDetection);
		return this;
	}

	@Override
	public DefaultSchemaEqualsHandler setColumnRenameDeclarations(
			final ColumnRenameDeclarations columnRenameDeclarations) {
		super.setColumnRenameDeclarations(columnRenameDeclarations);
		return this;
	}

	@Override
	public DefaultSchemaEqualsHandler clone() {
		return (DefaultSchemaEqualsHandler) super.clone();
	}

}
