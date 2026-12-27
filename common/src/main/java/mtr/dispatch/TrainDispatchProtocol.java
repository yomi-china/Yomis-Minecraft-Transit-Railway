package mtr.dispatch;

import mtr.data.TrainDispatchState;

/**
 * Wire constants for the dispatch packets. Version 1 is the only accepted version; the result packet
 * reports {@link TrainDispatchStatus#PROTOCOL_MISMATCH} instead of executing a newer payload.
 */
public final class TrainDispatchProtocol {

	public static final byte VERSION = 1;

	public static final byte ACTION_EMERGENCY_STOP = 1;
	public static final byte ACTION_RESUME = 2;
	public static final byte ACTION_HOLD = 3;
	public static final byte ACTION_RELEASE_HOLD = 4;

	public static final byte PHASE_NONE = 0;
	public static final byte PHASE_BRAKING = 1;
	public static final byte PHASE_HOLDING = 2;

	public static final int MAX_PAYLOAD_BYTES = 8192;

	private TrainDispatchProtocol() {
	}

	public static byte phaseToByte(TrainDispatchState.Phase phase) {
		if (phase == null) {
			return PHASE_NONE;
		}
		switch (phase) {
			case BRAKING:
				return PHASE_BRAKING;
			case HOLDING:
				return PHASE_HOLDING;
			default:
				return PHASE_NONE;
		}
	}

	public static TrainDispatchState.Phase phaseFromByte(int value) {
		switch (value) {
			case PHASE_BRAKING:
				return TrainDispatchState.Phase.BRAKING;
			case PHASE_HOLDING:
				return TrainDispatchState.Phase.HOLDING;
			default:
				return TrainDispatchState.Phase.NONE;
		}
	}

	public static byte actionToByte(TrainDispatchAction action) {
		if (action == null) {
			return 0;
		}
		switch (action) {
			case EMERGENCY_STOP:
				return ACTION_EMERGENCY_STOP;
			case RESUME:
				return ACTION_RESUME;
			case HOLD:
				return ACTION_HOLD;
			case RELEASE_HOLD:
				return ACTION_RELEASE_HOLD;
			default:
				return 0;
		}
	}

	public static TrainDispatchAction actionFromByte(int value) {
		switch (value) {
			case ACTION_EMERGENCY_STOP:
				return TrainDispatchAction.EMERGENCY_STOP;
			case ACTION_RESUME:
				return TrainDispatchAction.RESUME;
			case ACTION_HOLD:
				return TrainDispatchAction.HOLD;
			case ACTION_RELEASE_HOLD:
				return TrainDispatchAction.RELEASE_HOLD;
			default:
				return null;
		}
	}

	public static byte statusToByte(TrainDispatchStatus status) {
		return (byte) (status == null ? TrainDispatchStatus.SERVER_ERROR.ordinal() : status.ordinal());
	}

	public static TrainDispatchStatus statusFromByte(int value) {
		final TrainDispatchStatus[] values = TrainDispatchStatus.values();
		return value >= 0 && value < values.length ? values[value] : TrainDispatchStatus.SERVER_ERROR;
	}
}
