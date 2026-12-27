package mtr.shunt;

public enum ShuntState {
	OFF,
	ACTIVE,
	AWAIT,
	HELD,
	FROZEN;

	public static ShuntState fromOrdinal(int ordinal) {
		final ShuntState[] all = values();
		return ordinal >= 0 && ordinal < all.length ? all[ordinal] : OFF;
	}

	public boolean isRunning() {
		return this == ACTIVE || this == AWAIT || this == HELD;
	}
}
