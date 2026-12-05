package mtr.dispatch;

import java.util.Locale;

/**
 * Stable result codes. The enum is append-only because the C2S result packet sends its ordinal; the
 * web layer uses {@link #errorId()} instead.
 */
public enum TrainDispatchStatus {

	OK,
	INVALID_ACTION,
	PROTOCOL_MISMATCH,
	NOT_PERMITTED,
	TRAIN_NOT_FOUND,
	TRAIN_SHUNTING,
	TRAIN_OFF_ROUTE,
	TRAIN_MANUAL,
	STALE_STATE,
	RATE_LIMITED,
	EDITOR_OFFLINE,
	NO_SERVER,
	SERVER_ERROR;

	public boolean isOk() {
		return this == OK;
	}

	public String errorId() {
		return name().toLowerCase(Locale.ROOT);
	}
}
