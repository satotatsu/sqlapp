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

package com.sqlapp.data.db.datatype;

/**
 * UINTを表す型
 * 
 * @author satoh
 *
 */
public class UIntType extends AbstractNoSizeType<UIntType> {

	/** serialVersionUID */
	private static final long serialVersionUID = -8658816953027318522L;

	/**
	 * コンストラクタ
	 */
	public UIntType() {
		this(DataType.UINT.getTypeName());
	}

	protected UIntType(String dataTypeName) {
		this.setDataType(DataType.UINT);
		this.initialize(dataTypeName);
		this.setUnsigned(true);
		this.setOctetSize(4L);
		setDefaultValueLiteral("0");
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.datatype.DbDataType#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof UIntType)) {
			return false;
		}
		return true;
	}
}
