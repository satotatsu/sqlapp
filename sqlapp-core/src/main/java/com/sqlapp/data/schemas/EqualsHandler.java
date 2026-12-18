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

import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

/**
 * equalsの判定を行うためのインタフェース
 * 
 * @author satoh
 * 
 */
public class EqualsHandler implements Cloneable {

	public static final EqualsHandler DEFAULT_INSTANCE = new EqualsHandler();

	private BiPredicate<Object, Object> referenceEqualsPredicate = (object1, object2) -> {
		if (object1 == object2) {
			return true;
		}
		if (object2 == null) {
			return false;
		}
		return false;
	};

	private EqualsPredicate valueEqualsPredicate = (propertyName, eq, object1, object2, value1, value2) -> {
		return eq;
	};

	private BiPredicate<Object, Object> equalsLastPredicate = (object1, object2) -> {
		return true;
	};

	private ColumnRenameDetection columnRenameDetection = ColumnRenameDetection.NONE;

	/**
	 * @return whether the diff infers column renames;
	 *         {@link ColumnRenameDetection#NONE} by default
	 */
	public ColumnRenameDetection getColumnRenameDetection() {
		return columnRenameDetection;
	}

	/**
	 * Sets whether the diff infers column renames. Do not change a shared instance
	 * such as {@link #DEFAULT_INSTANCE}; use a new instance instead.
	 *
	 * @param columnRenameDetection NONE, INFER or EXPLICIT
	 * @return this
	 */
	public EqualsHandler setColumnRenameDetection(final ColumnRenameDetection columnRenameDetection) {
		this.columnRenameDetection = java.util.Objects.requireNonNull(columnRenameDetection, "columnRenameDetection");
		return this;
	}

	private ColumnRenameDeclarations columnRenameDeclarations = ColumnRenameDeclarations.EMPTY;

	/**
	 * @return the declared column renames used with
	 *         {@link ColumnRenameDetection#EXPLICIT}; empty by default
	 */
	public ColumnRenameDeclarations getColumnRenameDeclarations() {
		return columnRenameDeclarations;
	}

	/**
	 * Sets the declared column renames. Declarations need
	 * {@link ColumnRenameDetection#EXPLICIT}: the diff rejects them with any other
	 * mode, so that an intended rename never silently becomes a DROP and an ADD.
	 *
	 * @param columnRenameDeclarations the declarations
	 * @return this
	 */
	public EqualsHandler setColumnRenameDeclarations(final ColumnRenameDeclarations columnRenameDeclarations) {
		this.columnRenameDeclarations = java.util.Objects.requireNonNull(columnRenameDeclarations,
				"columnRenameDeclarations");
		return this;
	}

	/**
	 * Checks that the rename mode and the declarations fit together.
	 *
	 * @throws ColumnRenameDeclarationException when declarations are set without
	 *                                          EXPLICIT
	 */
	public void validateColumnRenameSettings() {
		if (!columnRenameDeclarations.isEmpty() && columnRenameDetection != ColumnRenameDetection.EXPLICIT) {
			throw new ColumnRenameDeclarationException("Column rename declarations need columnRenameDetection "
					+ "EXPLICIT, but it is " + columnRenameDetection + "; set EXPLICIT or remove the declarations");
		}
	}

	/**
	 * @return the referenceEqualsPredicate
	 */
	public BiPredicate<Object, Object> getReferenceEqualsPredicate() {
		return referenceEqualsPredicate;
	}

	/**
	 * @param referenceEqualsPredicate the referenceEqualsPredicate to set
	 */
	public void setReferenceEqualsPredicate(BiPredicate<Object, Object> referenceEqualsPredicate) {
		this.referenceEqualsPredicate = referenceEqualsPredicate;
	}

	/**
	 * @return the valueEqualsPredicate
	 */
	public EqualsPredicate getValueEqualsPredicate() {
		return valueEqualsPredicate;
	}

	/**
	 * @param valueEqualsPredicate the valueEqualsPredicate to set
	 */
	public void setValueEqualsPredicate(EqualsPredicate valueEqualsPredicate) {
		this.valueEqualsPredicate = valueEqualsPredicate;
	}

	/**
	 * @return the equalsLastPredicate
	 */
	public BiPredicate<Object, Object> getEqualsLastPredicate() {
		return equalsLastPredicate;
	}

	/**
	 * @param equalsLastPredicate the equalsLastPredicate to set
	 */
	public void setEqualsLastPredicate(BiPredicate<Object, Object> equalsLastPredicate) {
		this.equalsLastPredicate = equalsLastPredicate;
	}

	@FunctionalInterface
	public static interface EqualsPredicate {
		boolean contextEquals(String propertyName, boolean eq, Object object1, Object object2, Object value1,
				Object value2);
	}

	/**
	 * 参照の比較結果を返します
	 * 
	 * @param object1 比較対象オブジェクト1
	 * @param object2 比較対象オブジェクト2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean referenceEquals(Object object1, Object object2) {
		return getReferenceEqualsPredicate().test(object1, object2);
	}

	/**
	 * プロパティの値の比較を実施します。
	 * 
	 * @param propertyName プロパティ名
	 * @param object1      比較対象オブジェクト1
	 * @param object2      比較対象オブジェクト2
	 * @param value1       比較対象値1
	 * @param value2       比較対象値2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean valueEquals(String propertyName, Object object1, Object object2, Object value1, Object value2,
			BooleanSupplier p) {
		if (value1 instanceof DbCommonObject) {
			if (((DbCommonObject<?>) value1).equals(value2, this)) {
				return true;
			} else {
				return false;
			}
		}
		return getValueEqualsPredicate().contextEquals(propertyName, p.getAsBoolean(), object1, object2, value1,
				value2);
	}

	/**
	 * Whether an element of a collection is left out of a difference entirely: no
	 * addition, deletion or change is reported for it, so no SQL is generated for
	 * it. The comparison of the owning objects is not changed.
	 *
	 * @param originals collection before, or {@code null}
	 * @param targets   collection after, or {@code null}
	 * @param original  element before, or {@code null} for an addition
	 * @param target    element after, or {@code null} for a deletion
	 * @return true to leave the element out. Defaults to false.
	 */
	protected boolean excludes(final DbObjectCollection<?> originals, final DbObjectCollection<?> targets,
			final Object original, final Object target) {
		return false;
	}

	/**
	 * 最終的な比較結果を返します
	 * 
	 * @param object1 比較対象オブジェクト1
	 * @param object2 比較対象オブジェクト2
	 * @return 同じ場合はtrue、それ以外はfalse
	 */
	protected boolean equalsResult(Object object1, Object object2) {
		return getEqualsLastPredicate().test(object1, object2);
	}

	@Override
	public EqualsHandler clone() {
		EqualsHandler clone;
		try {
			clone = (EqualsHandler) super.clone();
			return clone;
		} catch (CloneNotSupportedException e) {
			throw new RuntimeException(e);
		}
	}
}
