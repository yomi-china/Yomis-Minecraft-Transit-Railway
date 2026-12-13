package mtr.data;

import mtr.packet.PacketTrainDataGuiServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class RailwayDataDriveTrainModule extends RailwayDataModuleBase {

	private static final float MIN_HORN_SECONDS = 0.5F;
	private static final float MAX_HORN_SECONDS = 60F;
	private static final float DEFAULT_HORN_SECONDS = 10F;

	private final Set<UUID> acceleratePlayers = new HashSet<>();
	private final Set<UUID> brakePlayers = new HashSet<>();
	private final Set<UUID> doorsPlayers = new HashSet<>();

	private final Set<UUID> hornPlayers = new HashSet<>();
	private final Set<UUID> hornStarts = new HashSet<>();
	private final Map<UUID, Float> hornMaxSeconds = new HashMap<>();
	private final Map<Long, HornSession> hornSessions = new HashMap<>();

	public RailwayDataDriveTrainModule(RailwayData railwayData, Level world, Map<BlockPos, Map<BlockPos, Rail>> rails) {
		super(railwayData, world, rails);
	}

	public void tick() {
		acceleratePlayers.clear();
		brakePlayers.clear();
		doorsPlayers.clear();
		hornStarts.clear();

		hornPlayers.removeIf(uuid -> {
			final ServerPlayer player = getPlayer(uuid);
			return player == null || player.level() != world || !Train.isHoldingKey(player);
		});
		hornMaxSeconds.keySet().removeIf(uuid -> !hornPlayers.contains(uuid));

		final long currentMillis = System.currentTimeMillis();
		hornSessions.entrySet().removeIf(entry -> {
			final HornSession session = entry.getValue();
			final boolean stillActive = session.train.isCurrentlyManual() && session.train.ridingEntities.stream().anyMatch(hornPlayers::contains);
			if (currentMillis < session.endMillis && stillActive) {
				return false;
			}
			PacketTrainDataGuiServer.hornS2C(world, session.train.id, false);
			return true;
		});
	}

	public void setHorn(ServerPlayer player, boolean start, float maxSeconds) {
		final UUID uuid = player.getUUID();
		if (start) {
			if (!Train.isHoldingKey(player) || player.level() != world) {
				hornPlayers.remove(uuid);
				hornStarts.remove(uuid);
				return;
			}
			hornPlayers.add(uuid);
			hornStarts.add(uuid);
			hornMaxSeconds.put(uuid, Mth.clamp(maxSeconds, MIN_HORN_SECONDS, MAX_HORN_SECONDS));
		} else {
			hornPlayers.remove(uuid);
			hornStarts.remove(uuid);
		}
	}

	public void drive(ServerPlayer player, boolean pressingAccelerate, boolean pressingBrake, boolean pressingDoors) {
		if (pressingAccelerate) {
			acceleratePlayers.add(player.getUUID());
		}
		if (pressingBrake) {
			brakePlayers.add(player.getUUID());
		}
		if (pressingDoors) {
			doorsPlayers.add(player.getUUID());
		}
	}

	public boolean drive(TrainServer trainServer) {
		tickHorn(trainServer);

		boolean dirty = false;
		for (final UUID ridingEntity : trainServer.ridingEntities) {
			if (acceleratePlayers.contains(ridingEntity) && trainServer.changeManualSpeedNew(true)) {
				dirty = true;
			} else if (brakePlayers.contains(ridingEntity) && trainServer.changeManualSpeedNew(false)) {
				dirty = true;
			}
			if (doorsPlayers.contains(ridingEntity) && trainServer.toggleDoors()) {
				dirty = true;
			}
		}
		return dirty;
	}

	private void tickHorn(TrainServer trainServer) {
		final HornSession session = hornSessions.get(trainServer.id);
		if (session == null) {
			UUID starter = null;
			for (final UUID ridingEntity : trainServer.ridingEntities) {
				if (hornStarts.contains(ridingEntity) && hornPlayers.contains(ridingEntity)) {
					starter = ridingEntity;
					break;
				}
			}

			if (starter != null) {
				hornStarts.remove(starter);
				final float maxSeconds = hornMaxSeconds.getOrDefault(starter, DEFAULT_HORN_SECONDS);
				hornSessions.put(trainServer.id, new HornSession(trainServer, System.currentTimeMillis() + (long) (maxSeconds * 1000)));
				PacketTrainDataGuiServer.hornS2C(world, trainServer.id, true);
			}
		} else if (trainServer.ridingEntities.stream().noneMatch(hornPlayers::contains)) {
			hornSessions.remove(trainServer.id);
			PacketTrainDataGuiServer.hornS2C(world, trainServer.id, false);
		}
	}

	private ServerPlayer getPlayer(UUID uuid) {
		final MinecraftServer server = world.getServer();
		return server == null ? null : server.getPlayerList().getPlayer(uuid);
	}

	private static class HornSession {

		private final TrainServer train;
		private final long endMillis;

		private HornSession(TrainServer train, long endMillis) {
			this.train = train;
			this.endMillis = endMillis;
		}
	}
}
