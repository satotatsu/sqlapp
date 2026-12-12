/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.properties.object;

import com.sqlapp.data.schemas.Distribution;

public interface DistributionProperty<T> {
	Distribution getDistribution();

	T setDistribution(Distribution value);
}
