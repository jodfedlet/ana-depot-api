package com.anadepot.core.delivery.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * The ten departments of Haiti, with the identifier the administrative dataset gives each one ({@link HaitiDivisions}). The enum names are what orders and delivery zones stored before the
 * dataset existed; the dataset is the source of every name, commune and communal section.
 */
public enum HaitiDepartment {
	ARTIBONITE("HT05"), CENTRE("HT06"), GRAND_ANSE("HT08"), NIPPES("HT10"), NORD("HT03"), NORD_EST("HT04"), NORD_OUEST("HT09"), OUEST("HT01"), SUD("HT07"), SUD_EST("HT02");

	private final String datasetId;

	HaitiDepartment(String datasetId) {
		this.datasetId = datasetId;
	}

	/** "HT01" for OUEST: the department's identifier in the administrative dataset. */
	public String datasetId() {
		return datasetId;
	}

	public static Optional<HaitiDepartment> byDatasetId(String id) {
		return Arrays.stream(values()).filter(d -> d.datasetId.equals(id)).findFirst();
	}
}
