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

public interface ScaleProperties<T> {

	/**
	 * Scaleを取得します
	 * 
	 * @return Scale
	 */
	int getScale();

	/**
	 * Scaleを設定します
	 * 
	 * @param Scale
	 */
	T setScale(final int scale);

	/**
	 * Default Scaleを取得します
	 * 
	 * @return Default Scale
	 */
	Integer getDefaultScale();

	/**
	 * Default Scaleを設定します
	 * 
	 * @param defaultScale
	 */
	T setDefaultScale(Integer defaultScale);

	/**
	 * MAX Scaleを取得します
	 * 
	 * @return MAX Scale
	 */
	Integer getMaxScale();

	/**
	 * MAX Scaleを設定します
	 * 
	 * @param maxScale
	 */
	T setMaxScale(Integer maxScale);

	/**
	 * 最大値とデフォルト値を考慮したscaleを取得します
	 * 
	 * @param scale
	 * @return 最大値とデフォルト値を考慮したscale
	 */
	Integer getScale(Integer scale);
}
