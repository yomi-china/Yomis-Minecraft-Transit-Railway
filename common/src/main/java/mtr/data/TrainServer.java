package mtr.data;

import mtr.MtrDebug;
import mtr.TrigCache;
import mtr.block.*;
import mtr.mappings.Utilities;
import mtr.path.PathData;
import mtr.shunt.ShuntSession;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.msgpack.value.Value;

import java.util.*;
import java.util.function.Consumer;

public class TrainServer extends Train {

	private boolean canDeploy;
	private List<Map<UUID, Long>> trainPositions;
	private Map<Player, Set<TrainServer>> trainsInPlayerRange = new HashMap<>();
	private Map<Long, Map<BlockPos, TrainDelay>> trainDelays = new HashMap<>();
	private long routeId;
	private int manualCoolDown;
	private boolean forceDispatchSync;

	public ShuntSession shuntSession;

	private final List<Siding.TimeSegment> timeSegments;

	private static final int TRAIN_UPDATE_DISTANCE = 512;
	private static final int DEBUG_PERIODIC_TICKS = 200;
	private int debugPeriodicCounter;

	private static final int MAX_HOLD_DELAY_MILLIS = 120000;

	private static final double STALE_RIDER_DISTANCE_SQR = 64D * 64D;

	public TrainServer(long id, long sidingId, float railLength, String trainId, String baseTrainType, int trainCars, List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2, float accelerationConstant, List<Siding.TimeSegment> timeSegments, boolean isManual, int maxManualSpeed, int manualToAutomaticTime) {
		this(id, sidingId, railLength, trainId, baseTrainType, trainCars, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, accelerationConstant, timeSegments, isManual, maxManualSpeed, manualToAutomaticTime);
	}

	public TrainServer(long id, long sidingId, float railLength, String trainId, String baseTrainType, int trainCars, List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2, float accelerationConstant, float decelerationConstant, List<Siding.TimeSegment> timeSegments, boolean isManual, int maxManualSpeed, int manualToAutomaticTime) {
		super(id, sidingId, railLength, trainId, baseTrainType, trainCars, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, decelerationConstant, isManual, maxManualSpeed, manualToAutomaticTime);
		this.timeSegments = timeSegments;
	}

	public TrainServer(
			long sidingId, float railLength, List<Siding.TimeSegment> timeSegments,
			List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2,
			float accelerationConstant, boolean isManual, int maxManualSpeed, int manualToAutomaticTime,
			Map<String, Value> map
	) {
		this(sidingId, railLength, timeSegments, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, accelerationConstant, isManual, maxManualSpeed, manualToAutomaticTime, map);
	}

	public TrainServer(
			long sidingId, float railLength, List<Siding.TimeSegment> timeSegments,
			List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2,
			float accelerationConstant, float decelerationConstant, boolean isManual, int maxManualSpeed, int manualToAutomaticTime,
			Map<String, Value> map
	) {
		super(sidingId, railLength, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, decelerationConstant, isManual, maxManualSpeed, manualToAutomaticTime, map);
		this.timeSegments = timeSegments;
	}

	@Deprecated
	public TrainServer(
			long sidingId, float railLength, List<Siding.TimeSegment> timeSegments,
			List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2,
			float accelerationConstant, boolean isManual, int maxManualSpeed, int manualToAutomaticTime,
			CompoundTag compoundTag
	) {
		this(sidingId, railLength, timeSegments, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, accelerationConstant, isManual, maxManualSpeed, manualToAutomaticTime, compoundTag);
	}

	@Deprecated
	public TrainServer(
			long sidingId, float railLength, List<Siding.TimeSegment> timeSegments,
			List<PathData> path, List<Double> distances, int repeatIndex1, int repeatIndex2,
			float accelerationConstant, float decelerationConstant, boolean isManual, int maxManualSpeed, int manualToAutomaticTime,
			CompoundTag compoundTag
	) {
		super(sidingId, railLength, path, distances, repeatIndex1, repeatIndex2, accelerationConstant, decelerationConstant, isManual, maxManualSpeed, manualToAutomaticTime, compoundTag);
		this.timeSegments = timeSegments;
	}

	@Override
	protected void startUp(Level world, int trainCars, int trainSpacing, boolean isOppositeRail) {
		isManualBrakingToReversal = false;
		reversalTargetIndex = -1;
		canDeploy = false;
		isOnRoute = true;
		elapsedDwellTicks = 0;
		speed = Train.ACCELERATION_DEFAULT;
		if (isOppositeRail) {
			railProgress += trainCars * trainSpacing;
			reversed = !reversed;
		}
		final int oldStop = nextStoppingIndex;
		nextStoppingIndex = getNextStoppingIndex();
		super.startUp(world, trainCars, trainSpacing, isOppositeRail);
		if (!world.isClientSide() && !isCurrentlyManual) {
			MtrDebug.debugMessage(world, ridingEntities,
					Component.translatable("gui.mtr.debug_departed").withStyle(ChatFormatting.GREEN)
							.append(Component.literal(String.format(" §fdepartIdx=%d → targetIdx=%d §7(rp=%.1f)",
									oldStop, nextStoppingIndex, railProgress)))
			);
		}
	}

	@Override
	protected boolean openDoors() {
		if (nextStoppingIndex < path.size() && path.get(nextStoppingIndex).stopWithoutOpeningDoors) {
			return false;
		}
		if (dispatchState.isDoorClosePending()) {
			return false;
		}
		if (isDoorHoldOpen()) {
			return true;
		}
		if (isCurrentlyManual) {
			return doorTarget;
		} else {
			if (transportMode.continuousMovement) {
				final int index = getIndex(railProgress, false);
				if (path.get(index).dwellTime > 0 && index > 0) {
					final double doorValue1 = (railProgress - distances.get(index - 1)) * 0.5;
					final double doorValue2 = (distances.get(index) - railProgress) * 0.5;
					return doorValue1 > 0 && (doorValue2 > doorValue1 || doorValue2 > 1);
				} else {
					return false;
				}
			} else {
				final int dwellTicks = path.get(nextStoppingIndex).dwellTime * 10;
				final float maxDoorMoveTime = Math.min(DOOR_MOVE_TIME, dwellTicks / 2 - DOOR_DELAY);
				return elapsedDwellTicks >= DOOR_DELAY && elapsedDwellTicks < dwellTicks - DOOR_DELAY - maxDoorMoveTime;
			}
		}
	}

	@Override
	protected void simulateCar(
			Level world, int ridingCar, float ticksElapsed,
			double carX, double carY, double carZ, float carYaw, float carPitch,
			double prevCarX, double prevCarY, double prevCarZ, float prevCarYaw, float prevCarPitch,
			boolean doorLeftOpen, boolean doorRightOpen, double realSpacing
	) {
		VehicleRidingServer.mountRider(world, ridingEntities, id, routeId, carX, carY, carZ, realSpacing, width, carYaw, carPitch, doorLeftOpen || doorRightOpen, true, ridingCar, PACKET_UPDATE_TRAIN_PASSENGERS, player -> doorLeftOpen || doorRightOpen || (isManualAllowed && Train.isHoldingKey(player)) || Train.isHoldingOnboardTool(player), player -> {
			if (isHoldingKey(player)) {
				manualCoolDown = 0;
			}
		});
	}

	@Override
	protected boolean handlePositions(Level world, Vec3[] positions, float ticksElapsed) {
		removeStaleRiders(world, positions);

		final AABB trainAABB = new AABB(positions[0], positions[positions.length - 1]).inflate(TRAIN_UPDATE_DISTANCE);
		final boolean[] playerNearby = {false};
		world.players().forEach(player -> {
			if (isPlayerRiding(player) || trainAABB.contains(player.position())) {
				if (!trainsInPlayerRange.containsKey(player)) {
					trainsInPlayerRange.put(player, new HashSet<>());
				}
				trainsInPlayerRange.get(player).add(this);
				playerNearby[0] = true;
			}
		});

		final BlockPos frontPos = RailwayData.newBlockPos(positions[reversed ? positions.length - 1 : 0]);
		if (RailwayData.chunkLoaded(world, frontPos)) {
			checkBlock(frontPos, checkPos -> {
				if (RailwayData.chunkLoaded(world, checkPos)) {
					final BlockState state = world.getBlockState(checkPos);
					final Block block = state.getBlock();

					if (block instanceof BlockTrainRedstoneSensor && BlockTrainSensorBase.matchesFilter(world, checkPos, routeId, speed)) {
						((BlockTrainRedstoneSensor) block).power(world, state, checkPos);
					}

					if ((block instanceof BlockTrainCargoLoader || block instanceof BlockTrainCargoUnloader) && BlockTrainSensorBase.matchesFilter(world, checkPos, routeId, speed)) {
						for (final Direction direction : Direction.values()) {
							final Container nearbyInventory = HopperBlockEntity.getContainerAt(world, checkPos.relative(direction));
							if (nearbyInventory != null) {
								if (block instanceof BlockTrainCargoLoader) {
									transferItems(nearbyInventory, inventory);
								} else {
									transferItems(inventory, nearbyInventory);
								}
							}
						}
					}
				}
			});
		}

		if (!ridingEntities.isEmpty() && RailwayData.chunkLoaded(world, frontPos)) {
			checkBlock(frontPos, checkPos -> {
				if (RailwayData.chunkLoaded(world, checkPos) && world.getBlockState(checkPos).getBlock() instanceof BlockTrainAnnouncer) {
					final BlockEntity entity = world.getBlockEntity(checkPos);
					if (entity instanceof BlockTrainAnnouncer.TileEntityTrainAnnouncer && ((BlockTrainAnnouncer.TileEntityTrainAnnouncer) entity).matchesFilter(routeId, speed)) {
						ridingEntities.forEach(uuid -> ((BlockTrainAnnouncer.TileEntityTrainAnnouncer) entity).announce(world.getPlayerByUUID(uuid)));
					}
				}
			});
		}

		return playerNearby[0];
	}

	private void removeStaleRiders(Level world, Vec3[] positions) {
		if (ridingEntities.isEmpty()) {
			return;
		}

		final Set<UUID> staleRiders = new HashSet<>();
		ridingEntities.forEach(uuid -> {
			final Player player = world.getPlayerByUUID(uuid);

			if (player == null) {
				staleRiders.add(uuid);
				return;
			}

			final Vec3 playerPosition = player.position();
			for (final Vec3 carPosition : positions) {
				if (carPosition != null && carPosition.distanceToSqr(playerPosition) <= STALE_RIDER_DISTANCE_SQR) {
					return;
				}
			}

			staleRiders.add(uuid);
		});

		ridingEntities.removeAll(staleRiders);
	}

	@Override
	protected boolean canDeploy(Depot depot) {
		if (path.size() > 1 && depot != null) {
			depot.requestDeploy(sidingId, this);
		}
		return canDeploy;
	}

	@Override
	protected boolean isRailBlocked(int checkIndex) {
		if (!transportMode.continuousMovement && trainPositions != null && checkIndex < path.size()) {
			final PathData pathData = path.get(checkIndex);
			final UUID railProduct = pathData.getRailProduct();
			for (final Map<UUID, Long> trainPositionsMap : trainPositions) {
				if (trainPositionsMap.containsKey(railProduct) && trainPositionsMap.get(railProduct) != id) {
					if (routeId != 0) {
						if (!trainDelays.containsKey(routeId)) {
							trainDelays.put(routeId, new HashMap<>());
						}
						if (!trainDelays.get(routeId).containsKey(pathData.startingPos)) {
							trainDelays.get(routeId).put(pathData.startingPos, new TrainDelay());
						}
						trainDelays.get(routeId).get(pathData.startingPos).delaying();
					}
					return true;
				}
			}
		}
		return false;
	}

	@Override
	protected boolean skipScanBlocks(Level world, double trainX, double trainY, double trainZ) {
		// A shunting train's doors follow its driver instead of a scheduled close tick, so the scan has to
		// keep running while they are open even after the driver has walked away or logged off. Otherwise the
		// platform shutters it opened would never be told to close.
		return !(isShunting() && (doorTarget || doorValue > 0)) && world.getNearestPlayer(trainX, trainY, trainZ, MAX_CHECK_DISTANCE, entity -> true) == null;
	}

	@Override
	protected boolean openDoors(Level world, Block block, BlockPos checkPos, int dwellTicks) {
		if (block instanceof BlockPSDAPGDoorBase) {
			for (int i = -1; i <= 1; i++) {
				final BlockPos doorPos = checkPos.above(i);
				final BlockState state = world.getBlockState(doorPos);
				final Block doorBlock = state.getBlock();
				final BlockEntity entity = world.getBlockEntity(doorPos);

				if (doorBlock instanceof BlockPSDAPGDoorBase && entity instanceof BlockPSDAPGDoorBase.TileEntityPSDAPGDoorBase && IBlock.getStatePropertySafe(state, BlockPSDAPGDoorBase.UNLOCKED)) {
					final int doorStateValue = (int) Mth.clamp(doorValue * DOOR_MOVE_TIME, 0, BlockPSDAPGDoorBase.MAX_OPEN_VALUE);
					((BlockPSDAPGDoorBase.TileEntityPSDAPGDoorBase) entity).setOpen(doorStateValue);

					if (doorStateValue > 0 && !isShunting() && !world.getBlockTicks().hasScheduledTick(doorPos, doorBlock)) {
						/* This schedules the block tick to the door (Ensures the door will be closed when the train passes by) */
						Utilities.scheduleBlockTick(world, doorPos, doorBlock, dwellTicks);
					}
					// A shunting train has no platform dwell, so its close tick would be scheduled with a zero
					// delay and shut the shutter on the same tick every time. Its doors are the driver's
					// toggle instead, and setOpen above already follows that value every tick.
				}
			}
		}

		return false;
	}

	@Override
	protected double asin(double value) {
		return TrigCache.asin(value);
	}

	public long getRouteId() {
		return routeId;
	}

	public void setRouteId(long routeId) {
		this.routeId = routeId;
	}

	public long getNextStopId() {
		if (path == null || nextStoppingIndex < 0 || nextStoppingIndex >= path.size()) {
			return 0;
		}
		final PathData pathData = path.get(nextStoppingIndex);
		return pathData == null ? 0 : pathData.savedRailBaseId;
	}

	public boolean isNextStopPlatform(DataCache dataCache) {
		final long id = getNextStopId();
		return id != 0 && dataCache != null && dataCache.platformIdMap.containsKey(id);
	}

	public boolean simulateTrain(Level world, float ticksElapsed, Depot depot, DataCache dataCache, List<Map<UUID, Long>> trainPositions, Map<Player, Set<TrainServer>> trainsInPlayerRange, Map<Long, List<ScheduleEntry>> schedulesForPlatform, Map<Long, Map<BlockPos, TrainDelay>> trainDelays) {
		this.trainPositions = trainPositions;
		this.trainsInPlayerRange = trainsInPlayerRange;
		this.trainDelays = trainDelays;
		final int oldStoppingIndex = nextStoppingIndex;
		final int oldPassengerCount = ridingEntities.size();
		final boolean oldIsCurrentlyManual = isCurrentlyManual;
		final boolean oldStopped = speed == 0;
		final boolean oldDoorOpen = doorTarget;
		final long oldDispatchRevision = dispatchState.getRevision();
		final boolean dispatchControlling = dispatchState.getPhase() != TrainDispatchState.Phase.NONE;
		final boolean forceSync = forceDispatchSync;
		forceDispatchSync = false;

		simulateTrain(world, ticksElapsed, depot);

		if (isShunting()) {
			// Shunting trains keep a private path; route schedules and the manual timeout must not touch it.
			return oldPassengerCount > ridingEntities.size() || oldStoppingIndex != nextStoppingIndex || oldIsCurrentlyManual != isCurrentlyManual || oldStopped && speed != 0 || oldDoorOpen != doorTarget
					|| forceSync || oldDispatchRevision != dispatchState.getRevision();
		}

		final int nextDepartureTicks = isOnRoute ? 0 : depot.getNextDepartureMillis();
		final long currentMillis = System.currentTimeMillis() - (long) (elapsedDwellTicks * Depot.MILLIS_PER_TICK) + (long) Math.max(0, nextDepartureTicks);
		final long delayMillis = Math.min(MAX_HOLD_DELAY_MILLIS, (long) (heldTicks * Depot.MILLIS_PER_TICK));

		double currentTime = -1;
		int startingIndex = 0;
		for (final Siding.TimeSegment timeSegment : timeSegments) {
			if (RailwayData.isBetween(railProgress, timeSegment.startRailProgress, timeSegment.endRailProgress)) {
				currentTime = timeSegment.getTime(railProgress);
				break;
			}
			startingIndex++;
		}

		if (currentTime >= 0) {
			float offsetTime = 0;
			float offsetTimeTemp = 0;
			boolean secondRound = false;
			Runnable addSchedule = null;
			routeId = 0;
			for (int i = startingIndex; i < timeSegments.size() + (isRepeat() ? timeSegments.size() : 0); i++) {
				final Siding.TimeSegment timeSegment = timeSegments.get(i % timeSegments.size());

				if (timeSegment.savedRailBaseId != 0) {
					if (timeSegment.routeId == 0) {
						RailwayData.useRoutesAndStationsFromIndex(path.get(getIndex(timeSegment.endRailProgress, true)).stopIndex - 1, depot.routeIds, dataCache, (currentStationIndex, thisRoute, nextRoute, thisStation, nextStation, lastStation) -> {
							timeSegment.routeId = thisRoute == null ? 0 : thisRoute.id;
							timeSegment.currentStationIndex = currentStationIndex;
						});
					}

					final long platformId = timeSegment.savedRailBaseId;
					if (!schedulesForPlatform.containsKey(platformId)) {
						schedulesForPlatform.put(platformId, new ArrayList<>());
					}

					if (secondRound) {
						offsetTime = offsetTimeTemp - timeSegment.endTime;
						secondRound = false;
					} else if (addSchedule != null) {
						addSchedule.run();
					}

					if (isOnRoute || nextDepartureTicks >= 0) {
						// The entry of the stop this train is standing at describes where it already is, so the
						// measured wait is only added to the platforms that are still ahead of it.
						final long holdDelayMillis = timeSegment.endRailProgress == railProgress ? 0 : delayMillis;
						final long arrivalMillis = currentMillis + holdDelayMillis + (long) ((timeSegment.endTime + offsetTime - currentTime) * Depot.MILLIS_PER_TICK);
						addSchedule = () -> schedulesForPlatform.get(platformId).add(new ScheduleEntry(arrivalMillis, trainCars, timeSegment.routeId, timeSegment.currentStationIndex));
						if (!isRepeat()) {
							addSchedule.run();
							addSchedule = null;
						}
					}

					offsetTimeTemp = timeSegment.endTime;
				}

				if (routeId == 0) {
					routeId = timeSegment.routeId;
				}

				if (i == timeSegments.size() - 1) {
					secondRound = true;
				}
			}
		}

		debugPeriodicCounter++;
		if (debugPeriodicCounter >= DEBUG_PERIODIC_TICKS) {
			debugPeriodicCounter = 0;
			if (!isCurrentlyManual && !world.isClientSide()) {
				final int headIndex = getIndex(0, spacing, false);
				final int tailIndex = getIndex(trainCars, spacing, true);
				final float railSpeed = getRailSpeed(headIndex);
				MtrDebug.debugMessage(world, ridingEntities,
						Component.translatable("gui.mtr.debug_periodic").withStyle(ChatFormatting.AQUA)
								.append(Component.literal(String.format(
										" §f%s §7cars=%d headIdx=%d tailIdx=%d speed=%.3f railSpeed=%.3f progress=%.1f nextStop=%d nextPlat=%d routeId=%d",
										baseTrainType, trainCars, headIndex, tailIndex, speed, railSpeed, railProgress, nextStoppingIndex, nextPlatformIndex, routeId
								)))
				);
			}
		}

		if (!dispatchControlling) {
			if (isManualAllowed) {
				if (isOnRoute) {
					if (manualCoolDown >= manualToAutomaticTime * 10) {
						if (isCurrentlyManual && !isManualBrakingToReversal) {
							if (nextStoppingIndex < path.size() && railProgress > distances.get(nextStoppingIndex) && !path.get(nextStoppingIndex).isOppositeRail(path.get(Math.min(nextStoppingIndex + 1, path.size() - 1)))) {
								int newIndex = -1;
								for (int i = nextStoppingIndex + 1; i < path.size(); i++) {
									if (distances.get(i) > railProgress && (path.get(i).dwellTime > 0 || i == path.size() - 1 || (i < path.size() - 1 && path.get(i).isOppositeRail(path.get(i + 1))))) {
										newIndex = i;
										break;
									}
								}
								if (newIndex >= 0) {
									nextStoppingIndex = newIndex;
									elapsedDwellTicks = 0;
									doorTarget = false;
								}
							} else {
								final int dwellTicks = nextStoppingIndex >= path.size() ? 0 : path.get(nextStoppingIndex).dwellTime * 10;
								elapsedDwellTicks = doorTarget ? dwellTicks / 2F : dwellTicks;
							}
						}
						if (!isManualBrakingToReversal) {
							isCurrentlyManual = false;
						}
					} else {
						manualCoolDown++;
						isCurrentlyManual = true;
					}
				} else {
					manualCoolDown = 0;
					isCurrentlyManual = true;
				}
			} else {
				isCurrentlyManual = false;
			}
		}

		return oldPassengerCount > ridingEntities.size() || oldStoppingIndex != nextStoppingIndex || oldIsCurrentlyManual != isCurrentlyManual || oldStopped && speed != 0 || oldDoorOpen != doorTarget
				|| forceSync || oldDispatchRevision != dispatchState.getRevision();
	}

	public boolean isDispatchControlling() {
		return dispatchState.getPhase() != TrainDispatchState.Phase.NONE;
	}

	public boolean isDispatchLocked() {
		return dispatchState.getPhase() != TrainDispatchState.Phase.NONE || dispatchState.isHold();
	}

	/**
	 * Enters the emergency state. Idempotent; returns false when the train was already under emergency.
	 * The next scheduled stop is deliberately not used as a hard stopping point: the 150% braking rate
	 * may make the train overshoot it, and {@link #simulateDispatch} then skips the missed stop.
	 */
	public boolean applyEmergencyStop(String by) {
		if (dispatchState.getPhase() != TrainDispatchState.Phase.NONE) {
			return false;
		}

		final boolean atStop = isAtScheduledStop();
		dispatchState.setPhase(speed > DISPATCH_STOP_EPSILON ? TrainDispatchState.Phase.BRAKING : TrainDispatchState.Phase.HOLDING);
		dispatchState.setEmergencyDoorOpen(atStop && doorTarget);
		dispatchState.setDoorClosePending(false);
		dispatchState.setPathLimit(computeDispatchPathLimit());
		dispatchState.setEntryNextStopIndex(nextStoppingIndex >= 0 && nextStoppingIndex < path.size() && nextStoppingIndex < distances.size() ? nextStoppingIndex : -1);
		dispatchState.bumpRevision(by, System.currentTimeMillis());
		requestDispatchSync();
		return true;
	}

	/**
	 * Clears the emergency state. A dispatcher hold survives, and with it the door mode captured when
	 * the emergency was entered. Without a hold, an open door keeps the train at the platform until
	 * the door has actually reached zero.
	 */
	public boolean applyResume(String by) {
		if (dispatchState.getPhase() == TrainDispatchState.Phase.NONE) {
			return false;
		}

		final boolean doorsOpen = doorTarget || doorValue > DISPATCH_STOP_EPSILON;
		final boolean holdRemains = dispatchState.isHold();
		if (holdRemains) {
			dispatchState.setHoldDoorOpen(dispatchState.isEmergencyDoorOpen());
			dispatchState.setDoorClosePending(false);
		} else {
			dispatchState.setDoorClosePending(doorsOpen && speed <= DISPATCH_STOP_EPSILON);
		}

		dispatchState.setPhase(TrainDispatchState.Phase.NONE);
		dispatchState.setEmergencyDoorOpen(false);
		dispatchState.setPathLimit(Double.MAX_VALUE);
		dispatchState.setEntryNextStopIndex(-1);

		if (speed <= DISPATCH_STOP_EPSILON) {
			speed = 0;
			elapsedDwellTicks = getTotalDwellTicks() + getAdcTimeTicks() + 1;
			doorTarget = false;
		}
		manualNotch = N;

		dispatchState.bumpRevision(by, System.currentTimeMillis());
		requestDispatchSync();
		return true;
	}

	public boolean applyHold(String by) {
		if (dispatchState.isHold()) {
			return false;
		}
		dispatchState.setHold(true);
		dispatchState.setHoldDoorOpen(isAtScheduledStop() && doorTarget);
		dispatchState.bumpRevision(by, System.currentTimeMillis());
		requestDispatchSync();
		return true;
	}

	public boolean applyReleaseHold(String by) {
		if (!dispatchState.isHold()) {
			return false;
		}

		final boolean emergency = dispatchState.getPhase() != TrainDispatchState.Phase.NONE;
		final boolean doorsOpen = doorTarget || doorValue > DISPATCH_STOP_EPSILON;
		dispatchState.setHold(false);
		dispatchState.setHoldDoorOpen(false);

		if (!emergency && speed <= DISPATCH_STOP_EPSILON) {
			doorTarget = false;
			elapsedDwellTicks = getTotalDwellTicks() + getAdcTimeTicks() + 1;
			dispatchState.setDoorClosePending(doorsOpen);
			manualNotch = N;
		}

		dispatchState.bumpRevision(by, System.currentTimeMillis());
		requestDispatchSync();
		return true;
	}

	public void notifyRiders(Level world, String translationKey, String by) {
		if (world == null || ridingEntities.isEmpty()) {
			return;
		}
		for (final UUID uuid : ridingEntities) {
			final Player player = world.getPlayerByUUID(uuid);
			if (player != null) {
				player.displayClientMessage(Component.translatable(translationKey, by), false);
			}
		}
	}

	private void requestDispatchSync() {
		forceDispatchSync = true;
	}

	private double computeDispatchPathLimit() {
		if (distances == null || distances.isEmpty()) {
			return railProgress;
		}
		return Math.max(railProgress, distances.get(distances.size() - 1));
	}

	public void writeTrainPositions(List<Map<UUID, Long>> trainPositions, SignalBlocks signalBlocks) {
		if (!path.isEmpty()) {
			final int headIndex = getIndex(0, spacing, true);
			final int tailIndex = getIndex(trainCars, spacing, false);
			for (int i = tailIndex; i <= headIndex; i++) {
				final PathData pathData = path.get(i);
				if (i > 0 && pathData.savedRailBaseId != sidingId && pathData.rail.railType.hasSignal) {
					signalBlocks.occupy(pathData.getRailProduct(), trainPositions, id);
				}
			}
		}
	}

	public void deployTrain() {
		canDeploy = true;
	}

	private int getNextStoppingIndex() {
		final int headIndex = getIndex(0, 0, false);
		for (int i = headIndex; i < path.size(); i++) {
			if (path.get(i).dwellTime > 0) {
				return i;
			}
		}
		return path.size() - 1;
	}

	private void checkBlock(BlockPos pos, Consumer<BlockPos> callback) {
		final int checkRadius = (int) Math.floor(speed);
		for (int x = -checkRadius; x <= checkRadius; x++) {
			for (int z = -checkRadius; z <= checkRadius; z++) {
				for (int y = 0; y <= 3; y++) {
					callback.accept(pos.offset(x, -y, z));
				}
			}
		}
	}

	private static void transferItems(Container inventoryFrom, Container inventoryTo) {
		for (int i = 0; i < inventoryFrom.getContainerSize(); i++) {
			if (!inventoryFrom.getItem(i).isEmpty()) {
				final ItemStack insertItem = new ItemStack(inventoryFrom.getItem(i).getItem(), 1);
				insertItem.setTag(inventoryFrom.getItem(i).getOrCreateTag());

				final ItemStack remainingStack = HopperBlockEntity.addItem(null, inventoryTo, insertItem, null);
				if (remainingStack.isEmpty()) {
					inventoryFrom.removeItem(i, 1);
					return;
				}
			}
		}
	}
}
