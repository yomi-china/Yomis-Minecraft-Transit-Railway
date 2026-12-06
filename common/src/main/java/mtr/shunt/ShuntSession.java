package mtr.shunt;

import mtr.data.Rail;
import mtr.data.RailType;
import mtr.data.TrainServer;
import mtr.packet.PacketTrainDataGuiServer;
import mtr.path.PathData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntToDoubleFunction;

public class ShuntSession {

	public final TrainServer train;
	public ShuntPath path = new ShuntPath();

	public ShuntState state = ShuntState.OFF;
	public ShuntJunction pendingJunction;
	public int requestId;
	public UUID ownerUuid;

	public int ownerMissingTicks;
	public int idleTicks;
	public int frozenTicks;
	public int frozenStatusCounter;

	public double deadEndDistance = -1;
	public boolean trackMissing;
	public boolean requestDelivered;
	public int lastRailVersion;
	public int syncCounter;
	public int validateCounter;
	public boolean syncDirty;

	/**
	 * Mirrors the siding's "ignore one-way tracks" option. Refreshed by {@link ShuntManager} every tick so a
	 * change in the siding screen applies to a session that is already running.
	 */
	public boolean ignoreOneWay;

	public ShuntSession(TrainServer train) {
		this.train = train;
	}

	public ShuntReason enter(Level world, ServerPlayer player, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		final List<PathData> current = train.path;
		if (current == null || current.isEmpty()) {
			return ShuntReason.DENIED_NO_RAIL;
		}

		final int headIndex = train.getIndex(0, train.spacing, false);
		if (headIndex < 0 || headIndex >= current.size()) {
			return ShuntReason.DENIED_NO_RAIL;
		}
		final PathData headData = current.get(headIndex);
		if (headData.rail == null) {
			return ShuntReason.DENIED_NO_RAIL;
		}
		final Map<BlockPos, Rail> headConnections = rails.get(headData.startingPos);
		if (headConnections == null || headConnections.get(headData.getEndingPos()) == null) {
			return ShuntReason.DENIED_NO_RAIL;
		}

		final ShuntPath newPath = new ShuntPath();
		double progress;
		boolean newReversed = train.isReversed();

		final List<ShuntOption> forwardOptions = ShuntWalker.enumerate(rails, headData.getEndingPos(), headData, train.transportMode, ignoreOneWay);
		if (forwardOptions.isEmpty()) {
			progress = buildReversePrefix(current, index -> train.getDistance(index - 1), headIndex, train.getRailProgress(), rails, newPath);
			if (progress >= 0) {
				newReversed = !train.isReversed();
			} else {
				progress = buildForwardPrefix(current, headIndex, newPath);
			}
		} else {
			progress = buildForwardPrefix(current, headIndex, newPath);
		}

		if (newPath.isEmpty()) {
			return ShuntReason.DENIED_NO_RAIL;
		}

		ownerUuid = player.getUUID();
		ownerMissingTicks = 0;
		idleTicks = 0;
		frozenTicks = 0;
		deadEndDistance = -1;
		trackMissing = false;
		state = ShuntState.ACTIVE;
		path = newPath;

		train.applyShuntPath(path.rails, path.distances, progress, path.size() - 1, newReversed, true, true);
		train.setShuntOwner(ownerUuid);
		train.setShuntState(ShuntState.ACTIVE.ordinal());
		train.setRouteId(0);

		lastRailVersion = ShuntManager.RAIL_VERSION;
		walk(world, rails);
		syncDirty = true;
		sendStatus(world, ShuntReason.ENTERED);
		return null;
	}

	public ShuntReason toggle(Level world, ServerPlayer player, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		if (state == ShuntState.OFF) {
			return null;
		}

		if (state == ShuntState.FROZEN) {
			if (!canControl(player)) {
				return ShuntReason.DENIED_NOT_OWNER;
			}
			if (train.getSpeed() > ShuntConstants.EPSILON) {
				return ShuntReason.DENIED_NOT_STOPPED;
			}
			state = ShuntState.ACTIVE;
			ownerUuid = player.getUUID();
			train.setShuntOwner(ownerUuid);
			train.setShuntState(ShuntState.ACTIVE.ordinal());
			train.setRouteId(0);
			idleTicks = 0;
			frozenTicks = 0;
			ownerMissingTicks = 0;
			requestDelivered = false;
			walk(world, rails);
			syncDirty = true;
			sendStatusTo(player, ShuntReason.ENTERED);
			return null;
		}

		if (!isOwner(player)) {
			// A running movement belongs to its driver: freezing it is that driver's decision alone. Anyone else
			// may only take over once the lock is vacant, which updateOwnerLease grants after the grace period;
			// freezing here instead would hand the newcomer a stopped train nobody asked them to stop.
			if (ownerUuid != null && ownerMissingTicks <= ShuntConstants.OWNER_GRACE_TICKS) {
				return ShuntReason.DENIED_NOT_OWNER;
			}
			claim(world, player);
			return null;
		}

		if (train.getSpeed() > ShuntConstants.EPSILON) {
			return ShuntReason.DENIED_NOT_STOPPED;
		}

		freeze(world);
		return null;
	}

	private void claim(Level world, ServerPlayer player) {
		// Ownership handover only: the path, the speed and any pending junction stay exactly as they are, so the
		// train keeps driving and just gains a driver who is able to answer it.
		final ServerPlayer previousOwner = getOwnerPlayer(world);
		ownerUuid = player.getUUID();
		train.setShuntOwner(ownerUuid);
		ownerMissingTicks = 0;
		requestDelivered = false;
		syncDirty = true;
		if (previousOwner != null && !previousOwner.getUUID().equals(player.getUUID())) {
			// Collapse the old driver's junction list: it belongs to a request only the new driver can answer.
			PacketTrainDataGuiServer.sendShuntClearS2C(previousOwner, train.id, requestId, ShuntClearReason.INVALID.ordinal(), -1);
		}
		sendStatusTo(player, ShuntReason.CLAIMED);
	}

	public boolean select(Level world, ServerPlayer player, int selectedRequestId, int option, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		if (state != ShuntState.AWAIT || pendingJunction == null) {
			return false;
		}
		if (!canControl(player)) {
			sendStatusTo(player, ShuntReason.DENIED_NOT_OWNER);
			return false;
		}
		if (selectedRequestId != pendingJunction.requestId || option < 0 || option >= pendingJunction.options.size()) {
			return false;
		}
		if (train.getRailProgress() >= pendingJunction.distance - ShuntConstants.EPSILON) {
			return false;
		}

		final ShuntJunction junction = pendingJunction;
		pendingJunction = null;
		deadEndDistance = -1;
		trackMissing = false;

		path.truncateAfter(junction.pathIndex + 1);
		path.append(ShuntWalker.entry(junction.options.get(option), junction.node));
		train.applyShuntPath(path.rails, path.distances, train.getRailProgress(), path.size() - 1, train.isReversed(), true, false);

		state = ShuntState.ACTIVE;
		train.setShuntState(ShuntState.ACTIVE.ordinal());
		walk(world, rails);
		syncDirty = true;
		sendClear(world, ShuntClearReason.CHOSEN, option);
		return true;
	}

	public boolean reverse(Level world, ServerPlayer player, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		if (!canControl(player)) {
			sendStatusTo(player, ShuntReason.DENIED_NOT_OWNER);
			return false;
		}
		if (train.getSpeed() > ShuntConstants.EPSILON) {
			sendStatus(world, ShuntReason.DENIED_NOT_STOPPED);
			return false;
		}
		if (!state.isRunning()) {
			return false;
		}

		final int headIndex = train.getIndex(0, train.spacing, false);
		final ShuntPath reversed = new ShuntPath();
		final double progress = buildReversePrefix(path.rails, index -> path.startOf(index), headIndex, train.getRailProgress(), rails, reversed);
		if (progress < 0) {
			sendStatus(world, ShuntReason.DENIED_REVERSE_ONE_WAY);
			return false;
		}

		path = reversed;
		train.applyShuntPath(path.rails, path.distances, progress, path.size() - 1, !train.isReversed(), true, true);
		pendingJunction = null;
		deadEndDistance = -1;
		trackMissing = false;
		state = ShuntState.ACTIVE;
		train.setShuntState(ShuntState.ACTIVE.ordinal());
		walk(world, rails);
		syncDirty = true;
		sendClear(world, ShuntClearReason.REVERSED, -1);
		sendStatus(world, ShuntReason.REVERSED);
		return true;
	}

	public void tick(Level world, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		if (state == ShuntState.OFF) {
			return;
		}

		updateOwnerLease(world);
		if (train.hasRiders()) {
			idleTicks = 0;
		} else {
			idleTicks++;
		}

		switch (state) {
			case ACTIVE:
			case AWAIT:
			case HELD:
				tickRunning(world, rails);
				if (idleTicks >= ShuntConstants.IDLE_FREEZE_TICKS && train.getSpeed() <= ShuntConstants.EPSILON) {
					freeze(world);
				}
				break;
			case FROZEN:
				tickFrozen(world);
				break;
			default:
				break;
		}
	}

	private void tickRunning(Level world, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		if (lastRailVersion != ShuntManager.RAIL_VERSION) {
			lastRailVersion = ShuntManager.RAIL_VERSION;
			validatePath(world, rails);
		}
		validateCounter++;
		if (validateCounter >= ShuntConstants.VALIDATE_INTERVAL) {
			validateCounter = 0;
			validatePath(world, rails);
		}

		walk(world, rails);
		updateJunction(world);
		maybeCompact();

		if (train.getSpeed() <= ShuntConstants.EPSILON && train.getRailProgress() >= path.tailDistance() - 0.05 && state != ShuntState.HELD) {
			if (pendingJunction != null) {
				pendingJunction = null;
				sendClear(world, ShuntClearReason.INVALID, -1);
			}
			state = ShuntState.HELD;
			train.setShuntState(ShuntState.HELD.ordinal());
			train.shuntStop();
			syncDirty = true;
			sendStatus(world, trackMissing ? ShuntReason.HELD_TRACK_MISSING : ShuntReason.HELD_DEAD_END);
		}
		if (state == ShuntState.HELD) {
			train.shuntStop();
		}
	}

	private void tickFrozen(Level world) {
		train.shuntStop();

		if (train.hasRiders()) {
			frozenTicks = 0;
		} else {
			frozenTicks++;
		}

		frozenStatusCounter++;
		if (frozenStatusCounter >= ShuntConstants.FROZEN_STATUS_INTERVAL) {
			frozenStatusCounter = 0;
			final ServerPlayer owner = getOwnerPlayer(world);
			if (owner != null) {
				final int remainingSeconds = Math.max(0, (ShuntConstants.FROZEN_DESPAWN_TICKS - frozenTicks) / 20);
				PacketTrainDataGuiServer.sendShuntStatusS2C(owner, train.id, ShuntState.FROZEN.ordinal(), ShuntReason.FROZEN.ordinal(), remainingSeconds);
			}
		}

		if (frozenTicks >= ShuntConstants.FROZEN_DESPAWN_TICKS) {
			state = ShuntState.OFF;
			train.setShuntState(ShuntState.OFF.ordinal());
			train.requestShuntRemoval();
			sendStatus(world, ShuntReason.DESPAWNED);
			pendingJunction = null;
		}
	}

	private void walk(Level world, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		final int oldSize = path.size();
		final double oldTail = path.tailDistance();

		ShuntWalker.walk(rails, path, train.transportMode, train.getRailProgress(), requiredAhead(), new ShuntWalker.WalkSink() {
			@Override
			public void onJunction(ShuntJunction junction) {
				if (pendingJunction == null) {
					pendingJunction = junction;
				}
			}

			@Override
			public void onDeadEnd(double distance) {
				deadEndDistance = distance;
			}
		}, ignoreOneWay);

		if (path.tailDistance() > oldTail + ShuntConstants.EPSILON) {
			deadEndDistance = -1;
		}
		if (path.size() != oldSize) {
			train.applyShuntPath(path.rails, path.distances, train.getRailProgress(), path.size() - 1, train.isReversed(), true, false);
			if (state == ShuntState.HELD) {
				state = ShuntState.ACTIVE;
				train.setShuntState(ShuntState.ACTIVE.ordinal());
				trackMissing = false;
				sendStatus(world, ShuntReason.ENTERED);
			}
			syncDirty = true;
		}
	}

	private void updateJunction(Level world) {
		if (pendingJunction == null) {
			return;
		}

		final double distance = pendingJunction.distance - train.getRailProgress();
		if (state == ShuntState.AWAIT) {
			if (distance <= ShuntConstants.EPSILON) {
				confirmDefault(world);
			} else if (!requestDelivered) {
				deliverJunctionRequest(world);
			}
		} else if (state == ShuntState.ACTIVE) {
			if (distance <= ShuntConstants.EPSILON) {
				pendingJunction = null;
				sendClear(world, ShuntClearReason.INVALID, -1);
			} else if (pendingJunction.requestId < 0 && distance <= triggerDistance()) {
				requestJunction(world);
			}
		}
	}

	private void requestJunction(Level world) {
		requestId++;
		pendingJunction.requestId = requestId;
		requestDelivered = false;
		state = ShuntState.AWAIT;
		train.setShuntState(ShuntState.AWAIT.ordinal());
		syncDirty = true;
		deliverJunctionRequest(world);
	}

	private void deliverJunctionRequest(Level world) {
		final ServerPlayer owner = getOwnerPlayer(world);
		if (owner != null) {
			PacketTrainDataGuiServer.sendShuntJunctionS2C(owner, train.id, requestId, pendingJunction, (float) pendingJunction.distance);
			requestDelivered = true;
		}
	}

	private void confirmDefault(Level world) {
		final ShuntJunction junction = pendingJunction;
		pendingJunction = null;
		requestDelivered = false;
		state = ShuntState.ACTIVE;
		train.setShuntState(ShuntState.ACTIVE.ordinal());
		syncDirty = true;
		sendClear(world, ShuntClearReason.AUTO, junction.defaultIndex);
	}

	private double triggerDistance() {
		return Math.min(ShuntConstants.TRIGGER_MAX, Math.max(ShuntConstants.TRIGGER_MIN, train.getSpeed() * ShuntConstants.TRIGGER_TICKS + 12));
	}

	private void maybeCompact() {
		if (pendingJunction != null) {
			return;
		}
		final double tailDistance = train.getRailProgress() - train.trainCars * (double) train.spacing;
		final int tailIndex = train.getIndex(Math.max(0, tailDistance), true);
		if (tailIndex <= ShuntConstants.COMPACT_THRESHOLD) {
			return;
		}
		final int removeCount = tailIndex - ShuntConstants.MAX_RAILS_BEHIND;
		if (removeCount <= 0) {
			return;
		}
		final double removed = path.rebase(removeCount);
		if (removed <= 0) {
			return;
		}
		train.applyShuntPath(path.rails, path.distances, Math.max(0, train.getRailProgress() - removed), path.size() - 1, train.isReversed(), true, false);
		syncDirty = true;
	}

	private void validatePath(Level world, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		final int headIndex = train.getIndex(0, train.spacing, false);
		final double headDistance = train.getRailProgress();
		final double ahead = requiredAhead() + 16;

		for (int i = headIndex + 1; i < path.size(); i++) {
			if (path.startOf(i) - headDistance > ahead) {
				return;
			}
			final PathData pathData = path.rails.get(i);
			final Map<BlockPos, Rail> connections = rails.get(pathData.startingPos);
			final Rail live = connections == null ? null : connections.get(pathData.getEndingPos());
			// A rail of type NONE is the reverse of a one-way track. It stops existing as "missing" only when
			// the siding lets shunting ignore one-way directions; without the option it is a wall.
			if (live == null || !ignoreOneWay && live.railType == RailType.NONE) {
				path.truncateAfter(i);
				if (pendingJunction != null && pendingJunction.pathIndex >= i) {
					pendingJunction = null;
					sendClear(world, ShuntClearReason.INVALID, -1);
					if (state == ShuntState.AWAIT) {
						state = ShuntState.ACTIVE;
						train.setShuntState(ShuntState.ACTIVE.ordinal());
					}
				}
				trackMissing = true;
				deadEndDistance = -1;
				train.applyShuntPath(path.rails, path.distances, train.getRailProgress(), path.size() - 1, train.isReversed(), true, false);
				syncDirty = true;
				return;
			}
		}
	}

	private void freeze(Level world) {
		state = ShuntState.FROZEN;
		train.setShuntState(ShuntState.FROZEN.ordinal());
		train.shuntStop();
		// Nobody is driving the doors any more: let them close so the platform shutters follow instead of
		// staying open if this train is later returned to its siding.
		train.releaseShuntDoors();
		pendingJunction = null;
		frozenTicks = 0;
		frozenStatusCounter = 0;
		idleTicks = 0;
		syncDirty = true;
		sendClear(world, ShuntClearReason.FROZEN, -1);
		sendStatus(world, ShuntReason.FROZEN);
	}

	private double buildForwardPrefix(List<PathData> source, int headIndex, ShuntPath out) {
		final double needBehind = train.trainCars * (double) train.spacing + 4;
		int start = headIndex;
		while (start > 0 && train.getDistance(headIndex) - train.getDistance(start - 1) < needBehind) {
			start--;
		}
		for (int i = start; i <= headIndex; i++) {
			out.append(ShuntPath.entry(source.get(i)));
		}
		final double headLocal = Mth.clamp(train.getRailProgress() - train.getDistance(headIndex - 1), 0, source.get(headIndex).rail.getLength());
		final double progress = out.startOf(headIndex - start) + headLocal;
		// Never move the train itself: if the prefix is shorter than the train, the rear cars clamp at index 0.
		return Math.min(progress, out.tailDistance());
	}

	private double buildReversePrefix(List<PathData> source, IntToDoubleFunction startOf, int headIndex, double headDistance, Map<BlockPos, Map<BlockPos, Rail>> rails, ShuntPath out) {
		if (headIndex < 0 || headIndex >= source.size()) {
			return -1;
		}
		final PathData headData = source.get(headIndex);
		if (headData.rail == null) {
			return -1;
		}

		final double headLocal = Mth.clamp(headDistance - startOf.applyAsDouble(headIndex), 0, headData.rail.getLength());
		final double headToEnd = headData.rail.getLength() - headLocal;
		final Rail reversedHead = ShuntWalker.reverseRail(rails, headData, ignoreOneWay);
		if (reversedHead == null) {
			return -1;
		}

		final ShuntPath temp = new ShuntPath();
		temp.append(ShuntPath.entry(reversedHead, headData.getEndingPos(), headData.startingPos));

		final double need = headToEnd + train.trainCars * (double) train.spacing;
		int index = headIndex - 1;
		while (temp.tailDistance() < need && index >= 0) {
			final PathData previous = source.get(index);
			final Rail rail = ShuntWalker.reverseRail(rails, previous, ignoreOneWay);
			if (rail == null) {
				return -1;
			}
			temp.append(ShuntPath.entry(rail, previous.getEndingPos(), previous.startingPos));
			index--;
		}
		if (temp.tailDistance() < need) {
			return -1;
		}

		out.rails.addAll(temp.rails);
		out.distances.addAll(temp.distances);
		return need;
	}

	private double requiredAhead() {
		return Math.max(ShuntConstants.REQUIRED_AHEAD_MIN, train.getBrakingDistance(train.getSpeed(), 0) + ShuntConstants.REQUIRED_AHEAD_MARGIN);
	}

	private void updateOwnerLease(Level world) {
		if (ownerUuid == null) {
			ownerMissingTicks = 0;
			return;
		}

		final Player owner = world.getPlayerByUUID(ownerUuid);
		if (owner != null && train.isPlayerRiding(owner)) {
			ownerMissingTicks = 0;
			return;
		}

		ownerMissingTicks++;
		if (ownerMissingTicks >= ShuntConstants.OWNER_GRACE_TICKS) {
			// The driver walked off or disconnected. Drop the lock rather than keep naming somebody who cannot act
			// on it: the next driver may then take over, and the HUD stops reporting a present owner.
			final ServerPlayer previousOwner = owner instanceof ServerPlayer ? (ServerPlayer) owner : null;
			ownerUuid = null;
			train.setShuntOwner(null);
			syncDirty = true;
			if (previousOwner != null) {
				sendStatusTo(previousOwner, ShuntReason.OWNER_LEFT);
			}
		}
	}

	private boolean isOwner(ServerPlayer player) {
		return ownerUuid != null && ownerUuid.equals(player.getUUID());
	}

	private boolean canControl(ServerPlayer player) {
		return ownerUuid == null || ownerUuid.equals(player.getUUID()) || ownerMissingTicks > ShuntConstants.OWNER_GRACE_TICKS;
	}

	private ServerPlayer getOwnerPlayer(Level world) {
		if (ownerUuid == null) {
			return null;
		}
		final Player player = world.getPlayerByUUID(ownerUuid);
		return player instanceof ServerPlayer ? (ServerPlayer) player : null;
	}

	private void sendStatus(Level world, ShuntReason reason) {
		sendStatusTo(getOwnerPlayer(world), reason);
	}

	private void sendStatusTo(ServerPlayer player, ShuntReason reason) {
		if (player != null) {
			PacketTrainDataGuiServer.sendShuntStatusS2C(player, train.id, train.getShuntState(), reason.ordinal(), 0);
		}
	}

	private void sendClear(Level world, ShuntClearReason reason, int chosenIndex) {
		final ServerPlayer owner = getOwnerPlayer(world);
		if (owner != null) {
			PacketTrainDataGuiServer.sendShuntClearS2C(owner, train.id, requestId, reason.ordinal(), chosenIndex);
		}
	}
}
