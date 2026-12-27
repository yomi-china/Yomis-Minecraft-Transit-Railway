package mtr.client;

import mtr.KeyMappings;
import mtr.client.YmtrCustomResources.Horn;
import mtr.data.Train;
import mtr.data.TrainClient;
import mtr.packet.PacketTrainDataGuiClient;
import mtr.sound.TrainHornSoundInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

public final class HornClient {

	private static final long MIN_PRESS_MILLIS = 100;

	private static final Map<Long, ActiveHorn> ACTIVE_HORNS = new HashMap<>();
	private static final Random RANDOM = new Random();

	private static boolean wasDown;
	private static boolean pressing;
	private static long pressStartMillis;
	private static long pendingStopAtMillis;
	private static TrainClient pressedTrain;

	public static void tick() {
		final Minecraft minecraft = Minecraft.getInstance();
		final LocalPlayer player = minecraft.player;
		final boolean down = player != null && minecraft.screen == null && KeyMappings.TRAIN_HORN.isDown();

		if (down && !wasDown && !pressing && pendingStopAtMillis == 0) {
			final TrainClient train = getDrivenTrain(player);
			if (train != null) {
				final Horn horn = YmtrCustomResources.getHorn(train.trainId);
				if (horn != null) {
					pressing = true;
					pressStartMillis = System.currentTimeMillis();
					pressedTrain = train;
					PacketTrainDataGuiClient.sendHornC2S(true, horn.maxSeconds);
				}
			}
		} else if (!down && wasDown && pressing) {
			releaseHorn(true);
		}

		if (pressing && !isStillDriving(player)) {
			releaseHorn(false);
		}

		if (pendingStopAtMillis != 0 && System.currentTimeMillis() >= pendingStopAtMillis) {
			pendingStopAtMillis = 0;
			PacketTrainDataGuiClient.sendHornC2S(false, 0);
		}

		wasDown = down;
		ACTIVE_HORNS.entrySet().removeIf(entry -> {
			final boolean remove = entry.getValue().isFinished() || getTrainById(entry.getKey()) == null;
			if (remove) {
				entry.getValue().stop();
			}
			return remove;
		});

		ACTIVE_HORNS.forEach((trainId, activeHorn) -> {
			final TrainClient train = getTrainById(trainId);
			if (train != null) {
				final Vec3 headPosition = train.getHeadPosition();
				activeHorn.setPosition(headPosition.x, headPosition.y, headPosition.z);
			}
		});
	}

	public static void receiveHornS2C(long trainId, boolean start) {
		Minecraft.getInstance().execute(() -> {
			if (start) {
				if (ACTIVE_HORNS.containsKey(trainId)) {
					return;
				}
				final TrainClient train = getTrainById(trainId);
				if (train == null) {
					return;
				}
				final Horn horn = YmtrCustomResources.getHorn(train.trainId);
				if (horn != null) {
					ACTIVE_HORNS.put(trainId, new ActiveHorn(horn));
				}
			} else {
				stopHorn(trainId);
			}
		});
	}

	public static void clear() {
		ACTIVE_HORNS.values().forEach(ActiveHorn::stop);
		ACTIVE_HORNS.clear();
		pressing = false;
		pressedTrain = null;
		pendingStopAtMillis = 0;
		wasDown = false;
	}

	private static void stopHorn(long trainId) {
		final ActiveHorn activeHorn = ACTIVE_HORNS.remove(trainId);
		if (activeHorn != null) {
			activeHorn.stop();
		}
	}

	private static void releaseHorn(boolean honourMinimumPress) {
		pressing = false;
		pressedTrain = null;

		final long remaining = MIN_PRESS_MILLIS - (System.currentTimeMillis() - pressStartMillis);
		if (honourMinimumPress && remaining > 0) {
			pendingStopAtMillis = System.currentTimeMillis() + remaining;
		} else {
			pendingStopAtMillis = 0;
			PacketTrainDataGuiClient.sendHornC2S(false, 0);
		}
	}

	private static boolean isStillDriving(LocalPlayer player) {
		final TrainClient train = pressedTrain;
		return player != null && train != null && Train.isHoldingKey(player) && train.isPlayerRiding(player)
				&& YmtrCustomResources.getHorn(train.trainId) != null;
	}

	private static TrainClient getDrivenTrain(LocalPlayer player) {
		if (player == null || !Train.isHoldingKey(player)) {
			return null;
		}

		TrainClient bestTrain = null;
		for (final TrainClient train : ClientData.TRAINS) {
			if (!train.isPlayerRiding(player) || YmtrCustomResources.getHorn(train.trainId) == null) {
				continue;
			}
			if (bestTrain == null || train.id < bestTrain.id) {
				bestTrain = train;
			}
		}
		return bestTrain;
	}

	private static TrainClient getTrainById(long id) {
		for (final TrainClient train : ClientData.TRAINS) {
			if (train.id == id) {
				return train;
			}
		}
		return null;
	}

	private static class ActiveHorn {

		private final Horn horn;
		private final long expireMillis;
		private TrainHornSoundInstance sound;

		private ActiveHorn(Horn horn) {
			this.horn = horn;
			expireMillis = System.currentTimeMillis() + (long) (horn.maxSeconds * 1000) + 1000;
		}

		private void setPosition(double x, double y, double z) {
			if (sound == null) {
				sound = new TrainHornSoundInstance(horn.soundId, horn.volume, horn.pitch * (0.99F + RANDOM.nextFloat() * 0.02F), horn.maxSeconds);
			}
			sound.setPosition(x, y, z);
		}

		private void stop() {
			if (sound != null) {
				sound.requestStop();
			}
		}

		private boolean isFinished() {
			return System.currentTimeMillis() >= expireMillis || (sound != null && sound.isFinished());
		}
	}
}
