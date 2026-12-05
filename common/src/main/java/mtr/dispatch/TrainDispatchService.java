package mtr.dispatch;

import io.netty.buffer.Unpooled;
import mtr.Registry;
import mtr.data.RailwayData;
import mtr.data.Siding;
import mtr.data.TrainDispatchState;
import mtr.data.TrainServer;
import mtr.packet.IPacket;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server-authoritative dispatch orchestration shared by the HTTP endpoint and the C2S packets.
 *
 * <p>All methods run on the game thread. Permission checks belong to the entry points; this class
 * owns the state transition, rate limit, audit, rider notification and the in-game state snapshot.
 */
public final class TrainDispatchService {

	private static final String LOG_PREFIX = "[MTR-Dispatch]";
	private static final int SYNC_INTERVAL_TICKS = 20;
	private static final double RATE_PER_SECOND = 4.0;
	private static final double RATE_BURST = 8.0;
	private static final int MAX_BUCKET_ENTRIES = 128;
	private static final long BUCKET_IDLE_MILLIS = 5 * 60 * 1000L;

	private static final Map<ServerLevel, Map<Long, Active>> ACTIVE = new HashMap<>();
	private static final Map<UUID, Bucket> BUCKETS = new HashMap<>();
	private static long tickCounter;

	private TrainDispatchService() {
	}

	public static TrainDispatchResult execute(ServerPlayer actor, ServerLevel level, long trainId,
											  TrainDispatchAction action, long expectedRevision,
											  String requestId, boolean fromWeb) {
		if (actor == null || level == null) {
			return error(TrainDispatchStatus.NOT_PERMITTED, "No player or world context", trainId);
		}
		if (action == null) {
			return error(TrainDispatchStatus.INVALID_ACTION, "Unknown dispatch action", trainId);
		}

		final RailwayData railwayData = RailwayData.getInstance(level);
		if (railwayData == null) {
			return error(TrainDispatchStatus.NO_SERVER, "This world has no railway data", trainId);
		}

		final TrainContext context = findTrain(railwayData, trainId);
		if (context == null) {
			return error(TrainDispatchStatus.TRAIN_NOT_FOUND, "No train with that id exists in this world", trainId);
		}

		final TrainServer train = context.train();
		final TrainDispatchState state = train.getDispatchState();
		if (train.isShunting()) {
			return fromState(TrainDispatchStatus.TRAIN_SHUNTING, train, false, "The train is being shunted");
		}
		if (!train.getIsOnRoute()) {
			return fromState(TrainDispatchStatus.TRAIN_OFF_ROUTE, train, false, "The train is not in service");
		}
		if (action == TrainDispatchAction.HOLD && train.isCurrentlyManual()) {
			return fromState(TrainDispatchStatus.TRAIN_MANUAL, train, false, "A driver is in control; release the hold instead");
		}
		if (expectedRevision != 0 && expectedRevision != state.getRevision()) {
			return fromState(TrainDispatchStatus.STALE_STATE, train, false, "The train state changed before this command was applied");
		}
		if (!allow(actor.getUUID())) {
			return fromState(TrainDispatchStatus.RATE_LIMITED, train, false, "Too many dispatch commands");
		}

		final String by = actor.getName().getString();
		final List<String> before = auditSnapshot(state, "none");
		final boolean changed;
		try {
			switch (action) {
				case EMERGENCY_STOP:
					changed = train.applyEmergencyStop(by);
					break;
				case RESUME:
					changed = train.applyResume(by);
					break;
				case HOLD:
					changed = train.applyHold(by);
					break;
				case RELEASE_HOLD:
					changed = train.applyReleaseHold(by);
					break;
				default:
					return error(TrainDispatchStatus.INVALID_ACTION, "Unknown dispatch action", trainId);
			}
		} catch (Exception e) {
			log("failed to apply " + action.id() + " to train " + trainId + ": " + e);
			e.printStackTrace();
			return fromState(TrainDispatchStatus.SERVER_ERROR, train, false, "The server could not apply that command");
		}

		if (changed) {
			try {
				track(level, context.siding(), train);
				broadcast(level);
			} catch (Exception e) {
				log("could not broadcast dispatch state for train " + trainId + ": " + e);
			}
			try {
				writeAudit(actor, level, context.siding(), train, action, before);
			} catch (Exception e) {
				log("could not write the audit record for train " + trainId + ": " + e);
			}
			try {
				train.notifyRiders(level, riderKey(action), by);
			} catch (Exception e) {
				log("could not notify riders of train " + trainId + ": " + e);
			}
			log("actor=" + by + " train=" + trainId + " action=" + action.id() + " transport=" + (fromWeb ? "web" : "packet")
					+ " changed=true revision=" + state.getRevision() + " phase=" + state.getPhase().json()
					+ " hold=" + state.isHold() + (requestId == null || requestId.isEmpty() ? "" : " request=" + requestId));
		} else {
			log("actor=" + by + " train=" + trainId + " action=" + action.id() + " transport=" + (fromWeb ? "web" : "packet")
					+ " changed=false revision=" + state.getRevision() + " (idempotent)");
		}

		return fromState(TrainDispatchStatus.OK, train, changed, changed ? "" : "The requested state was already active");
	}

	/**
	 * State snapshot pump: detects the automatic BRAKING -> HOLDING revision change, drops trains that
	 * left service, and sends a full active snapshot every second while a train needs one.
	 */
	public static void tick(MinecraftServer server) {
		if (ACTIVE.isEmpty()) {
			return;
		}

		tickCounter++;
		final Iterator<Map.Entry<ServerLevel, Map<Long, Active>>> levels = ACTIVE.entrySet().iterator();
		while (levels.hasNext()) {
			final Map.Entry<ServerLevel, Map<Long, Active>> levelEntry = levels.next();
			final ServerLevel level = levelEntry.getKey();
			final Map<Long, Active> trains = levelEntry.getValue();
			boolean dirty = false;

			final Iterator<Map.Entry<Long, Active>> iterator = trains.entrySet().iterator();
			while (iterator.hasNext()) {
				final Active active = iterator.next().getValue();
				if (!active.siding.getTrains().contains(active.train) || !active.train.getDispatchState().isActive()) {
					iterator.remove();
					dirty = true;
					continue;
				}
				if (active.cachedRevision != active.train.getDispatchState().getRevision()) {
					dirty = true;
				}
			}

			if (trains.isEmpty()) {
				sendSnapshot(level, level.players());
				levels.remove();
				continue;
			}
			if (dirty || tickCounter % SYNC_INTERVAL_TICKS == 0) {
				sendSnapshot(level, level.players());
			}
		}
	}

	public static void sendSnapshotTo(ServerPlayer player) {
		if (player == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		final Map<Long, Active> trains = ACTIVE.get(level);
		if (trains == null || trains.isEmpty()) {
			return;
		}
		sendSnapshot(level, List.of(player));
	}

	public static void reset() {
		ACTIVE.clear();
		BUCKETS.clear();
		tickCounter = 0;
	}

	private static void track(ServerLevel level, Siding siding, TrainServer train) {
		final Map<Long, Active> trains = ACTIVE.computeIfAbsent(level, key -> new HashMap<>());
		final Active active = trains.get(train.id);
		if (active == null) {
			trains.put(train.id, new Active(train, siding, train.getDispatchState().getRevision()));
		} else {
			active.cachedRevision = train.getDispatchState().getRevision();
		}
	}

	private static void broadcast(ServerLevel level) {
		sendSnapshot(level, level.players());
		final Map<Long, Active> trains = ACTIVE.get(level);
		if (trains == null || trains.isEmpty()) {
			ACTIVE.remove(level);
		}
	}

	private static void sendSnapshot(ServerLevel level, List<ServerPlayer> recipients) {
		final Map<Long, Active> trains = ACTIVE.get(level);
		final List<Active> actives = new ArrayList<>();
		if (trains != null) {
			final Iterator<Map.Entry<Long, Active>> iterator = trains.entrySet().iterator();
			while (iterator.hasNext()) {
				final Active active = iterator.next().getValue();
				if (!active.siding.getTrains().contains(active.train) || !active.train.getDispatchState().isActive()) {
					iterator.remove();
					continue;
				}
				actives.add(active);
				active.cachedRevision = active.train.getDispatchState().getRevision();
			}
		}

		if (recipients == null || recipients.isEmpty()) {
			return;
		}

		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeByte(TrainDispatchProtocol.VERSION);
		packet.writeInt(actives.size());
		for (final Active active : actives) {
			final TrainDispatchState state = active.train.getDispatchState();
			packet.writeLong(active.train.id);
			packet.writeLong(state.getRevision());
			packet.writeByte(TrainDispatchProtocol.phaseToByte(state.getPhase()));
			packet.writeBoolean(state.isHold());
			packet.writeBoolean(state.isEmergencyDoorOpen());
			packet.writeBoolean(state.isHoldDoorOpen());
			packet.writeBoolean(state.isDoorClosePending());
			packet.writeDouble(state.getPathLimit());
			packet.writeInt(state.getEntryNextStopIndex());
		}

		for (final ServerPlayer player : recipients) {
			try {
				Registry.sendToPlayer(player, IPacket.PACKET_TRAIN_DISPATCH_STATE, packet);
			} catch (Exception e) {
				log("could not send dispatch state to " + player.getName().getString() + ": " + e);
			}
		}
	}

	private static TrainContext findTrain(RailwayData railwayData, long trainId) {
		for (final Siding siding : railwayData.sidings) {
			if (siding == null) {
				continue;
			}
			for (final TrainServer train : siding.getTrains()) {
				if (train != null && train.id == trainId) {
					return new TrainContext(siding, train);
				}
			}
		}
		return null;
	}

	private static void writeAudit(ServerPlayer actor, ServerLevel level, Siding siding, TrainServer train,
								   TrainDispatchAction action, List<String> before) {
		final RailwayData railwayData = RailwayData.getInstance(level);
		if (railwayData == null) {
			return;
		}
		final String name = siding.name == null || siding.name.isEmpty() ? train.trainId : siding.name;
		railwayData.railwayDataLoggingModule.addEvent(actor, TrainServer.class, train.id, name, before,
				auditSnapshot(train.getDispatchState(), action.id()));
	}

	private static List<String> auditSnapshot(TrainDispatchState state, String action) {
		return List.of(
				"\"dispatchRevision\":" + state.getRevision(),
				"\"emergency\":\"" + state.getPhase().json() + "\"",
				"\"hold\":" + state.isHold(),
				"\"action\":\"" + action + "\""
		);
	}

	private static String riderKey(TrainDispatchAction action) {
		switch (action) {
			case EMERGENCY_STOP:
				return "gui.mtr.dispatch_emergency_applied";
			case RESUME:
				return "gui.mtr.dispatch_resumed";
			case HOLD:
				return "gui.mtr.dispatch_hold_applied";
			case RELEASE_HOLD:
				return "gui.mtr.dispatch_hold_released";
			default:
				return "gui.mtr.dispatch_emergency_applied";
		}
	}

	private static boolean allow(UUID uuid) {
		final long now = System.nanoTime();
		final long nowMillis = System.currentTimeMillis();
		final Bucket bucket = BUCKETS.computeIfAbsent(uuid, key -> new Bucket(now, nowMillis));
		final double elapsedSeconds = Math.max(0, now - bucket.lastNanos) / 1_000_000_000.0;
		bucket.tokens = Math.min(RATE_BURST, bucket.tokens + elapsedSeconds * RATE_PER_SECOND);
		bucket.lastNanos = now;
		bucket.lastUsedMillis = nowMillis;

		if (BUCKETS.size() > MAX_BUCKET_ENTRIES) {
			final long cutoff = nowMillis - BUCKET_IDLE_MILLIS;
			BUCKETS.entrySet().removeIf(entry -> entry.getValue().lastUsedMillis < cutoff);
		}

		if (bucket.tokens < 1.0) {
			return false;
		}
		bucket.tokens -= 1.0;
		return true;
	}

	private static TrainDispatchResult fromState(TrainDispatchStatus status, TrainServer train, boolean changed, String detail) {
		final TrainDispatchState state = train.getDispatchState();
		return new TrainDispatchResult(status, train.id, state.getRevision(), state.getPhase(), state.isHold(),
				changed, state.getUpdatedBy(), state.getUpdatedAtMillis(), detail == null ? "" : detail);
	}

	private static TrainDispatchResult error(TrainDispatchStatus status, String detail, long trainId) {
		return new TrainDispatchResult(status, trainId, 0, TrainDispatchState.Phase.NONE, false, false, "", 0,
				detail == null ? "" : detail);
	}

	private static void log(String message) {
		System.out.println(LOG_PREFIX + " " + message);
	}

	private record TrainContext(Siding siding, TrainServer train) {
	}

	private static final class Active {

		private final TrainServer train;
		private final Siding siding;
		private long cachedRevision;

		private Active(TrainServer train, Siding siding, long cachedRevision) {
			this.train = train;
			this.siding = siding;
			this.cachedRevision = cachedRevision;
		}
	}

	private static final class Bucket {

		private double tokens;
		private long lastNanos;
		private long lastUsedMillis;

		private Bucket(long lastNanos, long lastUsedMillis) {
			this.tokens = RATE_BURST;
			this.lastNanos = lastNanos;
			this.lastUsedMillis = lastUsedMillis;
		}
	}
}
