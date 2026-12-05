package mtr.screen;

import mtr.Keys;
import mtr.Patreon;
import mtr.client.ClientData;
import mtr.client.Config;
import mtr.client.IDrawing;
import mtr.data.IGui;
import mtr.mappings.ScreenMapper;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import mtr.packet.PacketTrainDataGuiClient;
import mtr.render.RenderDrivingOverlay;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

public class ConfigScreen extends ScreenMapper implements IGui {

	private boolean useMTRFont;
	private boolean showAnnouncementMessages;
	private boolean useTTSAnnouncements;
	private boolean hideSpecialRailColors;
	private boolean hideTranslucentParts;
	private boolean shiftToToggleSitting;
	private boolean enableStoppingScoring;
	private boolean enableRecommendedSpeed;
	private int languageOptions;
	private boolean useDynamicFPS;
	private boolean cullVehiclesOutsideView;

	private final boolean hasTimeAndWindControls;
	private final boolean useTimeAndWindSync;

	private final WidgetBetterCheckbox checkboxUseTimeAndWindSync;
	private final WidgetBetterCheckbox checkboxRedstoneDoorControl;
	private final Button buttonUseMTRFont;
	private final Button buttonShowAnnouncementMessages;
	private final Button buttonUseTTSAnnouncements;
	private final Button buttonHideSpecialRailColors;
	private final Button buttonHideTranslucentParts;
	private final Button buttonShiftToToggleSitting;
	private final Button buttonEnableStoppingScoring;
	private final Button buttonEnableRecommendedSpeed;
	private final Button buttonLanguageOptions;
	private final Button buttonUseDynamicFPS;
	private final Button buttonCullVehiclesOutsideView;
	private final WidgetShorterSlider sliderTrackTextureOffset;
	private final WidgetShorterSlider sliderDynamicTextureResolution;
	private final WidgetShorterSlider sliderTrainRenderDistanceRatio;
	private final WidgetShorterSlider sliderRailRenderDistance;
	private final Button buttonSupportPatreon;
	private final Button buttonSupportAfdian;

	private static final int BUTTON_WIDTH = 90;
	private static final int SLIDER_WIDTH = 130;
	private static final int BUTTON_HEIGHT = TEXT_HEIGHT + TEXT_PADDING;

	private static final int ROW_HEIGHT = SQUARE_SIZE + 2;
	private static final int TAB_WIDTH = 76;
	private static final int TAB_HEIGHT = SQUARE_SIZE - 2;
	private static final int TAB_SPACING = 2;
	private static final int SCROLLBAR_WIDTH = 4;
	private static final float SCROLL_STEP = 36F;
	private static final float SCROLL_RATE = 14F;
	private static final int PATREON_LINE_HEIGHT = TEXT_HEIGHT + 2;

	private final List<OptionRow> optionRows = new ArrayList<>();
	private final List<Category> activeCategories = new ArrayList<>();
	private Category currentCategory = Category.GENERAL;

	private float scroll;
	private float scrollTarget;
	private int maxScroll;

	private int contentLeft;
	private int contentTop;
	private int contentRight;
	private int contentBottom;
	private int tabX;
	private int tabY;

	private enum Category {
		GENERAL("gui.mtr.options_category_general"),
		AUDIO("gui.mtr.options_category_audio"),
		DISPLAY("gui.mtr.options_category_display"),
		WORLD("gui.mtr.options_category_world"),
		SUPPORT("gui.mtr.options_category_support");

		private final String translationKey;

		Category(String translationKey) {
			this.translationKey = translationKey;
		}

		private Component getTitle() {
			return Text.translatable(translationKey);
		}
	}

	private static class OptionRow {

		private final Category category;
		private final Component label;
		private final AbstractWidget widget;
		private final int widgetWidth;
		private int y;

		private OptionRow(Category category, Component label, AbstractWidget widget, int widgetWidth) {
			this.category = category;
			this.label = label;
			this.widget = widget;
			this.widgetWidth = widgetWidth;
		}
	}

	public ConfigScreen() {
		this(false, false);
	}

	public ConfigScreen(boolean useTimeAndWindSync) {
		this(true, useTimeAndWindSync);
	}

	private ConfigScreen(boolean hasTimeAndWindControls, boolean useTimeAndWindSync) {
		super(Text.literal(""));

		this.hasTimeAndWindControls = hasTimeAndWindControls && ClientData.hasPermission();
		this.useTimeAndWindSync = useTimeAndWindSync;

		checkboxUseTimeAndWindSync = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("gui.mtr.use_time_and_wind_sync"), PacketTrainDataGuiClient::sendUseTimeAndWindSyncC2S);
		checkboxRedstoneDoorControl = new WidgetBetterCheckbox(0, 0, 0, SQUARE_SIZE, Text.translatable("options.mtr.redstone_door_control"), PacketTrainDataGuiClient::sendRedstoneDoorControlC2S);

		buttonUseMTRFont = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			useMTRFont = Config.setUseMTRFont(!useMTRFont);
			setButtonText(button, useMTRFont);
		});
		buttonShowAnnouncementMessages = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			showAnnouncementMessages = Config.setShowAnnouncementMessages(!showAnnouncementMessages);
			setButtonText(button, showAnnouncementMessages);
		});
		buttonUseTTSAnnouncements = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			useTTSAnnouncements = Config.setUseTTSAnnouncements(!useTTSAnnouncements);
			setButtonText(button, useTTSAnnouncements);
		});
		buttonHideSpecialRailColors = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			hideSpecialRailColors = Config.setHideSpecialRailColors(!hideSpecialRailColors);
			setButtonText(button, hideSpecialRailColors);
		});
		buttonHideTranslucentParts = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			hideTranslucentParts = Config.setHideTranslucentParts(!hideTranslucentParts);
			setButtonText(button, hideTranslucentParts);
		});
		buttonShiftToToggleSitting = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			shiftToToggleSitting = Config.setShiftToToggleSitting(!shiftToToggleSitting);
			setButtonText(button, shiftToToggleSitting);
		});
		buttonEnableStoppingScoring = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			enableStoppingScoring = Config.setEnableStoppingScoring(!enableStoppingScoring);
			setButtonText(button, enableStoppingScoring);
		});
		buttonEnableRecommendedSpeed = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			enableRecommendedSpeed = Config.setEnableRecommendedSpeed(!enableRecommendedSpeed);
			RenderDrivingOverlay.resetRecommendedSpeed();
			setButtonText(button, enableRecommendedSpeed);
		});
		buttonLanguageOptions = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			languageOptions = Config.setLanguageOptions(languageOptions + 1);
			button.setMessage(Text.translatable("options.mtr.language_options_" + languageOptions));
		});
		buttonUseDynamicFPS = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			useDynamicFPS = Config.setUseDynamicFPS(!useDynamicFPS);
			setButtonText(button, useDynamicFPS);
		});
		buttonCullVehiclesOutsideView = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> {
			cullVehiclesOutsideView = Config.setCullVehiclesOutsideView(!cullVehiclesOutsideView);
			setButtonText(button, cullVehiclesOutsideView);
		});
		sliderTrackTextureOffset = new WidgetShorterSlider(0, 0, Config.TRACK_OFFSET_COUNT - 1, Object::toString, null);
		sliderDynamicTextureResolution = new WidgetShorterSlider(0, 0, Config.DYNAMIC_RESOLUTION_COUNT - 1, Object::toString, null);
		sliderTrainRenderDistanceRatio = new WidgetShorterSlider(0, 0, Config.TRAIN_RENDER_DISTANCE_COUNT - 1, num -> (num + 1) * 32 + "m", null);
		sliderRailRenderDistance = new WidgetShorterSlider(0, 0, Config.RAIL_RENDER_DISTANCE_COUNT - 1, num -> (num + 1) * 32 + "m", null);
		buttonSupportPatreon = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> Util.getPlatform().openUri("https://www.patreon.com/minecraft_transit_railway"));
		buttonSupportAfdian = UtilitiesClient.newButton(BUTTON_HEIGHT, Text.literal(""), button -> Util.getPlatform().openUri("https://afdian.com/a/yomimc"));
	}

	@Override
	protected void init() {
		super.init();
		Config.refreshProperties();
		useMTRFont = Config.useMTRFont();
		showAnnouncementMessages = Config.showAnnouncementMessages();
		useTTSAnnouncements = Config.useTTSAnnouncements();
		hideSpecialRailColors = Config.hideSpecialRailColors();
		hideTranslucentParts = Config.hideTranslucentParts();
		shiftToToggleSitting = Config.shiftToToggleSitting();
		enableStoppingScoring = Config.enableStoppingScoring();
		enableRecommendedSpeed = Config.enableRecommendedSpeed();
		languageOptions = Config.languageOptions();
		useDynamicFPS = Config.useDynamicFPS();
		cullVehiclesOutsideView = Config.cullVehiclesOutsideView();

		setButtonText(buttonUseMTRFont, useMTRFont);
		setButtonText(buttonShowAnnouncementMessages, showAnnouncementMessages);
		setButtonText(buttonUseTTSAnnouncements, useTTSAnnouncements);
		setButtonText(buttonHideSpecialRailColors, hideSpecialRailColors);
		setButtonText(buttonHideTranslucentParts, hideTranslucentParts);
		setButtonText(buttonShiftToToggleSitting, shiftToToggleSitting);
		setButtonText(buttonEnableStoppingScoring, enableStoppingScoring);
		setButtonText(buttonEnableRecommendedSpeed, enableRecommendedSpeed);
		buttonLanguageOptions.setMessage(Text.translatable("options.mtr.language_options_" + languageOptions));
		setButtonText(buttonUseDynamicFPS, useDynamicFPS);
		setButtonText(buttonCullVehiclesOutsideView, cullVehiclesOutsideView);
		sliderTrackTextureOffset.setHeight(BUTTON_HEIGHT);
		sliderTrackTextureOffset.setValue(Config.trackTextureOffset());
		sliderDynamicTextureResolution.setHeight(BUTTON_HEIGHT);
		sliderDynamicTextureResolution.setValue(Config.dynamicTextureResolution());
		sliderTrainRenderDistanceRatio.setHeight(BUTTON_HEIGHT);
		sliderTrainRenderDistanceRatio.setValue(Config.trainRenderDistance());
		sliderRailRenderDistance.setHeight(BUTTON_HEIGHT);
		sliderRailRenderDistance.setValue(Config.railRenderDistance());
		buttonSupportPatreon.setMessage(Text.translatable("gui.mtr.support"));
		buttonSupportAfdian.setMessage(Text.translatable("gui.mtr.support"));

		if (hasTimeAndWindControls) {
			checkboxUseTimeAndWindSync.setChecked(useTimeAndWindSync);
			checkboxRedstoneDoorControl.setChecked(ClientData.REDSTONE_DOOR_CONTROL);
		}

		buildRows();

		activeCategories.clear();
		for (final Category category : Category.values()) {
			for (final OptionRow row : optionRows) {
				if (row.category == category) {
					activeCategories.add(category);
					break;
				}
			}
		}

		if (!activeCategories.contains(currentCategory)) {
			currentCategory = activeCategories.isEmpty() ? Category.GENERAL : activeCategories.get(0);
			scroll = 0;
			scrollTarget = 0;
		}

		for (final OptionRow row : optionRows) {
			addDrawableChild(row.widget);
		}

		updateLayout();
		scrollTarget = Mth.clamp(scrollTarget, 0, maxScroll);
		scroll = Mth.clamp(scroll, 0, maxScroll);
		updateRowPositions();
	}

	private void buildRows() {
		optionRows.clear();

		if (!Keys.LIFTS_ONLY) {
			addRow(Category.GENERAL, Text.translatable("options.mtr.shift_to_toggle_sitting", minecraft == null ? "" : minecraft.options.keyShift.getTranslatedKeyMessage()), buttonShiftToToggleSitting, BUTTON_WIDTH);
			addRow(Category.GENERAL, Text.translatable("options.mtr.enable_stopping_scoring"), buttonEnableStoppingScoring, BUTTON_WIDTH);
			addRow(Category.GENERAL, Text.translatable("options.mtr.enable_recommended_speed"), buttonEnableRecommendedSpeed, BUTTON_WIDTH);
			addRow(Category.GENERAL, Text.translatable("options.mtr.language_options"), buttonLanguageOptions, BUTTON_WIDTH);
			addRow(Category.GENERAL, Text.translatable("options.mtr.use_dynamic_fps"), buttonUseDynamicFPS, BUTTON_WIDTH);
		}

		addRow(Category.DISPLAY, Text.translatable("options.mtr.use_mtr_font"), buttonUseMTRFont, BUTTON_WIDTH);
		if (!Keys.LIFTS_ONLY) {
			addRow(Category.AUDIO, Text.translatable("options.mtr.show_announcement_messages"), buttonShowAnnouncementMessages, BUTTON_WIDTH);
			addRow(Category.AUDIO, Text.translatable("options.mtr.use_tts_announcements"), buttonUseTTSAnnouncements, BUTTON_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.hide_special_rail_colors"), buttonHideSpecialRailColors, BUTTON_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.hide_translucent_parts"), buttonHideTranslucentParts, BUTTON_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.cull_vehicles_outside_view"), buttonCullVehiclesOutsideView, BUTTON_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.track_texture_offset"), sliderTrackTextureOffset, SLIDER_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.dynamic_texture_resolution"), sliderDynamicTextureResolution, SLIDER_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.vehicle_render_distance_ratio"), sliderTrainRenderDistanceRatio, SLIDER_WIDTH);
			addRow(Category.DISPLAY, Text.translatable("options.mtr.rail_render_distance"), sliderRailRenderDistance, SLIDER_WIDTH);
		}

		if (hasTimeAndWindControls) {
			addRow(Category.WORLD, null, checkboxUseTimeAndWindSync, 0);
			addRow(Category.WORLD, null, checkboxRedstoneDoorControl, 0);
		}

		addRow(Category.SUPPORT, Text.translatable("options.mtr.support_patreon"), buttonSupportPatreon, BUTTON_WIDTH);
		addRow(Category.SUPPORT, Text.translatable("options.mtr.support_afdian"), buttonSupportAfdian, BUTTON_WIDTH);
	}

	private void addRow(Category category, Component label, AbstractWidget widget, int widgetWidth) {
		optionRows.add(new OptionRow(category, label, widget, widgetWidth));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (maxScroll > 0) {
			scrollTarget = Mth.clamp(scrollTarget - (float) amount * SCROLL_STEP, 0, maxScroll);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, amount);
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button == 0) {
			int y = tabY;
			for (final Category category : activeCategories) {
				if (mouseX >= tabX && mouseX < tabX + TAB_WIDTH && mouseY >= y && mouseY < y + TAB_HEIGHT) {
					if (currentCategory != category) {
						currentCategory = category;
						scroll = 0;
						scrollTarget = 0;
						updateLayout();
						updateRowPositions();
					}
					return true;
				}
				y += TAB_HEIGHT + TAB_SPACING;
			}
		}

		if (mouseX < contentLeft - 2 || mouseX > contentRight + 10 || mouseY < contentTop - 2 || mouseY > contentBottom + 2) {
			return false;
		}

		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
		try {
			renderBackground(guiGraphics);
			updateLayout();
			updateScroll(delta);
			updateRowPositions();

			guiGraphics.drawCenteredString(font, Text.translatable("gui.mtr.mtr_options"), width / 2, TEXT_PADDING, ARGB_WHITE);
			renderTabs(guiGraphics, mouseX, mouseY);

			guiGraphics.fill(contentLeft - 8, contentTop - 2, contentRight + 10, contentBottom + 2, 0x28000000);

			guiGraphics.enableScissor(contentLeft - 4, contentTop - 2, contentRight + 10, contentBottom + 2);
			renderRowLabels(guiGraphics);
			if (currentCategory == Category.SUPPORT) {
				renderPatreon(guiGraphics, contentTop + countRows(Category.SUPPORT) * ROW_HEIGHT - Math.round(scroll) + TEXT_PADDING);
			}
			super.render(guiGraphics, mouseX, mouseY, delta);
			guiGraphics.disableScissor();

			renderScrollbar(guiGraphics);
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	private void updateLayout() {
		tabX = SQUARE_SIZE;
		tabY = SQUARE_SIZE + TEXT_PADDING + 2;
		contentLeft = tabX + TAB_WIDTH + TEXT_PADDING * 2;
		contentTop = tabY;
		contentRight = width - SQUARE_SIZE - TEXT_PADDING;
		contentBottom = Math.max(contentTop + SQUARE_SIZE, height - SQUARE_SIZE);

		maxScroll = Math.max(0, totalHeight(currentCategory) - (contentBottom - contentTop));
		scrollTarget = Mth.clamp(scrollTarget, 0, maxScroll);
		scroll = Mth.clamp(scroll, 0, maxScroll);
	}

	private void updateScroll(float delta) {
		if (scroll != scrollTarget) {
			final float factor = 1F - (float) Math.exp(-Math.max(0F, delta) / 20F * SCROLL_RATE);
			scroll += (scrollTarget - scroll) * factor;
			if (Math.abs(scrollTarget - scroll) < 0.05F) {
				scroll = scrollTarget;
			}
		}
	}

	private void updateRowPositions() {
		int rowIndex = 0;

		for (final OptionRow row : optionRows) {
			if (row.category != currentCategory) {
				row.widget.visible = false;
				continue;
			}

			row.y = contentTop + rowIndex * ROW_HEIGHT - Math.round(scroll);

			final boolean fullWidth = row.label == null;
			final int reservedWidth = fullWidth ? contentRight - contentLeft : row.widgetWidth;
			final int widgetWidth = fullWidth || !(row.widget instanceof WidgetShorterSlider) ? reservedWidth : reservedWidth - TEXT_PADDING - font.width("100%");
			final int widgetX = fullWidth ? contentLeft : contentRight - reservedWidth;
			final int widgetY = row.y + (ROW_HEIGHT - row.widget.getHeight()) / 2;
			IDrawing.setPositionAndWidth(row.widget, widgetX, widgetY, widgetWidth);
			row.widget.visible = row.y + ROW_HEIGHT > contentTop && row.y < contentBottom;

			rowIndex++;
		}
	}

	private void renderRowLabels(GuiGraphics guiGraphics) {
		for (final OptionRow row : optionRows) {
			if (row.category != currentCategory || row.label == null) {
				continue;
			}
			if (row.y + ROW_HEIGHT <= contentTop || row.y >= contentBottom) {
				continue;
			}

			final int maxWidth = contentRight - row.widgetWidth - contentLeft - TEXT_PADDING * 2;
			guiGraphics.drawString(font, trim(row.label.getString(), maxWidth), contentLeft, row.y + (ROW_HEIGHT - TEXT_HEIGHT) / 2, ARGB_WHITE);
		}
	}

	private void renderTabs(GuiGraphics guiGraphics, int mouseX, int mouseY) {
		int y = tabY;

		for (final Category category : activeCategories) {
			final boolean selected = category == currentCategory;
			final boolean hovered = mouseX >= tabX && mouseX < tabX + TAB_WIDTH && mouseY >= y && mouseY < y + TAB_HEIGHT;

			guiGraphics.fill(tabX, y, tabX + TAB_WIDTH, y + TAB_HEIGHT, selected ? 0xFF4A4A4A : hovered ? 0xFF383838 : 0xFF232323);
			if (selected) {
				guiGraphics.fill(tabX, y, tabX + 2, y + TAB_HEIGHT, 0xFFC62828);
			}

			final Component title = category.getTitle();
			guiGraphics.drawCenteredString(font, trim(title.getString(), TAB_WIDTH - TEXT_PADDING * 2), tabX + TAB_WIDTH / 2 + (selected ? 1 : 0), y + (TAB_HEIGHT - TEXT_HEIGHT) / 2, selected ? 0xFFFFFFFF : 0xFFB0B0B0);

			y += TAB_HEIGHT + TAB_SPACING;
		}

		guiGraphics.fill(contentLeft - 8, contentTop - 2, contentLeft - 7, contentBottom + 2, 0x40FFFFFF);
	}

	private void renderScrollbar(GuiGraphics guiGraphics) {
		if (maxScroll <= 0) {
			return;
		}

		final int barX = contentRight + 6;
		final int contentHeight = contentBottom - contentTop;
		guiGraphics.fill(barX, contentTop, barX + SCROLLBAR_WIDTH, contentBottom, 0x40FFFFFF);

		final int thumbHeight = Math.max(12, contentHeight * contentHeight / (contentHeight + maxScroll));
		final int thumbY = contentTop + Math.round((contentHeight - thumbHeight) * (scroll / maxScroll));
		guiGraphics.fill(barX, thumbY, barX + SCROLLBAR_WIDTH, thumbY + thumbHeight, 0xFFCCCCCC);
	}

	private void renderPatreon(GuiGraphics guiGraphics, int top) {
		int y = top;
		String tierTitle = "";

		for (final Patreon patreon : Config.PATREON_LIST) {
			if (!patreon.tierTitle.equals(tierTitle)) {
				y += TEXT_HEIGHT + TEXT_PADDING;
				tierTitle = patreon.tierTitle;
				guiGraphics.drawString(font, Text.literal(tierTitle), contentLeft, y, patreon.tierColor);
				y += PATREON_LINE_HEIGHT;
			}

			final Component text = patreon.tierAmount < 1000 ? Text.translatable("options.mtr.anonymous") : Text.literal(patreon.name);
			guiGraphics.drawString(font, text, contentLeft, y, ARGB_LIGHT_GRAY);
			y += PATREON_LINE_HEIGHT;
		}
	}

	private int countRows(Category category) {
		int count = 0;
		for (final OptionRow row : optionRows) {
			if (row.category == category) {
				count++;
			}
		}
		return count;
	}

	private int totalHeight(Category category) {
		int total = countRows(category) * ROW_HEIGHT;
		if (category == Category.SUPPORT) {
			total += patreonHeight();
		}
		return total;
	}

	private int patreonHeight() {
		int y = TEXT_PADDING;
		String tierTitle = "";

		for (final Patreon patreon : Config.PATREON_LIST) {
			if (!patreon.tierTitle.equals(tierTitle)) {
				y += TEXT_HEIGHT + TEXT_PADDING;
				tierTitle = patreon.tierTitle;
			}
			y += PATREON_LINE_HEIGHT;
		}

		return y + TEXT_PADDING;
	}

	private String trim(String text, int maxWidth) {
		if (maxWidth <= 0 || font.width(text) <= maxWidth) {
			return text;
		}

		final String ellipsis = "...";
		final int ellipsisWidth = font.width(ellipsis);
		int end = text.length();
		while (end > 0 && font.width(text.substring(0, end)) + ellipsisWidth > maxWidth) {
			end--;
		}
		return text.substring(0, end) + ellipsis;
	}

	@Override
	public void onClose() {
		super.onClose();
		Config.setTrackTextureOffset(sliderTrackTextureOffset.getIntValue());
		Config.setDynamicTextureResolution(sliderDynamicTextureResolution.getIntValue());
		Config.setTrainRenderDistance(sliderTrainRenderDistanceRatio.getIntValue());
		Config.setRailRenderDistance(sliderRailRenderDistance.getIntValue());
		ClientData.DATA_CACHE.sync();
		ClientData.DATA_CACHE.refreshDynamicResources();
		ClientData.SIGNAL_BLOCKS.writeCache();
	}

	private static void setButtonText(Button button, boolean state) {
		button.setMessage(Text.translatable(state ? "options.mtr.on" : "options.mtr.off"));
	}
}
