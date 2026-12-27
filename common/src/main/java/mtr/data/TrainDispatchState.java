package mtr.data;

/**
 * Per-train dispatch state.
 *
 * <p>Server instances are only touched on the game thread; client instances are only touched on the
 * client thread. The class deliberately has no locks and is never serialized: dispatch holds are a
 * runtime safety measure and are cleared when the world is reloaded.
 */
public final class TrainDispatchState {

	public enum Phase {

		NONE("none"),
		BRAKING("braking"),
		HOLDING("holding");

		private final String json;

		Phase(String json) {
			this.json = json;
		}

		public String json() {
			return json;
		}
	}

	private Phase phase = Phase.NONE;
	private boolean hold;
	private boolean emergencyDoorOpen;
	private boolean holdDoorOpen;
	private boolean doorClosePending;
	private double pathLimit = Double.MAX_VALUE;
	private int entryNextStopIndex = -1;
	private long revision;
	private long updatedAtMillis;
	private String updatedBy = "";

	public Phase getPhase() {
		return phase;
	}

	public boolean isHold() {
		return hold;
	}

	public boolean isEmergencyDoorOpen() {
		return emergencyDoorOpen;
	}

	public boolean isHoldDoorOpen() {
		return holdDoorOpen;
	}

	/**
	 * True while a resumed/released train still has to finish closing its doors. It is part of the
	 * active set so the client snapshot keeps carrying it until {@code doorValue} reaches zero.
	 */
	public boolean isDoorClosePending() {
		return doorClosePending;
	}

	public double getPathLimit() {
		return pathLimit;
	}

	public int getEntryNextStopIndex() {
		return entryNextStopIndex;
	}

	public long getRevision() {
		return revision;
	}

	public long getUpdatedAtMillis() {
		return updatedAtMillis;
	}

	public String getUpdatedBy() {
		return updatedBy;
	}

	/**
	 * Whether this state has anything worth broadcasting. A door-close wait is included, otherwise a
	 * resumed train would leave the client snapshot before its doors have finished closing.
	 */
	public boolean isActive() {
		return phase != Phase.NONE || hold || doorClosePending;
	}

	void setPhase(Phase phase) {
		this.phase = phase == null ? Phase.NONE : phase;
	}

	void setHold(boolean hold) {
		this.hold = hold;
	}

	void setEmergencyDoorOpen(boolean emergencyDoorOpen) {
		this.emergencyDoorOpen = emergencyDoorOpen;
	}

	void setHoldDoorOpen(boolean holdDoorOpen) {
		this.holdDoorOpen = holdDoorOpen;
	}

	void setDoorClosePending(boolean doorClosePending) {
		this.doorClosePending = doorClosePending;
	}

	void setPathLimit(double pathLimit) {
		this.pathLimit = Double.isFinite(pathLimit) ? pathLimit : Double.MAX_VALUE;
	}

	void setEntryNextStopIndex(int entryNextStopIndex) {
		this.entryNextStopIndex = entryNextStopIndex;
	}

	void setUpdated(String by, long atMillis) {
		updatedBy = by == null ? "" : by;
		updatedAtMillis = atMillis;
	}

	/**
	 * Records every real state transition, including the automatic BRAKING -> HOLDING one. Operator
	 * actions call it after a successful change; the automatic transition calls it from the train
	 * simulation.
	 */
	void bumpRevision(String by, long atMillis) {
		revision++;
		setUpdated(by, atMillis);
	}

	void enterHolding(String by, long atMillis) {
		phase = Phase.HOLDING;
		bumpRevision(by, atMillis);
	}

	/**
	 * Client-side snapshot application. Snapshots are full and arrive in order over TCP, so they are
	 * applied unconditionally; comparing revisions here would let a locally advanced BRAKING -> HOLDING
	 * revision reject the authoritative server state.
	 */
	public void applySnapshot(Phase phase, boolean hold, boolean emergencyDoorOpen, boolean holdDoorOpen,
							  boolean doorClosePending, double pathLimit, int entryNextStopIndex, long revision,
							  long updatedAtMillis, String updatedBy) {
		this.phase = phase == null ? Phase.NONE : phase;
		this.hold = hold;
		this.emergencyDoorOpen = emergencyDoorOpen;
		this.holdDoorOpen = holdDoorOpen;
		this.doorClosePending = doorClosePending;
		this.pathLimit = Double.isFinite(pathLimit) ? pathLimit : Double.MAX_VALUE;
		this.entryNextStopIndex = entryNextStopIndex;
		this.revision = revision;
		this.updatedAtMillis = updatedAtMillis;
		this.updatedBy = updatedBy == null ? "" : updatedBy;
	}
}
