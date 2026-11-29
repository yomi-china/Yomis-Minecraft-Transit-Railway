package mtr.client;

import mtr.KeyMappings;
import mtr.data.Siding;
import mtr.data.TrainClient;
import mtr.data.TransportMode;
import mtr.mappings.Text;
import mtr.packet.PacketTrainDataGuiClient;
import mtr.shunt.ShuntClearReason;
import mtr.shunt.ShuntReason;
import mtr.shunt.ShuntState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.Locale;

public class ShuntClient {

	private static final long REQUEST_TIMEOUT_MILLIS = 120000;
	private static final long TOAST_MILLIS = 2200;

	private static long requestTrainId = -1;
	private static int requestId = -1;
	private static long requestMillis;
	private static BlockPos junctionPos = BlockPos.ZERO;
	private static float[] angles = new float[0];
	private static int[] speedLimits = new int[0];
	private static float[] lengths = new float[0];
	private static float junctionDistance;
	private static float initialRemaining = 1;
	private static int defaultIndex;
	private static int selectedIndex;

	private static Component toast;
	private static long toastUntil;
	private static int confirmTicket;

	private static long frozenTrainId = -1;
	private static long frozenRemainingMillis;
	private static long frozenStatusMillis;

	private static boolean lastToggle;
	private static boolean lastReverse;
	private static boolean lastConfirm;

	public static void tick() {
		final Minecraft client = Minecraft.getInstance();
		final LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			clearRequest();
			toast = null;
			return;
		}

		final TrainClient train = getRiddenTrain(player);

		final boolean toggle = KeyMappings.SHUNT_TOGGLE.isDown();
		if (toggle && !lastToggle && canToggle(train)) {
			PacketTrainDataGuiClient.sendShuntActionC2S(train.id, 0);
		}
		lastToggle = toggle;

		final boolean reverse = KeyMappings.SHUNT_REVERSE.isDown();
		if (reverse && !lastReverse && train != null && train.isShunting()) {
			PacketTrainDataGuiClient.sendShuntActionC2S(train.id, 1);
		}
		lastReverse = reverse;

		final boolean confirm = KeyMappings.SHUNT_CONFIRM.isDown();
		if (confirm && !lastConfirm && isRequestActiveFor(train)) {
			PacketTrainDataGuiClient.sendShuntSelectC2S(train.id, requestId, selectedIndex);
		}
		lastConfirm = confirm;

		if (requestTrainId != -1 && train != null && train.id == requestTrainId && train.getSpeed() <= 0.01F) {
			// A stopped train keeps its junction request; the timeout only exists for lost CLEAR packets.
			requestMillis = System.currentTimeMillis();
		}
		if (requestTrainId != -1 && (!isRequestActiveFor(train) || System.currentTimeMillis() - requestMillis > REQUEST_TIMEOUT_MILLIS)) {
			clearRequest();
		}
		if (toast != null && System.currentTimeMillis() > toastUntil) {
			toast = null;
		}
	}

	public static boolean onScroll(double yOffset) {
		if (Minecraft.getInstance().screen != null) {
			return false;
		}
		final TrainClient train = getRiddenTrain(Minecraft.getInstance().player);
		if (!isRequestActiveFor(train) || Math.abs(yOffset) < 1.0E-3) {
			return false;
		}
		final int count = angles.length;
		if (count > 1) {
			selectedIndex = Math.max(0, Math.min(count - 1, selectedIndex + (yOffset > 0 ? -1 : 1)));
		}
		return true;
	}

	public static void onJunction(long trainId, int newRequestId, long newJunctionPos, float[] newAngles, int[] newSpeedLimits, float[] newLengths, float newJunctionDistance, int newDefaultIndex) {
		requestTrainId = trainId;
		requestId = newRequestId;
		junctionPos = BlockPos.of(newJunctionPos);
		angles = newAngles;
		speedLimits = newSpeedLimits;
		lengths = newLengths;
		junctionDistance = newJunctionDistance;
		defaultIndex = newDefaultIndex;
		selectedIndex = Math.max(0, Math.min(newDefaultIndex, Math.max(0, newAngles.length - 1)));
		requestMillis = System.currentTimeMillis();

		final TrainClient train = getRiddenTrain(Minecraft.getInstance().player);
		initialRemaining = Math.max(1, junctionDistance - (train == null ? 0 : (float) train.getRailProgress()));
		showToast(Text.translatable("gui.mtr.shunt_junction_toast", Math.round(initialRemaining), KeyMappings.SHUNT_CONFIRM.getTranslatedKeyMessage().getString()));
	}

	public static void onClear(long trainId, int clearedRequestId, int reason, int chosenIndex) {
		if (trainId != requestTrainId || (requestId != -1 && clearedRequestId != requestId)) {
			return;
		}
		if (chosenIndex >= 0 && chosenIndex < angles.length) {
			final int boundedReason = Math.max(0, Math.min(reason, ShuntClearReason.values().length - 1));
			final ShuntClearReason clearReason = ShuntClearReason.values()[boundedReason];
			if (clearReason == ShuntClearReason.AUTO) {
				showToast(Text.translatable("gui.mtr.shunt_auto_selected", optionLabel(angles[chosenIndex]).getString()));
			} else if (clearReason == ShuntClearReason.CHOSEN) {
				showToast(Text.translatable("gui.mtr.shunt_selected", optionLabel(angles[chosenIndex]).getString()));
				confirmTicket++;
			}
		}
		clearRequest();
	}

	public static Component optionLabel(double angleDegrees) {
		if (angleDegrees < -11) {
			return Text.translatable("gui.mtr.shunt_option_left", (int) Math.round(-angleDegrees));
		}
		if (angleDegrees > 11) {
			return Text.translatable("gui.mtr.shunt_option_right", (int) Math.round(angleDegrees));
		}
		return Text.translatable("gui.mtr.shunt_option_straight");
	}

	public static void onStatus(long trainId, int state, int reasonOrdinal, int arg) {
		final ShuntReason reason = ShuntReason.values()[Math.max(0, Math.min(reasonOrdinal, ShuntReason.values().length - 1))];
		final LocalPlayer player = Minecraft.getInstance().player;

		if (reason == ShuntReason.FROZEN) {
			frozenTrainId = trainId;
			frozenRemainingMillis = Math.max(0, arg) * 1000L;
			frozenStatusMillis = System.currentTimeMillis();
		} else if (state != ShuntState.FROZEN.ordinal()) {
			frozenTrainId = -1;
		}

		final boolean denial = reason.name().startsWith("DENIED_");
		if (denial && player != null) {
			player.displayClientMessage(reasonComponent(reason), true);
		} else if (reason == ShuntReason.DESPAWNED || reason == ShuntReason.CLAIMED || reason == ShuntReason.OWNER_LEFT) {
			// Ownership changes are not denials but still have to reach the driver: one just gained control, the
			// other lost it without pressing anything.
			showToast(reasonComponent(reason));
		}
	}

	public static Component reasonComponent(ShuntReason reason) {
		return Text.translatable("gui.mtr.shunt_status_" + reason.name().toLowerCase(Locale.ENGLISH));
	}

	public static void showToast(Component component) {
		toast = component;
		toastUntil = System.currentTimeMillis() + TOAST_MILLIS;
	}

	public static boolean isRequestActiveFor(TrainClient train) {
		return requestTrainId != -1 && train != null && train.id == requestTrainId && train.isShunting();
	}

	public static TrainClient getRiddenTrain(LocalPlayer player) {
		if (player == null) {
			return null;
		}
		for (final TrainClient train : ClientData.TRAINS) {
			if (train != null && train.isPlayerRiding(player)) {
				return train;
			}
		}
		return null;
	}

	private static boolean canToggle(TrainClient train) {
		if (train == null || !train.isManualAllowed || train.transportMode != TransportMode.TRAIN) {
			return false;
		}
		if (train.isShunting()) {
			return true;
		}
		final Siding siding = ClientData.DATA_CACHE.sidingIdMap.get(train.sidingId);
		return siding != null && siding.getShuntMode();
	}

	public static long getRequestTrainId() {
		return requestTrainId;
	}

	public static int getRequestId() {
		return requestId;
	}

	public static BlockPos getJunctionPos() {
		return junctionPos;
	}

	public static float[] getAngles() {
		return angles;
	}

	public static int[] getSpeedLimits() {
		return speedLimits;
	}

	public static float[] getLengths() {
		return lengths;
	}

	public static float getRemainingDistance(TrainClient train) {
		return train == null ? initialRemaining : Math.max(0, junctionDistance - (float) train.getRailProgress());
	}

	public static float getProgress(TrainClient train) {
		return Math.max(0, Math.min(1, getRemainingDistance(train) / initialRemaining));
	}

	public static int getDefaultIndex() {
		return defaultIndex;
	}

	public static int getSelectedIndex() {
		return selectedIndex;
	}

	public static int getConfirmTicket() {
		return confirmTicket;
	}

	public static long getToastRemainingMillis() {
		return toast == null ? 0 : toastUntil - System.currentTimeMillis();
	}

	public static Component getToast() {
		return toast;
	}

	public static long getFrozenRemainingMillis() {
		return frozenTrainId == -1 ? -1 : Math.max(0, frozenRemainingMillis - (System.currentTimeMillis() - frozenStatusMillis));
	}

	public static long getFrozenTrainId() {
		return frozenTrainId;
	}

	private static void clearRequest() {
		requestTrainId = -1;
		requestId = -1;
		angles = new float[0];
		speedLimits = new int[0];
		lengths = new float[0];
		selectedIndex = 0;
		defaultIndex = 0;
	}
}
