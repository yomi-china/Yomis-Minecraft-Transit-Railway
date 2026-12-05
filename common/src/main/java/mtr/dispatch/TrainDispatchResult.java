package mtr.dispatch;

import mtr.data.TrainDispatchState;

/**
 * Immutable outcome of a dispatch command. {@code changed=false} with {@code OK} is the idempotent
 * success case (for example an emergency stop on a train that is already braking).
 */
public record TrainDispatchResult(
		TrainDispatchStatus status,
		long trainId,
		long revision,
		TrainDispatchState.Phase phase,
		boolean hold,
		boolean changed,
		String by,
		long atMillis,
		String detail) {

	public boolean ok() {
		return status.isOk();
	}

	public static TrainDispatchResult error(TrainDispatchStatus status, String detail) {
		return new TrainDispatchResult(status, 0, 0, TrainDispatchState.Phase.NONE, false, false, "", 0, detail);
	}
}
