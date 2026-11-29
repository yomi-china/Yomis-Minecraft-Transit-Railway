package mtr.data;

import mtr.MTRClient;
import mtr.client.AnteCompat;
import mtr.client.ClientData;
import mtr.client.Config;
import mtr.client.ScrollingText;
import mtr.client.TrainClientRegistry;
import mtr.client.TrainProperties;
import mtr.render.RenderDrivingOverlay;
import mtr.render.TrainRendererBase;
import mtr.sound.TrainSoundBase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class TrainClient extends Train implements IGui {

	public boolean isRemoved = false;
	private boolean justMounted;
	private float oldSpeed;
	private double oldRailProgress;
	private float oldDoorValue;
	private boolean doorOpening;
	private boolean isSitting;
	private boolean previousShifting;

	private int currentStationIndex;
	private Route thisRoute;
	private Route nextRoute;
	private Station thisStation;
	private Station nextStation;
	private Station lastStation;

	private SpeedCallback speedCallback;
	private AnnouncementCallback announcementCallback;
	private AnnouncementCallback lightRailAnnouncementCallback;
	private Depot depot;
	private List<Long> routeIds = new ArrayList<>();

	public final TrainRendererBase trainRenderer;
	public final TrainSoundBase trainSound;
	public final TrainProperties trainProperties;
	public final VehicleRidingClient vehicleRidingClient = new VehicleRidingClient(ridingEntities, PACKET_UPDATE_TRAIN_PASSENGER_POSITION);
	public final List<ScrollingText> scrollingTexts = new ArrayList<>();

	private final Set<Runnable> trainTranslucentRenders = new HashSet<>();
	private final List<ConnectionCache> connectionCaches = new ArrayList<>();
	private final List<TranslucentCarRender> translucentCarRenders = new ArrayList<>();
	private long[] doorScanTicks = new long[0];
	private boolean[] doorScanLeft = new boolean[0];
	private boolean[] doorScanRight = new boolean[0];

	private int scoringTargetStopIndex = -1;
	private double scoringPeakSpeed;
	private int scoringPeakSpeedTick;
	private boolean scoringStopped;
	private int scoringStopTick;
	private int scoringBrakeNotchMin;

	private static final float CONNECTION_HEIGHT = 2.25F;
	private static final float CONNECTION_Z_OFFSET = 0.5F;
	private static final float CONNECTION_X_OFFSET = 0.25F;

	public TrainClient(FriendlyByteBuf packet) {
		super(packet);
		trainProperties = TrainClientRegistry.getTrainProperties(trainId);
		trainRenderer = trainProperties.renderer.createTrainInstance(this);
		trainSound = trainProperties.sound.createTrainInstance(this);
	}

	@Override
	protected void simulateCar(
			Level world, int ridingCar, float ticksElapsed,
			double carX, double carY, double carZ, float carYaw, float carPitch,
			double prevCarX, double prevCarY, double prevCarZ, float prevCarYaw, float prevCarPitch,
			boolean doorLeftOpen, boolean doorRightOpen, double realSpacing
	) {
		final LocalPlayer clientPlayer = Minecraft.getInstance().player;
		if (clientPlayer == null) {
			return;
		}

		final BlockPos soundPos = RailwayData.newBlockPos(carX, carY, carZ);
		trainSound.playAllCars(world, soundPos, ridingCar);
		if (doorLeftOpen || doorRightOpen) {
			trainSound.playAllCarsDoorOpening(world, soundPos, ridingCar);
		}

		final Vec3 offset = vehicleRidingClient.renderPlayerAndGetOffset();
		final double newX = carX - offset.x;
		final double newY = carY - offset.y;
		final double newZ = carZ - offset.z;

		doorOpening = doorValue > oldDoorValue;

		final double renderRadius = Math.max(spacing, width) / 2D + 1;
		final boolean forceVisible = isPlayerRiding(clientPlayer) || Minecraft.getInstance().gameRenderer.getMainCamera().isDetached();
		TrainRendererBase.beginCar(getViewOffset(), newX, newY, newZ, renderRadius, forceVisible);
		trainRenderer.renderCar(ridingCar, newX, newY, newZ, carYaw, carPitch, doorLeftOpen, doorRightOpen);

		if (trainRenderer.hasTranslucentParts()) {
			final TranslucentCarRender translucentCarRender = getTranslucentCarRender(ridingCar);
			translucentCarRender.set(ridingCar, newX, newY, newZ, carYaw, carPitch, doorLeftOpen, doorRightOpen, renderRadius, forceVisible);
			trainTranslucentRenders.add(translucentCarRender);
		}

		if (ridingCar > 0) {
			final ConnectionCache connectionCache = getConnectionCache(ridingCar);
			connectionCache.update(world, prevCarX, prevCarY, prevCarZ, prevCarYaw, prevCarPitch, newX, newY, newZ, carYaw, carPitch, offset);

			for (int i = 0; i < 2; i++) {
				final Vec3[] points = connectionCache.points[i];
				TrainRendererBase.beginCar(getViewOffset(), points[0].x, points[0].y, points[0].z, renderRadius, forceVisible);
				if (i == 0) {
					trainRenderer.renderConnection(points[1], points[2], points[3], points[4], points[5], points[6], points[7], points[8], points[0].x, points[0].y, points[0].z, connectionCache.connectYaw, connectionCache.connectPitch);
				} else {
					trainRenderer.renderBarrier(points[1], points[2], points[3], points[4], points[5], points[6], points[7], points[8], points[0].x, points[0].y, points[0].z, connectionCache.connectYaw, connectionCache.connectPitch);
				}
			}
		}
	}

	@Override
	protected boolean handlePositions(Level world, Vec3[] positions, float ticksElapsed) {
		final Minecraft client = Minecraft.getInstance();
		final LocalPlayer clientPlayer = client.player;
		if (clientPlayer == null) {
			return false;
		}

		vehicleRidingClient.begin();

		if (ticksElapsed > 0) {
			if (isPlayerRiding(clientPlayer)) {
				final int headIndex = getIndex(0, spacing, false);
				final int stopIndex = path.get(headIndex).stopIndex - 1;

				if (speedCallback != null) {
					speedCallback.speedCallback(speed * 20, stopIndex, routeIds);
				}

				if (announcementCallback != null) {
					final double targetProgress = distances.get(getPreviousStoppingIndex(headIndex)) + (trainCars + 1) * spacing;
					if (oldRailProgress < targetProgress && railProgress >= targetProgress) {
						announcementCallback.announcementCallback(stopIndex, routeIds);
					}
				}

				if (lightRailAnnouncementCallback != null && (justOpening() || justMounted)) {
					lightRailAnnouncementCallback.announcementCallback(stopIndex, routeIds);
				}
			}

			final TrainProperties trainProperties = TrainClientRegistry.getTrainProperties(trainId);
			vehicleRidingClient.movePlayer(uuid -> {
				if (uuid.equals(clientPlayer.getUUID()) && !isRiderOwner(clientPlayer)) {
					// Another train still lists this player and owns them. Both trains would otherwise write the
					// player's position every frame; the loser appears frozen next to the winner while its own
					// driving continues, which is the reported "train stuck in place" picture.
					return;
				}

				final CalculateCarCallback calculateCarCallback = (x, y, z, yaw, pitch, realSpacingRender, doorLeftOpenRender, doorRightOpenRender) -> vehicleRidingClient.setOffsets(uuid, x, y, z, yaw, pitch, transportMode.maxLength == 1 ? spacing : realSpacingRender, width, doorLeftOpenRender, doorRightOpenRender, transportMode.hasPitchAscending, transportMode.hasPitchDescending, trainProperties.riderOffset, trainProperties.riderOffsetDismounting, speed > 0, doorValue == 0, () -> {
					final boolean isShifting = clientPlayer.isShiftKeyDown();
					if (Config.shiftToToggleSitting() && !MTRClient.isVivecraft()) {
						if (isShifting && !previousShifting) {
							isSitting = !isSitting;
						}
						clientPlayer.setPose(isSitting && !client.gameRenderer.getMainCamera().isDetached() ? Pose.CROUCHING : Pose.STANDING);
					}
					previousShifting = isShifting;
				});

				final int currentRidingCar = Mth.clamp((int) Math.floor(vehicleRidingClient.getPercentageZ(uuid)), 0, positions.length - 2);
				calculateCar(world, positions, currentRidingCar, 0, (x, y, z, yaw, pitch, realSpacingRender, doorLeftOpenRender, doorRightOpenRender) -> {
					vehicleRidingClient.moveSelf(id, uuid, realSpacingRender, width, yaw, currentRidingCar, trainCars, doorLeftOpenRender, doorRightOpenRender, !trainProperties.hasGangwayConnection, ticksElapsed);

					final int newRidingCar = Mth.clamp((int) Math.floor(vehicleRidingClient.getPercentageZ(uuid)), 0, positions.length - 2);
					if (currentRidingCar == newRidingCar) {
						calculateCarCallback.calculateCarCallback(x, y, z, yaw, pitch, realSpacingRender, doorLeftOpenRender, doorRightOpenRender);
					} else {
						calculateCar(world, positions, newRidingCar, 0, calculateCarCallback);
					}
				});
			});
		}

		vehicleRidingClient.end();
		justMounted = false;

		final Entity camera = client.cameraEntity;
		final Vec3 cameraPos = camera == null ? Vec3.ZERO : camera.position();
		Vec3 nearestPoint = positions[0];
		double nearestDistance = Double.POSITIVE_INFINITY;
		int nearestCar = 0;
		for (int i = 0; i < trainCars; i++) {
			Vec3 v = positions[i + 1].subtract(positions[i]);
			Vec3 w = cameraPos.subtract(positions[i]);

			double c1 = w.dot(v);
			if ( c1 <= 0 ) {
				final double checkDistance = positions[i].distanceToSqr(cameraPos);
				if (checkDistance < nearestDistance) {
					nearestCar = i;
					nearestDistance = checkDistance;
					nearestPoint = positions[i];
				}
				continue;
			}

			double c2 = v.dot(v);
			if ( c2 <= c1 ) {
				final double checkDistance = positions[i + 1].distanceToSqr(cameraPos);
				if (checkDistance < nearestDistance) {
					nearestCar = i;
					nearestDistance = checkDistance;
					nearestPoint = positions[i + 1];
				}
				continue;
			}

			double b = c1 / c2;
			Vec3 Pb = positions[i].add(v.scale(b));
			final double checkDistance = Pb.distanceToSqr(cameraPos);
			if (checkDistance < nearestDistance) {
				nearestCar = i;
				nearestDistance = checkDistance;
				nearestPoint = Pb;
			}
		}
		final BlockPos soundPos = RailwayData.newBlockPos(nearestPoint.x, nearestPoint.y, nearestPoint.z);
		trainSound.playNearestCar(world, soundPos, nearestCar);

		return true;
	}

	@Override
	protected boolean canDeploy(Depot depot) {
		return false;
	}

	@Override
	protected boolean isRailBlocked(int checkIndex) {
		return false;
	}

	@Override
	protected boolean skipScanBlocks(Level world, double trainX, double trainY, double trainZ) {
		return false;
	}

	@Override
	protected boolean openDoors(Level world, Block block, BlockPos checkPos, int dwellTicks) {
		return true;
	}

	@Override
	protected float getModelZOffset() {
		return baseTrainType.startsWith("london_underground_199")
				|| trainId.startsWith("london_underground_199")
				|| baseTrainType.equals("mpl_85")
				|| trainId.equals("mpl_85")
				|| baseTrainType.equals("br_423")
				|| trainId.equals("br_423") ?
				reversed ? -0.5F : 0.5F : 0; // TODO integrate this into TrainClientRegistry
	}

	@Override
	protected double asin(double value) {
		return Math.asin(value);
	}

	public void simulateTrain(Level world, float ticksElapsed, SpeedCallback speedCallback, AnnouncementCallback announcementCallback, AnnouncementCallback lightRailAnnouncementCallback) {
		trainTranslucentRenders.clear();
		this.speedCallback = speedCallback;
		this.announcementCallback = announcementCallback;
		this.lightRailAnnouncementCallback = lightRailAnnouncementCallback;
		oldSpeed = speed;
		oldRailProgress = railProgress;
		oldDoorValue = doorValue;

		if (ticksElapsed != 0) {
			final int stopIndex = path.get(getIndex(0, spacing, false)).stopIndex - 1;
			if (!RailwayData.useRoutesAndStationsFromIndex(stopIndex, routeIds, ClientData.DATA_CACHE, (currentStationIndex, thisRoute1, nextRoute1, thisStation1, nextStation1, lastStation1) -> {
				this.currentStationIndex = currentStationIndex;
				thisRoute = thisRoute1;
				nextRoute = nextRoute1;
				thisStation = thisStation1;
				nextStation = nextStation1;
				lastStation = lastStation1;
			})) {
				currentStationIndex = 0;
				thisRoute = null;
				nextRoute = null;
				thisStation = null;
				nextStation = null;
				lastStation = null;
			}
		}

		simulateTrain(world, ticksElapsed, null);

		if (depot == null || routeIds.isEmpty()) {
			final Siding siding = ClientData.DATA_CACHE.sidingIdMap.get(sidingId);
			depot = siding == null ? null : ClientData.DATA_CACHE.sidingIdToDepot.get(siding.id);
			routeIds = depot == null ? new ArrayList<>() : depot.routeIds;
			if (depot != null) {
				depot.lastDeployedMillis = System.currentTimeMillis();
			}
		}

		final LocalPlayer player = Minecraft.getInstance().player;
		if (isManualAllowed && Train.isHoldingKey(player) && isPlayerRiding(player)) {
			RenderDrivingOverlay.setData(manualNotch, this);

			if (Config.enableStoppingScoring() && isOnRoute && nextStoppingIndex < path.size()) {
				final int target = path.get(nextStoppingIndex).dwellTime > 0 ? nextStoppingIndex : -1;
				if (target != scoringTargetStopIndex) {
					scoringTargetStopIndex = target;
					scoringPeakSpeed = 0;
					scoringStopped = false;
					scoringBrakeNotchMin = 0;
				}

				if (scoringTargetStopIndex >= 0) {
					if (speed > scoringPeakSpeed) {
						scoringPeakSpeed = speed;
						scoringPeakSpeedTick = player.tickCount;
					}
					if (manualNotch < scoringBrakeNotchMin) {
						scoringBrakeNotchMin = manualNotch;
					}
					if (!scoringStopped && oldSpeed > 0 && speed <= 0) {
						final double dist = getDistanceToNextStop();
						if (dist != -1 && Math.abs(dist) < 10) {
							scoringStopped = true;
							scoringStopTick = player.tickCount;
						}
					}
					if (scoringStopped && oldDoorValue == 0 && doorValue > 0) {
						sendStoppingScore(getDistanceToNextStop());
						scoringStopped = false;
						scoringPeakSpeed = 0;
					}
					if (scoringStopped && speed > 0.5) {
						scoringStopped = false;
						scoringPeakSpeed = 0;
					}
				}
			}
		}
	}

	public void renderTranslucent() {
		trainTranslucentRenders.forEach(Runnable::run);
		trainTranslucentRenders.clear();
	}

	public Vec3 getViewOffset() {
		return vehicleRidingClient.getViewOffset();
	}

	public int getCurrentStationIndex() {
		return currentStationIndex;
	}

	public Route getThisRoute() {
		return thisRoute;
	}

	public Route getNextRoute() {
		return nextRoute;
	}

	public Station getThisStation() {
		return thisStation;
	}

	public Station getNextStation() {
		return nextStation;
	}

	public Station getLastStation() {
		return lastStation;
	}

	public int getManualNotch() {
		return manualNotch;
	}

	public int getMaxManualSpeedKmh() {
		RailType railType = Train.convertMaxManualSpeed(maxManualSpeed);
		return railType != null ? (int) (railType.maxBlocksPerTick * 20 * 3.6) : 300;
	}

	public double getDistanceToNextStop() {
		if (!isOnRoute || distances.isEmpty() || path.isEmpty()) {
			return -1;
		}
		for (int i = distances.size() - 1; i >= 0; i--) {
			if (distances.get(i) <= railProgress && path.get(i).rail.railType == RailType.PLATFORM) {
				final double overshoot = railProgress - distances.get(i);
				if (overshoot <= 5.0) {
					return -overshoot;
				}
				break;
			}
		}
		for (int i = 0; i < distances.size(); i++) {
			if (distances.get(i) > railProgress && path.get(i).rail.railType == RailType.PLATFORM) {
				return distances.get(i) - railProgress;
			}
		}
		return -1;
	}

	public float getRecommendedSpeed() {
		if (!isOnRoute || path.isEmpty() || distances.isEmpty()) {
			return 0;
		}

		final int headIndex = getIndex(0, spacing, false);
		if (headIndex < 0 || headIndex >= path.size()) {
			return 0;
		}

		float recommendedSpeed = getRailSpeed(headIndex);

		if (!transportMode.continuousMovement) {
			// Acceleration curve from the last stop. v^2 = 2 * a * s.
			final int departureIndex = getPreviousStopIndex(headIndex);
			if (departureIndex >= 0) {
				final double travelled = railProgress - distances.get(departureIndex);
				if (travelled >= 0) {
					recommendedSpeed = Math.min(recommendedSpeed, (float) Math.sqrt(2 * accelerationConstant * travelled));
				}
			}

			// Braking curve towards the next stop. v^2 = 2 * b * s.
			final int stopIndex = getRecommendedStopIndex(headIndex);
			if (stopIndex >= 0) {
				final double remaining = distances.get(stopIndex) - railProgress;
				recommendedSpeed = Math.min(recommendedSpeed, (float) Math.sqrt(2 * decelerationConstant * Math.max(0, remaining)));
			}
		}

		if (enablePredictiveBraking && !transportMode.continuousMovement) {
			// Positional braking envelope: the highest speed that can still brake down to each slower limit ahead.
			final float currentLimit = getRailSpeed(headIndex);
			final double maxLookahead = 0.5 * currentLimit * currentLimit / decelerationConstant + 10;
			double distanceToSegment = distances.get(headIndex) - railProgress;
			for (int i = headIndex + 1; i < path.size() && distanceToSegment <= maxLookahead; i++) {
				final RailType railType = path.get(i).rail.railType;
				if (railType.canAccelerate) {
					final float segmentSpeed = railType.maxBlocksPerTick;
					recommendedSpeed = Math.min(recommendedSpeed, (float) Math.sqrt(segmentSpeed * segmentSpeed + 2 * decelerationConstant * Math.max(0, distanceToSegment)));
				}
				distanceToSegment += path.get(i).rail.getLength();
			}
		}

		if (enableDelayedAcceleration && !transportMode.continuousMovement) {
			// The autopilot holds acceleration back until the whole train has cleared slower rails.
			float delayedSpeed = Float.MAX_VALUE;
			final int tailIndex = getIndex(trainCars, spacing, false);
			for (int i = Math.max(0, Math.min(tailIndex, headIndex)); i < headIndex; i++) {
				final RailType railType = path.get(i).rail.railType;
				if (railType.canAccelerate) {
					delayedSpeed = Math.min(delayedSpeed, railType.maxBlocksPerTick);
				}
			}
			recommendedSpeed = Math.min(recommendedSpeed, delayedSpeed);
		}

		return Math.max(0, recommendedSpeed);
	}

	/**
	 * The index the autopilot would brake for: the synced next stopping index when it is still ahead of the train,
	 * otherwise the next stop found by scanning the path (the client copy can briefly lag behind the server).
	 */
	private int getRecommendedStopIndex(int headIndex) {
		if (nextStoppingIndex >= headIndex && nextStoppingIndex < path.size()) {
			return nextStoppingIndex;
		}
		for (int i = headIndex; i < path.size(); i++) {
			if (path.get(i).dwellTime > 0 || i == path.size() - 1) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * The last stop behind the train, or {@code -1} when the train has not left a stop on this route yet.
	 */
	private int getPreviousStopIndex(int headIndex) {
		for (int i = Math.min(headIndex, path.size() - 1); i >= 0; i--) {
			if (path.get(i).dwellTime > 0 && path.get(i).rail.railType == RailType.PLATFORM) {
				return i;
			}
		}
		return -1;
	}

	public void startRidingClient(UUID uuid, float percentageX, float percentageZ) {
		final LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && player.getUUID().equals(uuid)) {
			justMounted = true;
			isSitting = false;
		}
		vehicleRidingClient.startRiding(uuid, percentageX, percentageZ);
	}

	public void updateRiderPercentages(UUID uuid, float percentageX, float percentageZ) {
		vehicleRidingClient.updateRiderPercentages(uuid, percentageX, percentageZ);
	}

	public void copyFromTrain(Train train) {
		path.clear();
		distances.clear();
		ridingEntities.clear();
		invalidatePositionCache();
		connectionCaches.clear();
		translucentCarRenders.clear();
		Arrays.fill(doorScanTicks, Long.MIN_VALUE);

		path.addAll(train.path);
		distances.addAll(train.distances);
		ridingEntities.addAll(train.ridingEntities);

		speed = train.speed;
		railProgress = train.railProgress;
		doorTarget = train.doorTarget;
		elapsedDwellTicks = train.elapsedDwellTicks;
		nextStoppingIndex = train.nextStoppingIndex;
		nextPlatformIndex = train.nextPlatformIndex;
		reversed = train.reversed;
		isOnRoute = train.isOnRoute;
		isCurrentlyManual = train.isCurrentlyManual;
		enablePredictiveBraking = train.enablePredictiveBraking;
		enableDelayedAcceleration = train.enableDelayedAcceleration;
		maxVehicleSpeed = train.maxVehicleSpeed;
		manualNotch = train.manualNotch;
		useLegacyManualNotch = train.useLegacyManualNotch;
		isManualBrakingToReversal = train.isManualBrakingToReversal;
		reversalTargetIndex = train.reversalTargetIndex;
		shuntState = train.shuntState;
		shuntOwnerMost = train.shuntOwnerMost;
		shuntOwnerLeast = train.shuntOwnerLeast;
		shuntSpeedLimit = train.shuntSpeedLimit;
	}

	public final float speedChange() {
		return speed - oldSpeed;
	}

	public boolean justOpening() {
		return oldDoorValue == 0 && doorValue > 0;
	}

	public boolean justClosing(float doorCloseTime) {
		return oldDoorValue >= doorCloseTime && doorValue < doorCloseTime;
	}

	public final boolean isDoorOpening() {
		return doorOpening;
	}

	public final List<Long> getRouteIds() {
		return routeIds;
	}

	private void sendStoppingScore(double deviation) {
		final int actualTicks = scoringStopTick - scoringPeakSpeedTick;
		final float actualSeconds = actualTicks / 20.0f;
		final float refTicks = (float) scoringPeakSpeed / Math.max(accelerationConstant, 0.0001f);
		final float refSeconds = refTicks / 20.0f;

		final double absDev = Math.abs(deviation);
		final double distanceScore = Math.max(0, 60.0 * Math.exp(-absDev / 2.0));
		final double timeScore = actualTicks <= refTicks * 1.5 ? 40.0 : Math.max(0, 40.0 * (refTicks * 1.5 / actualTicks));
		int brakePenalty = 0;
		if (scoringBrakeNotchMin <= Train.EB) {
			brakePenalty = 15;
		} else if (scoringBrakeNotchMin <= Train.B7) {
			brakePenalty = 7;
		} else if (scoringBrakeNotchMin <= Train.B6) {
			brakePenalty = 3;
		}
		final double totalScore = Math.max(0, distanceScore + timeScore - brakePenalty);

		final String scoreColor = totalScore >= 90 ? "§a" : totalScore >= 70 ? "§e" : "§c";
		final String devColor = absDev <= 0.5 ? "§a" : absDev <= 2.0 ? "§e" : "§c";
		final String timeColor = actualSeconds <= refSeconds * 1.5 ? "§a" : actualSeconds <= refSeconds * 2.5 ? "§e" : "§c";

		final Component message = Component.translatable("gui.mtr.stopping_score",
				Component.literal(scoreColor + fmt(totalScore, 1) + "§f/100"),
				Component.literal(devColor + fmt(absDev, 1) + "m§7(" + fmt(distanceScore, 1) + "/60)"),
				Component.literal(timeColor + fmt(actualSeconds, 2) + "s§7(" + fmt(timeScore, 1) + "/40)"),
				brakePenalty > 0 ? Component.literal(" §c-" + brakePenalty + " B" + (-scoringBrakeNotchMin)) : Component.literal("")
		);

		final Minecraft client = Minecraft.getInstance();
		if (client.level != null) {
			for (final UUID uuid : ridingEntities) {
				final net.minecraft.world.entity.player.Player passenger = client.level.getPlayerByUUID(uuid);
				if (passenger != null) {
					passenger.displayClientMessage(message, false);
				}
			}
		}
	}

	private static String fmt(double value, int decimals) {
		return String.format(java.util.Locale.US, "%." + decimals + "f", value);
	}

	/**
	 * Whether this train is the one allowed to move the local player. While two trains both list the same player as
	 * a rider, each one snaps the player to its own seat every frame: the camera ends up in whichever train ran
	 * last, and the train actually being driven is left drawing itself where it really is, which reads as "the
	 * train is stuck next to the other one". A train being shunted always keeps its driver because that is the one
	 * being operated; otherwise the lowest id wins, which is how the server resolves the same conflict.
	 */
	private boolean isRiderOwner(LocalPlayer clientPlayer) {
		boolean anotherShunting = false;
		long lowestId = id;

		for (final TrainClient other : ClientData.TRAINS) {
			if (other == this || !other.isPlayerRiding(clientPlayer)) {
				continue;
			}

			if (other.isShunting() != isShunting()) {
				if (other.isShunting()) {
					anotherShunting = true;
				}
			} else {
				lowestId = Math.min(lowestId, other.id);
			}
		}

		return !anotherShunting && lowestId == id;
	}

	private int getPreviousStoppingIndex(int headIndex) {
		for (int i = headIndex; i >= 0; i--) {
			if (path.get(i).dwellTime > 0 && path.get(i).rail.railType == RailType.PLATFORM) {
				return i;
			}
		}
		return 0;
	}

	@Override
	protected boolean scanDoorsForRender(Level world, double trainX, double trainY, double trainZ, float checkYaw, float pitch, double halfSpacing, int dwellTicks, int carIndex, int side, float doorValue) {
		if (doorValue <= 0 && !AnteCompat.isInstalled()) {
			return false;
		}
		final int cacheIndex = carIndex * 2 + side;
		if (cacheIndex < 0) {
			return super.scanDoorsForRender(world, trainX, trainY, trainZ, checkYaw, pitch, halfSpacing, dwellTicks, carIndex, side, doorValue);
		}
		ensureDoorScanCacheSize(carIndex + 1);
		final long tick = world.getGameTime();
		if (doorScanTicks[cacheIndex] == tick) {
			return side == 0 ? doorScanLeft[cacheIndex] : doorScanRight[cacheIndex];
		}
		final boolean result = super.scanDoorsForRender(world, trainX, trainY, trainZ, checkYaw, pitch, halfSpacing, dwellTicks, carIndex, side, doorValue);
		doorScanTicks[cacheIndex] = tick;
		if (side == 0) {
			doorScanLeft[cacheIndex] = result;
		} else {
			doorScanRight[cacheIndex] = result;
		}
		return result;
	}

	private void ensureDoorScanCacheSize(int cars) {
		final int required = cars * 2;
		if (doorScanTicks.length < required) {
			final int oldLength = doorScanTicks.length;
			doorScanTicks = Arrays.copyOf(doorScanTicks, required);
			doorScanLeft = Arrays.copyOf(doorScanLeft, required);
			doorScanRight = Arrays.copyOf(doorScanRight, required);
			Arrays.fill(doorScanTicks, oldLength, required, Long.MIN_VALUE);
		}
	}

	private ConnectionCache getConnectionCache(int carIndex) {
		while (connectionCaches.size() <= carIndex) {
			connectionCaches.add(new ConnectionCache());
		}
		return connectionCaches.get(carIndex);
	}

	private TranslucentCarRender getTranslucentCarRender(int carIndex) {
		while (translucentCarRenders.size() <= carIndex) {
			translucentCarRenders.add(new TranslucentCarRender());
		}
		return translucentCarRenders.get(carIndex);
	}

	/**
	 * Computes the connection anchor points at most once per game tick (the inputs only change once per tick).
	 */
	private final class ConnectionCache {

		private final Vec3[][] points = new Vec3[2][9];
		private long tick = Long.MIN_VALUE;
		private double offsetX;
		private double offsetY;
		private double offsetZ;
		private double prevCarX;
		private double prevCarY;
		private double prevCarZ;
		private double carX;
		private double carY;
		private double carZ;
		private float prevCarYaw;
		private float prevCarPitch;
		private float carYaw;
		private float carPitch;
		private float connectYaw;
		private float connectPitch;

		private void update(Level world, double prevCarX, double prevCarY, double prevCarZ, float prevCarYaw, float prevCarPitch, double carX, double carY, double carZ, float carYaw, float carPitch, Vec3 offset) {
			final long gameTime = world.getGameTime();
			if (tick == gameTime
					&& offsetX == offset.x && offsetY == offset.y && offsetZ == offset.z
					&& this.prevCarX == prevCarX && this.prevCarY == prevCarY && this.prevCarZ == prevCarZ
					&& this.prevCarYaw == prevCarYaw && this.prevCarPitch == prevCarPitch
					&& this.carX == carX && this.carY == carY && this.carZ == carZ
					&& this.carYaw == carYaw && this.carPitch == carPitch) {
				return;
			}

			this.offsetX = offset.x;
			this.offsetY = offset.y;
			this.offsetZ = offset.z;
			this.prevCarX = prevCarX;
			this.prevCarY = prevCarY;
			this.prevCarZ = prevCarZ;
			this.carX = carX;
			this.carY = carY;
			this.carZ = carZ;
			this.prevCarYaw = prevCarYaw;
			this.prevCarPitch = prevCarPitch;
			this.carYaw = carYaw;
			this.carPitch = carPitch;

			final double newPrevCarX = prevCarX - offset.x;
			final double newPrevCarY = prevCarY - offset.y;
			final double newPrevCarZ = prevCarZ - offset.z;

			final Vec3 prevPos0 = new Vec3(0, 0, spacing / 2D - 1).xRot(prevCarPitch).yRot(prevCarYaw).add(newPrevCarX, newPrevCarY, newPrevCarZ);
			final Vec3 thisPos0 = new Vec3(0, 0, -(spacing / 2D - 1)).xRot(carPitch).yRot(carYaw).add(carX, carY, carZ);
			final Vec3 connectPos = prevPos0.add(thisPos0).scale(0.5);
			connectYaw = (float) Mth.atan2(thisPos0.x - prevPos0.x, thisPos0.z - prevPos0.z);
			final double connectRealSpacing = thisPos0.distanceTo(prevPos0);
			connectPitch = (float) asin((thisPos0.y - prevPos0.y) / connectRealSpacing);

			for (int i = 0; i < 2; i++) {
				final Vec3[] variant = points[i];
				final double xStart = width / 2D + (i == 0 ? -1 : 0.5) * CONNECTION_X_OFFSET;
				final double zStart = spacing / 2D - (i == 0 ? 1 : 2) * CONNECTION_Z_OFFSET;

				variant[0] = connectPos;
				variant[1] = new Vec3(xStart, SMALL_OFFSET, zStart).xRot(prevCarPitch).yRot(prevCarYaw).add(newPrevCarX, newPrevCarY, newPrevCarZ);
				variant[2] = new Vec3(xStart, CONNECTION_HEIGHT + SMALL_OFFSET, zStart).xRot(prevCarPitch).yRot(prevCarYaw).add(newPrevCarX, newPrevCarY, newPrevCarZ);
				variant[3] = new Vec3(-xStart, CONNECTION_HEIGHT + SMALL_OFFSET, zStart).xRot(prevCarPitch).yRot(prevCarYaw).add(newPrevCarX, newPrevCarY, newPrevCarZ);
				variant[4] = new Vec3(-xStart, SMALL_OFFSET, zStart).xRot(prevCarPitch).yRot(prevCarYaw).add(newPrevCarX, newPrevCarY, newPrevCarZ);
				variant[5] = new Vec3(-xStart, SMALL_OFFSET, -zStart).xRot(carPitch).yRot(carYaw).add(carX, carY, carZ);
				variant[6] = new Vec3(-xStart, CONNECTION_HEIGHT + SMALL_OFFSET, -zStart).xRot(carPitch).yRot(carYaw).add(carX, carY, carZ);
				variant[7] = new Vec3(xStart, CONNECTION_HEIGHT + SMALL_OFFSET, -zStart).xRot(carPitch).yRot(carYaw).add(carX, carY, carZ);
				variant[8] = new Vec3(xStart, SMALL_OFFSET, -zStart).xRot(carPitch).yRot(carYaw).add(carX, carY, carZ);
			}

			tick = gameTime;
		}
	}

	private final class TranslucentCarRender implements Runnable {

		private int carIndex;
		private double x;
		private double y;
		private double z;
		private float yaw;
		private float pitch;
		private boolean doorLeftOpen;
		private boolean doorRightOpen;
		private double radius;
		private boolean forceVisible;

		private void set(int carIndex, double x, double y, double z, float yaw, float pitch, boolean doorLeftOpen, boolean doorRightOpen, double radius, boolean forceVisible) {
			this.carIndex = carIndex;
			this.x = x;
			this.y = y;
			this.z = z;
			this.yaw = yaw;
			this.pitch = pitch;
			this.doorLeftOpen = doorLeftOpen;
			this.doorRightOpen = doorRightOpen;
			this.radius = radius;
			this.forceVisible = forceVisible;
		}

		@Override
		public void run() {
			TrainRendererBase.beginCar(getViewOffset(), x, y, z, radius, forceVisible);
			trainRenderer.renderCar(carIndex, x, y, z, yaw, pitch, doorLeftOpen, doorRightOpen);
		}
	}

	@FunctionalInterface
	public interface SpeedCallback {
		void speedCallback(float speed, int stopIndex, List<Long> routeIds);
	}

	@FunctionalInterface
	public interface AnnouncementCallback {
		void announcementCallback(int stopIndex, List<Long> routeIds);
	}
}
