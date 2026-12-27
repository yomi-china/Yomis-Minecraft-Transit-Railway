package mtr.shunt;

import mtr.data.Rail;
import mtr.data.RailwayData;
import mtr.data.Siding;
import mtr.data.Train;
import mtr.data.TrainServer;
import mtr.data.TransportMode;
import mtr.packet.PacketTrainDataGuiServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class ShuntManager {

	public static int RAIL_VERSION;

	public static void bumpRailVersion() {
		RAIL_VERSION++;
	}

	private static final int ACTION_TOGGLE = 0;
	private static final int ACTION_REVERSE = 1;
	private static final int ACTION_SELECT = 2;

	private final RailwayData railwayData;
	private final Level world;
	private final ArrayDeque<Op> queue = new ArrayDeque<>();

	public ShuntManager(RailwayData railwayData, Level world) {
		this.railwayData = railwayData;
		this.world = world;
	}

	public void handleAction(ServerPlayer player, long trainId, int action) {
		if (queue.size() < ShuntConstants.MAX_OP_QUEUE) {
			queue.add(new Op(player.getUUID(), trainId, action, 0, 0));
		}
	}

	public void handleSelect(ServerPlayer player, long trainId, int requestId, int option) {
		if (queue.size() < ShuntConstants.MAX_OP_QUEUE) {
			queue.add(new Op(player.getUUID(), trainId, ACTION_SELECT, requestId, option));
		}
	}

	public void drainOps() {
		final Map<BlockPos, Map<BlockPos, Rail>> rails = railwayData.getRailsMap();

		while (!queue.isEmpty()) {
			final Op op = queue.poll();
			final Player rawPlayer = world.getPlayerByUUID(op.playerUuid);
			if (!(rawPlayer instanceof ServerPlayer)) {
				continue;
			}
			final ServerPlayer player = (ServerPlayer) rawPlayer;
			final TrainServer train = findTrain(op.trainId);
			if (train == null) {
				continue;
			}
			final Siding siding = railwayData.dataCache.sidingIdMap.get(train.sidingId);
			if (siding == null) {
				continue;
			}
			if (!train.isPlayerRiding(player)) {
				// Every shunting command is issued from inside the train. A request from anywhere else is stale or
				// forged, and honouring it would drive a train with nobody in it.
				sendDeny(player, train, ShuntReason.DENIED_NOT_RIDING);
				continue;
			}

			if (op.action == ACTION_SELECT) {
				if (train.shuntSession != null) {
					train.shuntSession.select(world, player, op.requestId, op.option, rails);
				}
				continue;
			}
			if (op.action == ACTION_REVERSE) {
				if (train.shuntSession != null) {
					train.shuntSession.reverse(world, player, rails);
				}
				continue;
			}

			if (train.shuntSession == null) {
				final ShuntReason reason = canEnter(train, player, siding);
				if (reason != null) {
					sendDeny(player, train, reason);
					continue;
				}
				final ShuntSession session = new ShuntSession(train);
				session.ignoreOneWay = siding.getShuntIgnoreOneWay();
				final ShuntReason enterReason = session.enter(world, player, rails);
				if (enterReason != null) {
					sendDeny(player, train, enterReason);
					continue;
				}
				train.shuntSession = session;
			} else {
				if (train.shuntSession.state == ShuntState.FROZEN && !siding.getShuntMode()) {
					sendDeny(player, train, ShuntReason.DENIED_SHUNT_DISABLED);
					continue;
				}
				final ShuntReason reason = train.shuntSession.toggle(world, player, rails);
				if (reason != null) {
					sendDeny(player, train, reason);
				}
			}
		}
	}

	public static void tickTrain(Level world, TrainServer train, Map<BlockPos, Map<BlockPos, Rail>> rails, Set<TrainServer> sync) {
		tickTrain(world, train, rails, sync, false);
	}

	public static void tickTrain(Level world, TrainServer train, Map<BlockPos, Map<BlockPos, Rail>> rails, Set<TrainServer> sync, boolean ignoreOneWay) {
		final ShuntSession session = train.shuntSession;
		if (session == null || rails == null) {
			return;
		}
		// Read from the siding on every tick rather than only on entry, so the option changes behaviour
		// immediately instead of waiting for the next shunting session.
		session.ignoreOneWay = ignoreOneWay;
		session.tick(world, rails);
		session.syncCounter++;
		if (session.syncDirty || session.syncCounter >= ShuntConstants.SYNC_INTERVAL) {
			// Client-side prediction and the server can drift (holds, dead ends), and MTR only syncs on
			// edges; a periodic sync turns any drift into a small correction instead of a teleport.
			session.syncCounter = 0;
			session.syncDirty = false;
			sync.add(train);
		}
	}

	private ShuntReason canEnter(TrainServer train, ServerPlayer player, Siding siding) {
		if (train.isDispatchLocked()) {
			// A remotely held or emergency-stopped train must not be pulled into a shunting session:
			// the two state machines would both try to own its speed and doors.
			return ShuntReason.DENIED_DISPATCH_LOCK;
		}
		if (!siding.getShuntMode()) {
			return ShuntReason.DENIED_SHUNT_DISABLED;
		}
		if (train.transportMode != TransportMode.TRAIN) {
			return ShuntReason.DENIED_NOT_TRAIN;
		}
		if (!train.isManualAllowed || !train.isCurrentlyManual()) {
			return ShuntReason.DENIED_NOT_MANUAL;
		}
		if (!train.isPlayerRiding(player)) {
			return ShuntReason.DENIED_NOT_RIDING;
		}
		if (!Train.isHoldingKey(player) && !Train.isHoldingOnboardTool(player)) {
			return ShuntReason.DENIED_NOT_RIDING;
		}
		if (train.getSpeed() > ShuntConstants.EPSILON) {
			return ShuntReason.DENIED_NOT_STOPPED;
		}
		if (train.path == null || train.path.isEmpty()) {
			return ShuntReason.DENIED_NO_RAIL;
		}
		return null;
	}

	private TrainServer findTrain(long trainId) {
		for (final Siding siding : railwayData.sidings) {
			for (final TrainServer train : siding.getTrains()) {
				if (train != null && train.id == trainId) {
					return train;
				}
			}
		}
		return null;
	}

	private void sendDeny(ServerPlayer player, TrainServer train, ShuntReason reason) {
		PacketTrainDataGuiServer.sendShuntStatusS2C(player, train.id, train.getShuntState(), reason.ordinal(), 0);
	}

	private static class Op {

		private final UUID playerUuid;
		private final long trainId;
		private final int action;
		private final int requestId;
		private final int option;

		private Op(UUID playerUuid, long trainId, int action, int requestId, int option) {
			this.playerUuid = playerUuid;
			this.trainId = trainId;
			this.action = action;
			this.requestId = requestId;
			this.option = option;
		}
	}
}
