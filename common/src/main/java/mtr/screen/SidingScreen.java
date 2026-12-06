package mtr.screen;

import com.google.gson.JsonObject;
import mtr.Icons;
import mtr.Patreon;
import mtr.client.AnteCompat;
import mtr.client.ClientData;
import mtr.client.IDrawing;
import mtr.client.TrainClientRegistry;
import mtr.client.TrainProperties;
import mtr.data.NameColorDataBase;
import mtr.data.RailType;
import mtr.data.RailwayData;
import mtr.data.Siding;
import mtr.data.Train;
import mtr.data.TrainType;
import mtr.data.TransportMode;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import mtr.packet.IPacket;
import mtr.packet.PacketTrainDataGuiClient;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public class SidingScreen extends SavedRailScreenBase<Siding> implements Icons {

	private boolean isSelectingTrain;
	private final float oldAcceleration;
	private final float oldDeceleration;
	private final boolean oldIsManual;
	private final int oldMaxManualSpeed;
	private final int oldDwellTime;

	private final TransportMode transportMode;
	private final Button buttonSelectTrain;
	private final DashboardList availableTrainsList;
	private final WidgetBetterCheckbox buttonUnlimitedTrains;
	private final WidgetBetterTextField textFieldMaxTrains;
	private final WidgetBetterTextField textFieldAcceleration;
	private final WidgetBetterTextField textFieldDeceleration;
	private final WidgetBetterTextField textFieldMaxVehicleSpeed;
	private final WidgetBetterCheckbox buttonIsManual;
	private final WidgetBetterCheckbox buttonShuntMode;
	private final WidgetBetterCheckbox buttonShuntIgnoreOneWay;
	private final WidgetBetterCheckbox buttonPredictiveBraking;
	private final WidgetBetterCheckbox buttonDelayedAcceleration;
	private final WidgetShorterSlider sliderMaxManualSpeed;

	private static final Component SELECTED_TRAIN_TEXT = Text.translatable("gui.mtr.selected_vehicle");
	private static final Component MAX_TRAINS_TEXT = Text.translatable("gui.mtr.max_vehicles");
	private static final Component ACCELERATION_CONSTANT_TEXT = Text.translatable("gui.mtr.acceleration");
	private static final Component DECELERATION_CONSTANT_TEXT = Text.translatable("gui.mtr.deceleration");
	private static final Component MANUAL_TO_AUTOMATIC_TIME = Text.translatable("gui.mtr.manual_to_automatic_time");
	private static final Component PREDICTIVE_BRAKING_TEXT = Text.translatable("gui.mtr.predictive_braking");
	private static final Component MAX_MANUAL_SPEED = Text.translatable("gui.mtr.max_manual_speed");
	private static final Component MAX_VEHICLE_SPEED_TEXT = Text.translatable("gui.mtr.max_vehicle_speed");
	private static final Component MAX_VEHICLE_SPEED_HINT = Text.translatable("gui.mtr.max_vehicle_speed_hint");
	private static final int MAX_TRAINS_TEXT_LENGTH = 3;
	private static final int MAX_TRAINS_WIDTH = 80;
	private static final int DESCRIPTION_WIDTH = 160;
	private static final int SLIDER_SCALE = 1000;
	private static final int MAX_VEHICLE_SPEED_TEXT_LENGTH = 4;
	private static final int MAX_VEHICLE_SPEED_FIELD_WIDTH = 60;
	private static final float ACCELERATION_UNIT_CONVERSION_1 = 20 * 20; // m/tick^2 to m/s^2
	private static final float ACCELERATION_UNIT_CONVERSION_2 = ACCELERATION_UNIT_CONVERSION_1 * 3.6F; // m/tick^2 to km/h/s
	/** Room for the two labels above the acceleration/deceleration row, taken from the rows below it. */
	private static final int ACCELERATION_BLOCK_EXTRA_HEIGHT = 6;
	/** The two rate fields sit in one row, so they are shorter than a normal text field to leave room for their labels. */
	private static final int ACCELERATION_FIELD_HEIGHT = 16;
	private static final int ACCELERATION_FIELD_GAP = SQUARE_SIZE / 2;
	private static final int MIN_ACCELERATION_FIELD_WIDTH = 40;
	private static final Map<String, String> WIKIPEDIA_ARTICLES = new HashMap<>();

	public SidingScreen(Siding siding, TransportMode transportMode, DashboardScreen dashboardScreen) {
		super(siding, transportMode, dashboardScreen, SELECTED_TRAIN_TEXT, MAX_TRAINS_TEXT, ACCELERATION_CONSTANT_TEXT, MANUAL_TO_AUTOMATIC_TIME, MAX_MANUAL_SPEED);
		this.transportMode = transportMode;
		buttonSelectTrain = UtilitiesClient.newButton(button -> onSelectingTrain());
		availableTrainsList = new DashboardList(null, null, null, null, this::onAdd, null, null, () -> ClientData.TRAINS_SEARCH, text -> ClientData.TRAINS_SEARCH = text);
		textFieldMaxTrains = new WidgetBetterTextField(WidgetBetterTextField.TextFieldFilter.POSITIVE_INTEGER, "", MAX_TRAINS_TEXT_LENGTH);
		textFieldAcceleration = new WidgetBetterTextField(WidgetBetterTextField.TextFieldFilter.POSITIVE_FLOAT,
				Text.translatable("gui.mtr.acceleration").getString(), 8);
		textFieldDeceleration = new WidgetBetterTextField(WidgetBetterTextField.TextFieldFilter.POSITIVE_FLOAT,
				Text.translatable("gui.mtr.deceleration").getString(), 8);
		// An empty field means "no limit", which is what the hint inside the box says.
		textFieldMaxVehicleSpeed = new WidgetBetterTextField(WidgetBetterTextField.TextFieldFilter.POSITIVE_INTEGER,
				MAX_VEHICLE_SPEED_HINT.getString(), MAX_VEHICLE_SPEED_TEXT_LENGTH);
		buttonIsManual = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.is_manual"), checked -> {
			if (checked && !textFieldMaxTrains.getValue().equals("1")) {
				textFieldMaxTrains.setValue("1");
			}
			setIsSelectingTrain(false);
		});
		buttonPredictiveBraking = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.predictive_braking"), checked -> setIsSelectingTrain(false));
		buttonShuntMode = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.shunt_mode"), checked -> {
			layoutShuntRow();
			setIsSelectingTrain(false);
		});
		buttonShuntIgnoreOneWay = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.shunt_ignore_one_way"), checked -> setIsSelectingTrain(false));
		buttonDelayedAcceleration = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.delayed_acceleration"), checked -> setIsSelectingTrain(false));
		sliderMaxManualSpeed = new WidgetShorterSlider(0, MAX_TRAINS_WIDTH, RailType.DIAMOND.ordinal(), this::speedSliderFormatter, null);
		buttonUnlimitedTrains = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.unlimited_vehicles"), checked -> {
			if (checked) {
				buttonIsManual.setChecked(false);
			}
			if (checked && !textFieldMaxTrains.getValue().isEmpty()) {
				textFieldMaxTrains.setValue("");
			} else if (!checked && textFieldMaxTrains.getValue().isEmpty()) {
				textFieldMaxTrains.setValue("1");
			}
			setIsSelectingTrain(false);
		});
		oldAcceleration = savedRailBase.getAccelerationConstant();
		oldDeceleration = savedRailBase.getDecelerationConstant();
		oldIsManual = savedRailBase.getIsManual();
		oldMaxManualSpeed = savedRailBase.getMaxManualSpeed();
		oldDwellTime = savedRailBase.getDwellTime();
	}

	@Override
	protected void init() {
		super.init();

		IDrawing.setPositionAndWidth(buttonSelectTrain, SQUARE_SIZE + textWidth, SQUARE_SIZE * 2 + TEXT_FIELD_PADDING, width - textWidth - SQUARE_SIZE * 2);
		IDrawing.setPositionAndWidth(buttonUnlimitedTrains, SQUARE_SIZE + textWidth + MAX_TRAINS_WIDTH + TEXT_FIELD_PADDING + TEXT_FIELD_PADDING, SQUARE_SIZE * 3 + TEXT_FIELD_PADDING * 3 / 2, width - textWidth - SQUARE_SIZE * 2);

		addDrawableChild(buttonSelectTrain);

		availableTrainsList.y = SQUARE_SIZE;
		availableTrainsList.height = height - SQUARE_SIZE * 2;
		availableTrainsList.width = width - DESCRIPTION_WIDTH - SQUARE_SIZE * 3;
		availableTrainsList.init(this::addDrawableChild);

		buttonIsManual.setChecked(savedRailBase.getIsManual());
		buttonUnlimitedTrains.setChecked(savedRailBase.getUnlimitedTrains());

		IDrawing.setPositionAndWidth(textFieldMaxTrains, SQUARE_SIZE + textWidth + TEXT_FIELD_PADDING / 2, SQUARE_SIZE * 3 + TEXT_FIELD_PADDING * 3 / 2, MAX_TRAINS_WIDTH - TEXT_FIELD_PADDING);
		textFieldMaxTrains.setValue(savedRailBase.getUnlimitedTrains() ? "" : String.valueOf(savedRailBase.getMaxTrains() + 1));
		textFieldMaxTrains.setResponder(text -> {
			buttonUnlimitedTrains.setChecked(text.isEmpty());
			if (!text.equals("1")) {
				buttonIsManual.setChecked(false);
			}
			setIsSelectingTrain(false);
		});

		IDrawing.setPositionAndWidth(textFieldAcceleration, accelerationFieldX(), accelerationFieldY(), accelerationFieldWidth());
		textFieldAcceleration.setFieldHeight(ACCELERATION_FIELD_HEIGHT);
		textFieldAcceleration.setValue(formatAcceleration(savedRailBase.getAccelerationConstant()));
		textFieldAcceleration.setResponder(text -> setIsSelectingTrain(false));

		IDrawing.setPositionAndWidth(textFieldDeceleration, decelerationFieldX(), accelerationFieldY(), accelerationFieldWidth());
		textFieldDeceleration.setFieldHeight(ACCELERATION_FIELD_HEIGHT);
		textFieldDeceleration.setValue(formatAcceleration(savedRailBase.getDecelerationConstant()));
		textFieldDeceleration.setResponder(text -> setIsSelectingTrain(false));

		final int checkboxY = checkboxRowY();
		final int predictiveBrakingRight = SQUARE_SIZE + 24 + font.width(PREDICTIVE_BRAKING_TEXT) + TEXT_PADDING;
		IDrawing.setPositionAndWidth(buttonPredictiveBraking, SQUARE_SIZE, checkboxY, predictiveBrakingRight - SQUARE_SIZE);
		buttonPredictiveBraking.setChecked(savedRailBase.getEnablePredictiveBraking());

		// The vehicle speed limit takes the right end of the same row: its label, then its field. The delayed
		// acceleration checkbox keeps everything in between.
		final int delayedAccelerationRight = vehicleSpeedLabelX() - TEXT_PADDING;
		IDrawing.setPositionAndWidth(buttonDelayedAcceleration, predictiveBrakingRight, checkboxY, Math.max(60, delayedAccelerationRight - predictiveBrakingRight));
		buttonDelayedAcceleration.setChecked(savedRailBase.getEnableDelayedAcceleration());

		IDrawing.setPositionAndWidth(textFieldMaxVehicleSpeed, vehicleSpeedFieldX(), checkboxY, MAX_VEHICLE_SPEED_FIELD_WIDTH);
		final int maxVehicleSpeed = savedRailBase.getMaxVehicleSpeed();
		// An empty value is the "no limit" state; setting it also makes the widget show its hint when empty.
		textFieldMaxVehicleSpeed.setValue(maxVehicleSpeed > 0 ? String.valueOf(maxVehicleSpeed) : "");
		textFieldMaxVehicleSpeed.setResponder(text -> setIsSelectingTrain(false));

		IDrawing.setPositionAndWidth(buttonIsManual, SQUARE_SIZE, SQUARE_SIZE * 6 + TEXT_FIELD_PADDING * 2 + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT, width - textWidth - SQUARE_SIZE * 2);
		buttonShuntMode.setChecked(savedRailBase.getShuntMode());
		buttonShuntIgnoreOneWay.setChecked(savedRailBase.getShuntIgnoreOneWay());
		layoutShuntRow();

		UtilitiesClient.setWidgetX(sliderMaxManualSpeed, SQUARE_SIZE + textWidth);
		UtilitiesClient.setWidgetY(sliderMaxManualSpeed, SQUARE_SIZE * 7 + TEXT_FIELD_PADDING * 2 + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT);
		sliderMaxManualSpeed.setHeight(SQUARE_SIZE);
		sliderMaxManualSpeed.setValue(savedRailBase.getMaxManualSpeed());

		UtilitiesClient.setWidgetY(sliderDwellTimeMin, SQUARE_SIZE * 8 + TEXT_FIELD_PADDING * 2 + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT);
		UtilitiesClient.setWidgetY(sliderDwellTimeSec, SQUARE_SIZE * 17 / 2 + TEXT_FIELD_PADDING * 2 + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT);

		setIsSelectingTrain(false);

		if (showScheduleControls) {
			addDrawableChild(buttonUnlimitedTrains);
			addDrawableChild(textFieldMaxTrains);
			addDrawableChild(textFieldAcceleration);
			addDrawableChild(textFieldDeceleration);
			addDrawableChild(buttonPredictiveBraking);
			addDrawableChild(buttonDelayedAcceleration);
			addDrawableChild(textFieldMaxVehicleSpeed);
			addDrawableChild(buttonIsManual);
			addDrawableChild(buttonShuntMode);
			addDrawableChild(buttonShuntIgnoreOneWay);
			addDrawableChild(sliderMaxManualSpeed);
		}
	}

	@Override
	public void tick() {
		super.tick();
		availableTrainsList.tick();
		textFieldMaxTrains.tick();
		textFieldAcceleration.tick();
		textFieldDeceleration.tick();
		textFieldMaxVehicleSpeed.tick();
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
		super.render(guiGraphics, mouseX, mouseY, delta);
		if (!isSelectingTrain) {
			guiGraphics.drawString(font, SELECTED_TRAIN_TEXT, SQUARE_SIZE, SQUARE_SIZE * 2 + TEXT_FIELD_PADDING + TEXT_PADDING, ARGB_WHITE);
			if (showScheduleControls) {
				guiGraphics.drawString(font, MAX_TRAINS_TEXT, SQUARE_SIZE, SQUARE_SIZE * 3 + TEXT_FIELD_PADDING * 3 / 2 + TEXT_PADDING, ARGB_WHITE);
				// The two rates share one row, so each gets its own label directly above its field instead of
				// the single left-hand label the other rows use.
				guiGraphics.drawString(font, ACCELERATION_CONSTANT_TEXT, accelerationFieldX(), accelerationLabelY(), ARGB_WHITE);
				guiGraphics.drawString(font, DECELERATION_CONSTANT_TEXT, decelerationFieldX(), accelerationLabelY(), ARGB_WHITE);
				// The label of the vehicle speed limit sits outside its field, on the left of it.
				guiGraphics.drawString(font, MAX_VEHICLE_SPEED_TEXT, vehicleSpeedLabelX(), checkboxRowY() + (SQUARE_SIZE - TEXT_HEIGHT) / 2, ARGB_WHITE);
				if (buttonIsManual.selected()) {
					if (!buttonShuntMode.selected()) {
						guiGraphics.drawString(font, MAX_MANUAL_SPEED, SQUARE_SIZE, SQUARE_SIZE * 7 + TEXT_FIELD_PADDING * 2 + TEXT_PADDING + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT, ARGB_WHITE);
					}
					guiGraphics.drawString(font, MANUAL_TO_AUTOMATIC_TIME, SQUARE_SIZE, SQUARE_SIZE * 8 + TEXT_FIELD_PADDING * 2 + TEXT_PADDING + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT, ARGB_WHITE);
				}
			}
		} else {
			final int index = availableTrainsList.getHoverItemIndex();
			if (index >= 0) {
				final TrainProperties properties = TrainClientRegistry.getTrainProperties(transportMode, index);
				final int spacing = TrainType.getSpacing(properties.baseTrainType);
				final int cars = (int) Math.floor(savedRailBase.railLength / spacing);
				int y = SQUARE_SIZE;
				y = drawWrappedText(guiGraphics, properties.name, y, ARGB_WHITE);
				y = drawWrappedText(guiGraphics, Text.translatable("gui.mtr.vehicle_length", spacing - 1), y, ARGB_WHITE);
				y = drawWrappedText(guiGraphics, Text.translatable("gui.mtr.cars_to_spawn", (cars == 0 ? WARNING + " " : "") + Math.min(cars, savedRailBase.transportMode.maxLength)), y, ARGB_WHITE);
				if (properties.description != null) {
					for (final String text : properties.description.split("[|\n]")) {
						y = drawWrappedText(guiGraphics, Text.literal(text), y, ARGB_LIGHT_GRAY);
					}
				}
				if (properties.wikipediaArticle != null) {
					final String fullText = fetchWikipediaArticle(properties.wikipediaArticle);
					for (final String text : fullText.split("\n")) {
						y = drawWrappedText(guiGraphics, Text.literal(text), y, ARGB_LIGHT_GRAY);
					}
				}
			}
		}
	}

	@Override
	public void onClose() {
		int maxTrains;
		try {
			maxTrains = Math.max(0, Integer.parseInt(textFieldMaxTrains.getValue()) - 1);
		} catch (Exception ignored) {
			maxTrains = 0;
		}
		float accelerationConstant;
		try {
			accelerationConstant = parseAcceleration(textFieldAcceleration.getValue());
		} catch (Exception ignored) {
			accelerationConstant = Train.ACCELERATION_DEFAULT;
		}
		float decelerationConstant;
		try {
			decelerationConstant = parseAcceleration(textFieldDeceleration.getValue());
		} catch (Exception ignored) {
			// An unusable braking field must never silently fall back to the global default: it keeps the
			// same rate as the acceleration field, which is the old single-value behaviour.
			decelerationConstant = accelerationConstant;
		}
		final boolean isManual = buttonIsManual.selected();
		final boolean enablePredictiveBraking = buttonPredictiveBraking.selected();
		final boolean enableDelayedAcceleration = buttonDelayedAcceleration.selected();
		final int maxManualSpeed = sliderMaxManualSpeed.getIntValue();
		// An empty box, or one holding something unparseable, means "no vehicle limit"; the value is clamped to
		// the range the model accepts here as well, so an unchanged setting is recognised as unchanged below.
		int maxVehicleSpeed;
		try {
			maxVehicleSpeed = Math.min(Train.MAX_VEHICLE_SPEED, Math.max(0, Integer.parseInt(textFieldMaxVehicleSpeed.getValue().trim())));
		} catch (Exception ignored) {
			maxVehicleSpeed = 0;
		}
		final int minutes = sliderDwellTimeMin.getIntValue();
		final float second = sliderDwellTimeSec.getIntValue() / 2F;
		final int dwellTime = (int) ((second + minutes * SECONDS_PER_MINUTE) * 2);
		savedRailBase.setEnablePredictiveBraking(enablePredictiveBraking);
		savedRailBase.setEnableDelayedAcceleration(enableDelayedAcceleration);
		// MTR-34's SidingScreenMixin injects at the pre-split setUnlimitedTrains signature on this exact call
		// site (it stores its own speed-limit / braking settings before the call). Keep that call shape alive;
		// it is idempotent, because the modern call right below writes the final values, and it clears no trains.
		if (AnteCompat.isMtr34()) {
			savedRailBase.setUnlimitedTrains(buttonUnlimitedTrains.selected(), maxTrains, isManual, maxManualSpeed, accelerationConstant, dwellTime, false, packet -> PacketTrainDataGuiClient.sendUpdate(getPacketIdentifier(), packet));
		}
		savedRailBase.setUnlimitedTrains(buttonUnlimitedTrains.selected(), maxTrains, isManual, maxManualSpeed, enablePredictiveBraking, accelerationConstant, decelerationConstant, dwellTime, oldAcceleration != accelerationConstant || oldDeceleration != decelerationConstant || oldIsManual != isManual || oldMaxManualSpeed != maxManualSpeed || oldDwellTime != dwellTime, packet -> PacketTrainDataGuiClient.sendUpdate(getPacketIdentifier(), packet));
		// Its own update key, so the two setUnlimitedTrains call shapes above keep their old payloads intact and
		// an addon that writes them can never clear the vehicle limit this screen just set. Only sent when it
		// actually changed, so simply opening and closing the screen changes nothing and logs nothing.
		if (maxVehicleSpeed != savedRailBase.getMaxVehicleSpeed()) {
			savedRailBase.setMaxVehicleSpeed(maxVehicleSpeed, packet -> PacketTrainDataGuiClient.sendUpdate(getPacketIdentifier(), packet));
		}
		final boolean shuntMode = buttonIsManual.selected() && buttonShuntMode.selected();
		if (shuntMode != savedRailBase.getShuntMode()) {
			savedRailBase.setShuntMode(shuntMode, packet -> PacketTrainDataGuiClient.sendUpdate(getPacketIdentifier(), packet));
		}
		// The override is only reachable while shunting is enabled, but its last state is kept rather than
		// gated on the checkbox: turning shunting off and on again must not silently drop the choice.
		final boolean shuntIgnoreOneWay = buttonShuntIgnoreOneWay.selected();
		if (shuntIgnoreOneWay != savedRailBase.getShuntIgnoreOneWay()) {
			savedRailBase.setShuntIgnoreOneWay(shuntIgnoreOneWay, packet -> PacketTrainDataGuiClient.sendUpdate(getPacketIdentifier(), packet));
		}
		super.onClose();
	}

	/**
	 * Converts one of the two rate fields from m/s² into blocks per tick squared, clamped to the range the
	 * model accepts and rounded to the precision it stores. Both fields go through the same conversion, so
	 * their displayed values and their stored values can never drift apart.
	 */
	private static float parseAcceleration(String text) {
		final double valueMptick2 = Float.parseFloat(text) / ACCELERATION_UNIT_CONVERSION_1;
		final double clamped = Mth.clamp(valueMptick2, Train.MIN_ACCELERATION, Train.MAX_ACCELERATION);
		final long factor = (long) Math.pow(10, Train.ACCELERATION_DECIMAL_PLACES);
		return (float) (Math.round(clamped * factor) / (double) factor);
	}

	private static String formatAcceleration(float accelerationConstant) {
		// A fixed locale, because the field only accepts a '.' decimal point and the text is written back out
		// as the stored value on every reopen.
		return String.format(Locale.US, "%.3f", accelerationConstant * ACCELERATION_UNIT_CONVERSION_1);
	}

	/**
	 * Left edge of the acceleration field in the shared rate row.
	 * <p>
	 * This row uses the whole width, including the label column the other rows leave free, because both of
	 * its labels are drawn directly above their own field. That keeps two usable input boxes and their
	 * labels inside the screen even when a translation spells the labels out in full.
	 */
	private int accelerationFieldX() {
		return SQUARE_SIZE;
	}

	/** Both fields are the same width; they split the row with a gap between them. */
	private int accelerationFieldWidth() {
		return Math.max(MIN_ACCELERATION_FIELD_WIDTH, (width - SQUARE_SIZE * 2 - ACCELERATION_FIELD_GAP) / 2);
	}

	private int decelerationFieldX() {
		return accelerationFieldX() + accelerationFieldWidth() + ACCELERATION_FIELD_GAP;
	}

	/** Top of the label line that sits directly above the two rate fields. */
	private static int accelerationLabelY() {
		return SQUARE_SIZE * 4 + TEXT_FIELD_PADDING * 2;
	}

	/** Top of the two rate fields; the label line occupies the space above them. */
	private static int accelerationFieldY() {
		return accelerationLabelY() + TEXT_HEIGHT;
	}

	/** Top of the row that holds the two braking checkboxes and the vehicle speed limit. */
	private static int checkboxRowY() {
		return SQUARE_SIZE * 5 + TEXT_FIELD_PADDING * 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT;
	}

	/** Left edge of the vehicle speed limit field, which is anchored to the right end of its row. */
	private int vehicleSpeedFieldX() {
		return width - SQUARE_SIZE - MAX_VEHICLE_SPEED_FIELD_WIDTH;
	}

	/** Left edge of the "vehicle speed limit" label, which sits outside the field on its left. */
	private int vehicleSpeedLabelX() {
		return vehicleSpeedFieldX() - TEXT_PADDING - font.width(MAX_VEHICLE_SPEED_TEXT);
	}

	@Override
	public void mouseMoved(double mouseX, double mouseY) {
		availableTrainsList.mouseMoved(mouseX, mouseY);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		availableTrainsList.mouseScrolled(mouseX, mouseY, amount);
		return super.mouseScrolled(mouseX, mouseY, amount);
	}

	@Override
	protected boolean shouldRenderExtra() {
		return isSelectingTrain;
	}

	@Override
	protected void renderExtra(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
		availableTrainsList.render(guiGraphics, font);
	}

	@Override
	protected String getNumberStringKey() {
		return "gui.mtr.siding_number";
	}

	@Override
	protected ResourceLocation getPacketIdentifier() {
		return PACKET_UPDATE_SIDING;
	}

	private void onSelectingTrain() {
		final List<TrainForList> trainsForListTemp = new ArrayList<>();
		final List<TrainForList> trainsForListUnavailable = new ArrayList<>();

		TrainClientRegistry.forEach(transportMode, (id, trainProperties) -> {
			final TrainForList trainForList = new TrainForList(savedRailBase, id, trainProperties);
			(trainForList.isAvailable ? trainsForListTemp : trainsForListUnavailable).add(trainForList);
		});

		trainsForListTemp.addAll(trainsForListUnavailable);
		availableTrainsList.setData(trainsForListTemp, false, false, false, false, true, false);
		setIsSelectingTrain(true);
	}

	/** Top of the manual-driving / shunting row, which swaps its contents when shunting is enabled. */
	private static int shuntRowY() {
		return SQUARE_SIZE * 7 + TEXT_FIELD_PADDING * 2 + 2 + ACCELERATION_BLOCK_EXTRA_HEIGHT;
	}

	/**
	 * Positions the two shunting checkboxes. They share the row the manual speed slider occupies, because
	 * that slider and its label are hidden exactly when shunting is enabled; splitting the row keeps both
	 * labels readable whatever length a translation gives them.
	 */
	private void layoutShuntRow() {
		final int y = shuntRowY();

		if (buttonShuntMode.selected()) {
			// Nothing else is on this row while shunting, so both options may use all of it.
			final int fullWidth = Math.max(160, width - SQUARE_SIZE * 2);
			final int half = (fullWidth - TEXT_FIELD_PADDING) / 2;
			IDrawing.setPositionAndWidth(buttonShuntMode, SQUARE_SIZE, y, half);
			IDrawing.setPositionAndWidth(buttonShuntIgnoreOneWay, SQUARE_SIZE + half + TEXT_FIELD_PADDING, y, fullWidth - half - TEXT_FIELD_PADDING);
		} else {
			final int start = SQUARE_SIZE + textWidth + MAX_TRAINS_WIDTH + TEXT_FIELD_PADDING;
			final int fullWidth = Math.max(80, width - textWidth - MAX_TRAINS_WIDTH - SQUARE_SIZE * 2 - TEXT_FIELD_PADDING);
			IDrawing.setPositionAndWidth(buttonShuntMode, start, y, fullWidth);
			// Hidden in this state, but kept inside the panel so it never reports a hit box off-screen.
			IDrawing.setPositionAndWidth(buttonShuntIgnoreOneWay, start, y, fullWidth);
		}
	}

	private void setIsSelectingTrain(boolean isSelectingTrain) {
		this.isSelectingTrain = isSelectingTrain;
		buttonSelectTrain.visible = !isSelectingTrain;
		buttonUnlimitedTrains.visible = !isSelectingTrain;
		textFieldMaxTrains.visible = !isSelectingTrain;
		textFieldAcceleration.visible = !isSelectingTrain;
		textFieldDeceleration.visible = !isSelectingTrain;
		buttonIsManual.visible = !isSelectingTrain;
		buttonShuntMode.visible = !isSelectingTrain && buttonIsManual.selected();
		buttonShuntIgnoreOneWay.visible = !isSelectingTrain && buttonIsManual.selected() && buttonShuntMode.selected();
		buttonPredictiveBraking.visible = !isSelectingTrain;
		buttonDelayedAcceleration.visible = !isSelectingTrain;
		textFieldMaxVehicleSpeed.visible = !isSelectingTrain;
		sliderMaxManualSpeed.visible = !isSelectingTrain && buttonIsManual.selected() && !buttonShuntMode.selected();
		sliderDwellTimeMin.visible = !isSelectingTrain && buttonIsManual.selected();
		sliderDwellTimeSec.visible = !isSelectingTrain && buttonIsManual.selected();
		buttonSelectTrain.setMessage(TrainClientRegistry.getTrainProperties(savedRailBase.getTrainId()).name);
		availableTrainsList.x = isSelectingTrain ? SQUARE_SIZE : width;
	}

	private void onAdd(NameColorDataBase data, int index) {
		if (data instanceof TrainForList) {
			final String baseTrainType = ((TrainForList) data).trainProperties.baseTrainType;
			if (savedRailBase.isValidVehicle(TrainType.getSpacing(baseTrainType))) {
				savedRailBase.setTrainIdAndBaseType(((TrainForList) data).trainId, baseTrainType, packet -> PacketTrainDataGuiClient.sendUpdate(IPacket.PACKET_UPDATE_SIDING, packet));
				setIsSelectingTrain(false);
			}
		}
	}

	private String accelerationSliderFormatter(int value) {
		final float valueMeterPerTickSquared = ((float) value / SLIDER_SCALE + Train.MIN_ACCELERATION);
		return String.format("%s m/s² (%s km/h/s)", RailwayData.round(valueMeterPerTickSquared * ACCELERATION_UNIT_CONVERSION_1, 1), RailwayData.round(valueMeterPerTickSquared * ACCELERATION_UNIT_CONVERSION_2, 1));
	}

	private String speedSliderFormatter(int value) {
		final RailType railType = Train.convertMaxManualSpeed(value);
		return railType == null ? Text.translatable("gui.mtr.unlimited").getString() : String.format("%s km/h", railType.speedLimit);
	}

	private int drawWrappedText(GuiGraphics guiGraphics, Component component, int y, int color) {
		final List<FormattedCharSequence> splitText = font.split(component, DESCRIPTION_WIDTH);
		int newY = y;
		for (final FormattedCharSequence formattedCharSequence : splitText) {
			final int nextY = newY + TEXT_HEIGHT + 2;
			if (nextY > height - SQUARE_SIZE - TEXT_HEIGHT) {
				guiGraphics.drawString(font, "...", width - DESCRIPTION_WIDTH - SQUARE_SIZE, newY, color);
				return height;
			} else {
				guiGraphics.drawString(font, formattedCharSequence, width - DESCRIPTION_WIDTH - SQUARE_SIZE, newY, color);
			}
			newY = nextY;
		}
		return newY + TEXT_PADDING;
	}

	private static String fetchWikipediaArticle(String wikipediaArticle) {
		final String result = WIKIPEDIA_ARTICLES.get(wikipediaArticle);
		if (result == null) {
			CompletableFuture.runAsync(() -> Patreon.openConnectionSafeJson("https://en.wikipedia.org/w/api.php?format=json&action=query&prop=extracts&explaintext&exintro&titles=" + wikipediaArticle, jsonElement -> {
				final JsonObject pagesObject = jsonElement.getAsJsonObject().getAsJsonObject("query").getAsJsonObject("pages");
				pagesObject.entrySet().stream().findFirst().ifPresent(entry -> WIKIPEDIA_ARTICLES.put(wikipediaArticle, pagesObject.getAsJsonObject(entry.getKey()).get("extract").getAsString()));
			}));
			WIKIPEDIA_ARTICLES.put(wikipediaArticle, "");
			return "";
		} else {
			return result;
		}
	}

	private static class TrainForList extends NameColorDataBase {

		private final String trainId;
		private final TrainProperties trainProperties;
		private final boolean isAvailable;

		private TrainForList(Siding savedRailBase, String trainId, TrainProperties trainProperties) {
			this.trainId = trainId;
			this.trainProperties = trainProperties;
			isAvailable = savedRailBase.isValidVehicle(TrainType.getSpacing(trainProperties.baseTrainType));
			this.name = (isAvailable ? "" : WARNING + " ") + trainProperties.name.getString();
			this.color = isAvailable ? trainProperties.color : 0;
		}

		@Override
		protected boolean hasTransportMode() {
			return false;
		}
	}
}
