package mtr.render;

import mtr.KeyMappings;
import mtr.client.ShuntClient;
import mtr.data.Train;
import mtr.data.TrainClient;
import mtr.mappings.Text;
import mtr.shunt.ShuntState;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * The shunting bar.
 *
 * <p>Every transition here is sampled once per frame from the wall clock instead of being stepped once per game
 * tick. A tick is 50 ms, so tick-stepped motion can only move in 20 visible steps a second and reads as stuttering
 * at any frame rate; the same curves sampled per frame stay smooth and still take the same real time to finish.
 *
 * <p>Animation priority, outermost first:
 * <ol>
 * <li><b>Presence</b> — the bar rolling open from its centre and rolling shut into it. Nothing interrupts it: a
 * junction arriving mid-unroll only changes what is <em>inside</em> the bar, never its width.</li>
 * <li><b>Mode</b> — the cross-fade between the driving badge and the junction list. It runs alongside presence
 * because it moves on an orthogonal axis (opacity and vertical slide, not width), so the two never fight.</li>
 * <li><b>Confirmation</b> — after a junction is chosen, the list is pinned open for {@link #CONFIRM_HOLD} seconds so
 * the flourish is actually seen before the list fades back into the badge.</li>
 * <li><b>Content</b> — per-card entrance stagger and the selection pop, both multiplied into the mode opacity.</li>
 * <li><b>Toast</b> — an independent overlay that neither blocks nor is blocked by anything above.</li>
 * </ol>
 */
public class RenderShuntOverlay {

	private static final int BAR_WIDTH = 182;
	private static final int BAR_HEIGHT = 22;
	private static final int BOTTOM_OFFSET = 63;
	private static final int ITEM_WIDTH = 80;
	private static final int ITEM_SPACING = 6;
	private static final int HIGHLIGHT_HEIGHT = 14;
	private static final int TEXT_SCALE_PERCENT = 75;
	private static final int FADE_WIDTH = 8;
	private static final int FADE_ALPHA = 170;
	private static final int COUNTDOWN_TICKS = 200;

	private static final int COLOR_BACKGROUND = 0xE0101013;
	private static final int COLOR_BORDER = 0xFF3A3A3A;
	private static final int COLOR_ACCENT = 0xFFFFB000;
	private static final int COLOR_TEXT = 0xFFE8E8E8;
	private static final int COLOR_DIM = 0xFF9A9A9A;
	private static final int COLOR_ITEM_TEXT = 0xFFB4B4B4;
	private static final int COLOR_DANGER = 0xFFFF4D4D;
	private static final int COLOR_ITEM = 0xFF2A2A2E;
	private static final int COLOR_ITEM_SELECTED = 0xFF35353B;
	private static final int COLOR_ITEM_BORDER = 0xFF3C3C42;

	// Animation timings in seconds. The pair for each motion is chosen so the shape of the curve matches the
	// physical idea behind it: opening decelerates as it settles, closing accelerates as it is pulled away.
	private static final float PRESENCE_OPEN = 0.42F;
	private static final float PRESENCE_CLOSE = 0.30F;
	private static final float MODE_SWITCH = 0.20F;
	// The hold equals the duration on purpose: the list must not start collapsing while the confirmation ring is
	// still growing, or the ring is cut off halfway and the acknowledgement looks broken.
	private static final float CONFIRM_DURATION = 0.34F;
	private static final float CONFIRM_HOLD = 0.34F;
	private static final float TOAST_IN = 0.16F;
	private static final float TOAST_OUT = 0.22F;
	private static final float SCROLL_SMOOTHING = 0.055F;
	private static final float SELECTION_PULSE = 0.20F;
	private static final float CARD_STAGGER = 0.12F;

	private static final ShuntAnimation presence = new ShuntAnimation();
	private static final ShuntAnimation mode = new ShuntAnimation();

	private static long lastFrameNanos;
	private static float scrollVisual;
	private static int lastRequestId = -1;
	private static int lastSelectedIndex = -1;
	private static long selectionPulseStart = Long.MIN_VALUE;
	private static int lastConfirmTicket;
	private static long confirmStartNanos = Long.MIN_VALUE;

	private static String cachedTitle = "";
	private static String cachedSubtitle = "";
	private static boolean cachedWarning;
	private static TrainClient renderTrain;
	private static int cachedBadgeState = -1;
	private static int cachedBadgeSpeed = -1;
	private static boolean cachedBadgeControl;
	private static boolean cachedBadgeLockVacant;
	private static long cachedBadgeFrozenSeconds = -1;
	private static float[] cachedAngles = new float[0];
	private static int[] cachedSpeedLimits = new int[0];
	private static int cachedSelected;
	private static boolean cachedList;

	private static String cachedToastText;
	private static long toastStartNanos;

	public static void render(GuiGraphics guiGraphics) {
		final Minecraft client = Minecraft.getInstance();
		final LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			presence.snap(0);
			mode.snap(0);
			confirmStartNanos = Long.MIN_VALUE;
			lastConfirmTicket = ShuntClient.getConfirmTicket();
			lastSelectedIndex = -1;
			lastRequestId = -1;
			cachedList = false;
			cachedToastText = null;
			return;
		}

		final long now = System.nanoTime();
		final float deltaSeconds = lastFrameNanos == 0 ? 0 : Math.min(0.1F, (now - lastFrameNanos) / 1.0E9F);
		lastFrameNanos = now;

		final TrainClient train = ShuntClient.getRiddenTrain(player);
		renderTrain = train;
		final boolean authorized = train != null && train.isShunting()
				&& (Train.isHoldingKey(player) || Train.isHoldingOnboardTool(player) || train.isShuntOwner(player.getUUID()));

		presence.setTarget(authorized ? 1 : 0, now,
				authorized ? PRESENCE_OPEN : PRESENCE_CLOSE,
				authorized ? ShuntAnimation.Easing.OUT_QUINT : ShuntAnimation.Easing.IN_CUBIC);
		final float presenceValue = presence.update(now);

		final int screenWidth = guiGraphics.guiWidth();
		final int screenHeight = guiGraphics.guiHeight();
		final int x = Math.max(0, (screenWidth - BAR_WIDTH) / 2);
		// On narrow GUI sizes the speedometer would collide with the bar, so it is lifted above the dial.
		final int y = screenHeight - BOTTOM_OFFSET - (screenWidth < 420 ? 52 : 0);

		if (presenceValue > 0.004F) {
			final boolean requestActive = train != null && ShuntClient.isRequestActiveFor(train);
			final boolean live = train != null && train.isShunting();

			if (live) {
				captureBadge(player, train);
			}
			if (requestActive) {
				captureList();
			}

			final int selected = requestActive ? ShuntClient.getSelectedIndex() : cachedSelected;
			if (selected != lastSelectedIndex) {
				if (lastSelectedIndex >= 0) {
					// Only a real move pops; the first frame of a junction must not look like the driver scrolled.
					selectionPulseStart = now;
				}
				lastSelectedIndex = selected;
			}

			// This has to run before the confirmation progress is derived: a new junction clears the previous
			// acknowledgement in the same frame it arrives, so the first frame of the new list is already clean.
			final int requestId = ShuntClient.getRequestId();
			if (requestId != lastRequestId) {
				lastRequestId = requestId;
				// A new junction appears where it belongs; sliding in from the previous one would look like drift.
				scrollVisual = selected;
				if (requestId > 0) {
					// A new junction is a new question. The previous acknowledgement has finished, but its end
					// state (every other branch discarded) must not carry over, or the second junction would show
					// only the branch that happened to be selected before.
					confirmStartNanos = Long.MIN_VALUE;
				}
			} else {
				scrollVisual += (selected - scrollVisual) * (1 - (float) Math.exp(-deltaSeconds / SCROLL_SMOOTHING));
			}

			final int confirmTicket = ShuntClient.getConfirmTicket();
			if (confirmTicket != lastConfirmTicket) {
				lastConfirmTicket = confirmTicket;
				confirmStartNanos = now;
			}
			final float confirmProgress = confirmStartNanos == Long.MIN_VALUE ? -1
					: ShuntAnimation.clamp01((now - confirmStartNanos) / (CONFIRM_DURATION * 1.0E9F));
			final boolean holdingConfirm = confirmProgress >= 0 && confirmProgress * CONFIRM_DURATION < CONFIRM_HOLD;

			// The list stays pinned while the confirmation flourish plays, then hands back to the badge.
			final boolean wantList = requestActive || (holdingConfirm && cachedList);
			mode.setTarget(wantList ? 1 : 0, now, MODE_SWITCH, ShuntAnimation.Easing.IN_OUT_CUBIC);
			final float modeValue = mode.update(now);

			drawBar(guiGraphics, client, presenceValue, modeValue, confirmProgress, now, x, y);
		} else {
			// Fully hidden: drop the leftover transition state so the next appearance unrolls from the badge,
			// not from whatever list happened to be on screen last time.
			mode.snap(0);
			confirmStartNanos = Long.MIN_VALUE;
			lastConfirmTicket = ShuntClient.getConfirmTicket();
			lastSelectedIndex = -1;
			lastRequestId = -1;
			cachedList = false;
		}

		drawToast(guiGraphics, client, now, x, y);
	}

	private static void drawBar(GuiGraphics guiGraphics, Minecraft client, float presenceValue, float modeValue, float confirmProgress, long now, int x, int y) {
		final float alpha = ShuntAnimation.clamp01(presenceValue * 1.35F);
		final int centerX = x + BAR_WIDTH / 2;
		final int halfWidth = Math.round(BAR_WIDTH / 2F * presenceValue);
		final int outerLeft = Math.max(x, centerX - halfWidth);
		final int outerRight = Math.min(x + BAR_WIDTH, Math.max(centerX + halfWidth, outerLeft + 1));

		// A sequential hand-off, not a cross-fade. Fading the badge and the list through each other leaves two
		// half-transparent text layers in the same pixels, and at no instant is either one readable; that is what
		// reads as flickering text and as motion with "drag". Each layer now owns the bar outright for half the
		// transition instead of both being permanently half-visible.
		final float badgePhase = ShuntAnimation.clamp01(modeValue / 0.42F);
		final float listPhase = ShuntAnimation.clamp01((modeValue - 0.42F) / 0.58F);

		guiGraphics.enableScissor(outerLeft, y, outerRight, y + BAR_HEIGHT);
		drawFrame(guiGraphics, x, y, BAR_WIDTH, BAR_HEIGHT, alpha);
		if (badgePhase < 1) {
			// The badge leaves downwards and is clipped away by the bar edge, so it never slides across the
			// countdown line along the top.
			drawBadge(guiGraphics, client, x, y, alpha * (1 - badgePhase), Math.round(12 * badgePhase));
		}
		guiGraphics.disableScissor();

		if (listPhase > 0) {
			drawList(guiGraphics, client, centerX, y, outerLeft, outerRight, alpha * listPhase, listPhase, Math.round(10 * (1 - listPhase)), confirmProgress, now);
		}

		// While the bar is still rolling open, mark the two moving edges so it reads as a scroll unrolling rather
		// than a rectangle that happens to be narrow.
		final float edgeAlpha = alpha * (1 - presenceValue);
		if (edgeAlpha > 0.02F) {
			final int edgeColor = color(COLOR_ACCENT, edgeAlpha);
			guiGraphics.fill(outerLeft, y, outerLeft + 2, y + BAR_HEIGHT, edgeColor);
			guiGraphics.fill(Math.max(outerRight - 2, outerLeft + 2), y, outerRight, y + BAR_HEIGHT, edgeColor);
		}
	}

	private static void drawBadge(GuiGraphics guiGraphics, Minecraft client, int x, int y, float alpha, int offsetY) {
		guiGraphics.fill(x + 1, y + 1 + offsetY, x + 3, y + BAR_HEIGHT - 1 + offsetY, color(COLOR_ACCENT, alpha));
		guiGraphics.drawString(client.font, cachedTitle, x + 6, y + 4 + offsetY, color(cachedWarning ? COLOR_ACCENT : COLOR_TEXT, alpha));
		guiGraphics.drawString(client.font, cachedSubtitle, x + 6, y + 13 + offsetY, color(COLOR_DIM, alpha));
	}

	private static void drawList(GuiGraphics guiGraphics, Minecraft client, int centerX, int y, int outerLeft, int outerRight, float alpha, float listPhase, int offsetY, float confirmProgress, long now) {
		final int count = cachedAngles.length;
		if (count == 0) {
			return;
		}

		// The GuiGraphics scissor is a stack, not an intersection: opening the list's wider rect inside the bar's
		// rect would replace it and let the list paint outside the still-rolling bar. Intersect the two by hand.
		final int listLeft = Math.max(outerLeft, centerX - BAR_WIDTH / 2 + 1);
		final int listRight = Math.min(outerRight, centerX + BAR_WIDTH / 2 - 1);
		if (listRight - listLeft < 1) {
			return;
		}

		// One pixel below the countdown line instead of sharing its edge, and the cards travel up into this
		// position from below, so they never cross that line on the way in.
		final int listTop = y + 3 + offsetY;
		final int selected = Math.max(0, Math.min(cachedSelected, count - 1));
		final float selectionPulse = selectionPulseStart == Long.MIN_VALUE ? 0
				: ShuntAnimation.Easing.OUT_CUBIC.apply(1 - ShuntAnimation.clamp01((now - selectionPulseStart) / (SELECTION_PULSE * 1.0E9F)));
		// A confirmed choice is expressed by what the list *keeps*, not by a shape drawn over it: the branches that
		// were not chosen leave, and the chosen one brightens where it already sits. Nothing is drawn at a new size
		// or a new position, so there is no object that can look like it appeared from nowhere or evaporated.
		final float lockPulse = confirmProgress < 0 ? 0 : ShuntAnimation.Easing.OUT_CUBIC.apply(1 - confirmProgress);
		final float discard = confirmProgress < 0 ? 0 : ShuntAnimation.Easing.OUT_CUBIC.apply(ShuntAnimation.clamp01(confirmProgress / 0.5F));

		guiGraphics.enableScissor(listLeft, y + 1, listRight, y + BAR_HEIGHT - 1);
		for (int i = 0; i < count; i++) {
			// Cards enter from the middle of the list outwards, so a three-way junction reads as one unfolding
			// element instead of three independent slides.
			final float stagger = Math.min(Math.min(i, count - 1 - i) * CARD_STAGGER, 0.45F);
			final float entry = ShuntAnimation.Easing.OUT_CUBIC.apply(ShuntAnimation.clamp01((listPhase - stagger) / 0.55F));
			if (entry <= 0.005F) {
				continue;
			}

			final boolean isSelected = i == selected;
			final float cardAlpha = isSelected ? alpha * entry : alpha * entry * (1 - discard);
			if (cardAlpha <= 0.01F) {
				continue;
			}

			// Rejected branches drift away from the centre as they fade, so the bar visibly ends up holding only
			// the branch that was taken.
			final int drift = isSelected ? 0 : Integer.signum(i - selected) * Math.round(16 * discard);
			final int itemX = centerX - ITEM_WIDTH / 2 + Math.round((i - scrollVisual) * (ITEM_WIDTH + ITEM_SPACING)) + drift;
			final int cardY = listTop - Math.round((1 - entry) * 5);

			guiGraphics.fill(itemX, cardY, itemX + ITEM_WIDTH, cardY + HIGHLIGHT_HEIGHT, color(isSelected ? COLOR_ITEM_SELECTED : COLOR_ITEM, cardAlpha));
			guiGraphics.fill(itemX, cardY, itemX + ITEM_WIDTH, cardY + 1, color(COLOR_ITEM_BORDER, cardAlpha));
			guiGraphics.fill(itemX, cardY + HIGHLIGHT_HEIGHT - 1, itemX + ITEM_WIDTH, cardY + HIGHLIGHT_HEIGHT, color(COLOR_ITEM_BORDER, cardAlpha));
			guiGraphics.fill(itemX, cardY, itemX + 1, cardY + HIGHLIGHT_HEIGHT, color(COLOR_ITEM_BORDER, cardAlpha));
			guiGraphics.fill(itemX + ITEM_WIDTH - 1, cardY, itemX + ITEM_WIDTH, cardY + HIGHLIGHT_HEIGHT, color(COLOR_ITEM_BORDER, cardAlpha));

			if (isSelected && lockPulse > 0.001F) {
				// The kept branch lights up in place: same rect, same text, only brightness changes.
				guiGraphics.fill(itemX, cardY, itemX + ITEM_WIDTH, cardY + HIGHLIGHT_HEIGHT, color(COLOR_ACCENT, cardAlpha * lockPulse * 0.45F));
			}

			drawDirectionArrow(guiGraphics, itemX + 6, cardY + 7, cachedAngles[i], color(isSelected ? COLOR_ACCENT : COLOR_ITEM_TEXT, cardAlpha));

			// The card is only 14 px tall, so the pop is capped: growing past 80% would push the second line out
			// of the card and over the bar background.
			final float textScale = Math.min(0.80F, TEXT_SCALE_PERCENT / 100F * (1 + 0.08F * (isSelected ? lockPulse + selectionPulse : 0)));
			drawSmallString(guiGraphics, client, ShuntClient.optionLabel(cachedAngles[i]).getString(), itemX + 14, cardY + 1, color(isSelected ? COLOR_TEXT : COLOR_ITEM_TEXT, cardAlpha), textScale);
			if (i < cachedSpeedLimits.length) {
				drawSmallString(guiGraphics, client, cachedSpeedLimits[i] + " km/h", itemX + 14, cardY + 7, color(COLOR_DIM, cardAlpha), textScale);
			}
		}
		guiGraphics.disableScissor();

		guiGraphics.enableScissor(outerLeft, y, outerRight, y + BAR_HEIGHT);

		for (int i = 0; i < FADE_WIDTH; i++) {
			final int fadeAlpha = (FADE_ALPHA * (FADE_WIDTH - i)) / FADE_WIDTH;
			final int fadeColor = color(COLOR_BACKGROUND, alpha * (fadeAlpha / 255F));
			guiGraphics.fill(centerX - BAR_WIDTH / 2 + 1 + i, y + 1, centerX - BAR_WIDTH / 2 + 2 + i, y + BAR_HEIGHT - 1, fadeColor);
			guiGraphics.fill(centerX + BAR_WIDTH / 2 - 2 - i, y + 1, centerX + BAR_WIDTH / 2 - 1 - i, y + BAR_HEIGHT - 1, fadeColor);
		}

		final int frameX = centerX - ITEM_WIDTH / 2 - 1;
		final int frameY = listTop - 1;
		final int frameWidth = ITEM_WIDTH + 2;
		final int frameHeight = HIGHLIGHT_HEIGHT + 2;
		final int frameColor = color(COLOR_ACCENT, alpha);
		guiGraphics.fill(frameX, frameY, frameX + frameWidth, frameY + 1, frameColor);
		guiGraphics.fill(frameX, frameY + frameHeight - 1, frameX + frameWidth, frameY + frameHeight, frameColor);
		guiGraphics.fill(frameX, frameY, frameX + 1, frameY + frameHeight, frameColor);
		guiGraphics.fill(frameX + frameWidth - 1, frameY, frameX + frameWidth, frameY + frameHeight, frameColor);

		if (lockPulse > 0.01F) {
			// The bar's own border answers the command, so the acknowledgement lands on the control the player is
			// already looking at instead of on a separate object floating inside it.
			final int flash = color(COLOR_ACCENT, lockPulse * 0.85F);
			guiGraphics.fill(outerLeft, y, outerRight, y + 1, flash);
			guiGraphics.fill(outerLeft, y + BAR_HEIGHT - 1, outerRight, y + BAR_HEIGHT, flash);
			guiGraphics.fill(outerLeft, y, outerLeft + 1, y + BAR_HEIGHT, flash);
			guiGraphics.fill(outerRight - 1, y, outerRight, y + BAR_HEIGHT, flash);
		}

		final int dotsWidth = count * 5;
		for (int i = 0; i < count; i++) {
			guiGraphics.fill(centerX - dotsWidth / 2 + i * 5, y + BAR_HEIGHT - 3, centerX - dotsWidth / 2 + i * 5 + 3, y + BAR_HEIGHT - 1, color(i == selected ? COLOR_ACCENT : COLOR_BORDER, alpha));
		}

		final int barX = centerX - BAR_WIDTH / 2;
		final float speed = renderTrain == null ? 0 : renderTrain.getSpeed();
		final float remainingTicks = speed > 0.01F ? ShuntClient.getRemainingDistance(renderTrain) / speed : COUNTDOWN_TICKS;
		final float progression = renderTrain == null ? 1 : ShuntClient.getProgress(renderTrain);
		guiGraphics.fill(barX + 1, y, barX + 1 + Math.round((BAR_WIDTH - 2) * progression), y + 1, color(remainingTicks * 20 < 1500 ? COLOR_DANGER : COLOR_ACCENT, alpha));

		guiGraphics.disableScissor();
	}

	private static void drawToast(GuiGraphics guiGraphics, Minecraft client, long now, int x, int y) {
		final Component toast = ShuntClient.getToast();
		if (toast == null) {
			cachedToastText = null;
			return;
		}

		final String text = toast.getString();
		if (!text.equals(cachedToastText)) {
			cachedToastText = text;
			toastStartNanos = now;
		}

		final float enter = ShuntAnimation.Easing.OUT_CUBIC.apply(ShuntAnimation.clamp01((now - toastStartNanos) / (TOAST_IN * 1.0E9F)));
		final float leave = ShuntAnimation.clamp01(ShuntClient.getToastRemainingMillis() / (TOAST_OUT * 1000F));
		final float alpha = ShuntAnimation.clamp01(Math.min(enter, leave));
		if (alpha <= 0.01F) {
			return;
		}

		final int width = client.font.width(text) + 8;
		final int maxX = guiGraphics.guiWidth() - width - 4;
		final int toastX = Math.max(4, Math.min(x + (BAR_WIDTH - width) / 2, maxX));
		final int toastY = y - 14 - Math.round((1 - enter) * 6);
		guiGraphics.fill(toastX, toastY, toastX + width, toastY + 12, color(COLOR_BACKGROUND, alpha));
		guiGraphics.fill(toastX, toastY, toastX + 1, toastY + 12, color(COLOR_ACCENT, alpha));
		guiGraphics.drawString(client.font, text, toastX + 4, toastY + 2, color(COLOR_TEXT, alpha));
	}

	private static void captureBadge(LocalPlayer player, TrainClient train) {
		final ShuntState state = ShuntState.fromOrdinal(train.getShuntState());
		final int speedKmh = Math.round(Math.abs(train.getSpeed()) * 20 * 3.6F);
		final boolean hasControl = train.isShuntOwner(player.getUUID()) || state == ShuntState.FROZEN;
		final boolean lockVacant = !train.hasShuntOwner();
		final long frozenSeconds = ShuntClient.getFrozenTrainId() == train.id ? (ShuntClient.getFrozenRemainingMillis() + 999) / 1000 : -1;

		if (state.ordinal() == cachedBadgeState && speedKmh == cachedBadgeSpeed && hasControl == cachedBadgeControl
				&& lockVacant == cachedBadgeLockVacant && frozenSeconds == cachedBadgeFrozenSeconds) {
			// Translating and building two strings every frame is a needless allocation in something that runs at
			// the frame rate; only these five inputs can actually change what is on screen.
			return;
		}
		cachedBadgeState = state.ordinal();
		cachedBadgeSpeed = speedKmh;
		cachedBadgeControl = hasControl;
		cachedBadgeLockVacant = lockVacant;
		cachedBadgeFrozenSeconds = frozenSeconds;
		cachedWarning = state == ShuntState.HELD || state == ShuntState.FROZEN;

		final Component title;
		final Component subtitle;
		switch (state) {
			case FROZEN:
				title = Text.translatable("gui.mtr.shunt_frozen");
				subtitle = frozenSeconds >= 0
						? Text.translatable("gui.mtr.shunt_frozen_countdown", String.format(Locale.US, "%d:%02d", frozenSeconds / 60, frozenSeconds % 60), keyName(KeyMappings.SHUNT_TOGGLE))
						: Text.translatable("gui.mtr.shunt_frozen_waiting", keyName(KeyMappings.SHUNT_TOGGLE));
				break;
			case HELD:
				title = Text.translatable("gui.mtr.shunt_held");
				subtitle = Text.translatable("gui.mtr.shunt_held_hint", keyName(KeyMappings.SHUNT_REVERSE));
				break;
			default:
				title = Text.translatable("gui.mtr.shunt_badge", speedKmh);
				subtitle = speedKmh == 0
						? Text.translatable("gui.mtr.shunt_hint_stopped", keyName(KeyMappings.TRAIN_TOGGLE_DOORS), keyName(KeyMappings.SHUNT_TOGGLE), keyName(KeyMappings.SHUNT_REVERSE))
						: Text.translatable("gui.mtr.shunt_hint", keyName(KeyMappings.SHUNT_TOGGLE), keyName(KeyMappings.SHUNT_REVERSE));
				break;
		}

		cachedTitle = title.getString();
		if (hasControl) {
			cachedSubtitle = subtitle.getString();
		} else if (!lockVacant) {
			cachedSubtitle = Text.translatable("gui.mtr.shunt_no_control").getString();
		} else {
			cachedSubtitle = Text.translatable("gui.mtr.shunt_takeover_hint", keyName(KeyMappings.SHUNT_TOGGLE)).getString();
		}
	}

	private static void captureList() {
		final float[] angles = ShuntClient.getAngles();
		final int[] speedLimits = ShuntClient.getSpeedLimits();

		if (cachedAngles.length != angles.length) {
			cachedAngles = new float[angles.length];
		}
		if (cachedSpeedLimits.length != speedLimits.length) {
			cachedSpeedLimits = new int[speedLimits.length];
		}
		System.arraycopy(angles, 0, cachedAngles, 0, angles.length);
		System.arraycopy(speedLimits, 0, cachedSpeedLimits, 0, speedLimits.length);
		cachedSelected = ShuntClient.getSelectedIndex();
		cachedList = angles.length > 0;
	}

	private static void drawSmallString(GuiGraphics guiGraphics, Minecraft client, String text, int x, int y, int color, float scale) {
		guiGraphics.pose().pushPose();
		guiGraphics.pose().translate(x, y, 0);
		guiGraphics.pose().scale(scale, scale, 1);
		guiGraphics.drawString(client.font, text, 0, 0, color, false);
		guiGraphics.pose().popPose();
	}

	private static void drawDirectionArrow(GuiGraphics guiGraphics, int centerX, int centerY, float angleDegrees, int color) {
		final int direction = angleDegrees < -11 ? -1 : angleDegrees > 11 ? 1 : 0;
		for (int i = 0; i < 5; i++) {
			final int half = i / 2;
			if (direction < 0) {
				guiGraphics.fill(centerX - 3 + i, centerY - half, centerX - 2 + i, centerY + half + 1, color);
			} else if (direction > 0) {
				guiGraphics.fill(centerX + 2 - i, centerY - half, centerX + 3 - i, centerY + half + 1, color);
			} else {
				guiGraphics.fill(centerX - half, centerY - 3 + i, centerX + half + 1, centerY - 2 + i, color);
			}
		}
	}

	private static void drawFrame(GuiGraphics guiGraphics, int x, int y, int width, int height, float alpha) {
		guiGraphics.fill(x, y, x + width, y + height, color(COLOR_BACKGROUND, alpha));
		guiGraphics.fill(x, y, x + width, y + 1, color(COLOR_BORDER, alpha));
		guiGraphics.fill(x, y + height - 1, x + width, y + height, color(COLOR_BORDER, alpha));
		guiGraphics.fill(x, y, x + 1, y + height, color(COLOR_BORDER, alpha));
		guiGraphics.fill(x + width - 1, y, x + width, y + height, color(COLOR_BORDER, alpha));
	}

	private static int color(int argb, float alpha) {
		final int a = Math.round(((argb >>> 24) & 0xFF) * ShuntAnimation.clamp01(alpha));
		return (a << 24) | (argb & 0xFFFFFF);
	}

	private static String keyName(KeyMapping keyMapping) {
		return keyMapping.getTranslatedKeyMessage().getString();
	}
}
