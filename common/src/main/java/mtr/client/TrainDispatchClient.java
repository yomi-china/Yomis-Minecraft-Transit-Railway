package mtr.client;

import mtr.data.TrainClient;
import mtr.data.TrainDispatchState;
import mtr.dispatch.TrainDispatchStatus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client-side cache of the server's dispatch snapshots. The snapshots are full replacements, so a
 * train that disappears from the list is cleared; a train that appears later gets the cached state
 * attached when its {@link TrainClient} is created.
 */
public final class TrainDispatchClient {

	private static final Map<Long, Snapshot> CACHE = new HashMap<>();
	private static final AtomicLong REQUEST_IDS = new AtomicLong();

	private static volatile Result lastResult;

	private TrainDispatchClient() {
	}

	public static long nextRequestId() {
		return REQUEST_IDS.incrementAndGet();
	}

	public static void onSnapshot(List<Snapshot> snapshots) {
		CACHE.clear();
		if (snapshots != null) {
			for (final Snapshot snapshot : snapshots) {
				if (snapshot != null) {
					CACHE.put(snapshot.trainId(), snapshot);
				}
			}
		}

		for (final TrainClient train : ClientData.TRAINS) {
			if (train == null) {
				continue;
			}
			final Snapshot snapshot = CACHE.get(train.id);
			if (snapshot != null) {
				apply(train, snapshot);
			} else {
				clear(train);
			}
		}
	}

	/**
	 * Called when a new {@link TrainClient} enters the client world, so a train that is already held
	 * does not simulate normal departure for up to one snapshot interval.
	 */
	public static void attach(TrainClient train) {
		if (train == null) {
			return;
		}
		final Snapshot snapshot = CACHE.get(train.id);
		if (snapshot != null) {
			apply(train, snapshot);
		}
	}

	public static void onResult(long requestId, TrainDispatchStatus status, long trainId, long revision,
								TrainDispatchState.Phase phase, boolean hold, long atMillis) {
		lastResult = new Result(requestId, status, trainId, revision, phase, hold, atMillis);
		if (status != null && !status.isOk()) {
			System.out.println("[MTR-Dispatch] request " + requestId + " for train " + trainId + " failed: " + status.errorId());
		}
	}

	public static Result getLastResult() {
		return lastResult;
	}

	private static void apply(TrainClient train, Snapshot snapshot) {
		train.applyDispatchSnapshot(snapshot.phase(), snapshot.hold(), snapshot.emergencyDoorOpen(),
				snapshot.holdDoorOpen(), snapshot.doorClosePending(), snapshot.pathLimit(),
				snapshot.entryNextStopIndex(), snapshot.revision(), 0, "");
	}

	private static void clear(TrainClient train) {
		train.applyDispatchSnapshot(TrainDispatchState.Phase.NONE, false, false, false,
				false, Double.MAX_VALUE, -1, 0, 0, "");
	}

	public record Snapshot(long trainId, long revision, TrainDispatchState.Phase phase, boolean hold,
						   boolean emergencyDoorOpen, boolean holdDoorOpen, boolean doorClosePending,
						   double pathLimit, int entryNextStopIndex) {
	}

	public record Result(long requestId, TrainDispatchStatus status, long trainId, long revision,
						 TrainDispatchState.Phase phase, boolean hold, long atMillis) {
	}
}
