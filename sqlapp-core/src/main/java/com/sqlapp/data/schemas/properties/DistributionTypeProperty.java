/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.properties;

import com.sqlapp.data.schemas.DistributionType;

public interface DistributionTypeProperty<T> {
	DistributionType getDistributionType();

	T setDistributionType(DistributionType value);
}
