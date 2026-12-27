package mtr.dispatch;

import java.util.Locale;

/**
 * Stable action identifiers shared by the HTTP endpoint and the C2S packets. Unknown identifiers are
 * rejected rather than guessed, so a newer client cannot accidentally trigger a different action.
 */
public enum TrainDispatchAction {

	EMERGENCY_STOP("emergency_stop"),
	RESUME("resume"),
	HOLD("hold"),
	RELEASE_HOLD("release_hold");

	private final String id;

	TrainDispatchAction(String id) {
		this.id = id;
	}

	public String id() {
		return id;
	}

	public static TrainDispatchAction byId(String id) {
		if (id == null) {
			return null;
		}
		final String normalized = id.trim().toLowerCase(Locale.ROOT);
		for (final TrainDispatchAction action : values()) {
			if (action.id.equals(normalized)) {
				return action;
			}
		}
		return null;
	}
}
