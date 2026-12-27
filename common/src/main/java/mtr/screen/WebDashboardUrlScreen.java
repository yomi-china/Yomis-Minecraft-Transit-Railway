package mtr.screen;

import com.mojang.blaze3d.vertex.PoseStack;
import mtr.client.IDrawing;
import mtr.data.IGui;
import mtr.mappings.ScreenMapper;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardLog;
import net.minecraft.Util;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

public class WebDashboardUrlScreen extends ScreenMapper implements IGui {

	private final String urlToOpen;
	private final String urlToCopy;
	private final ScreenMapper previousScreen;
	private final Component notice;

	private final Button buttonCopy;
	private final Button buttonOpen;
	private final Button buttonCancel;

	private static final int BUTTON_HEIGHT = 20;
	private static final int BUTTON_WIDTH = 116;
	private static final int BUTTON_GAP = 8;
	private static final int MIN_URL_WIDTH = 80;
	private static final int MAX_URL_LINES = 5;

	public WebDashboardUrlScreen(String urlToOpen, String urlToCopy, ScreenMapper previousScreen) {
		this(urlToOpen, urlToCopy, previousScreen, null);
	}

	public WebDashboardUrlScreen(String urlToOpen, String urlToCopy, ScreenMapper previousScreen, Component notice) {
		super(Text.translatable("gui.mtr.web_dashboard_dialog_title"));

		this.urlToOpen = urlToOpen;
		this.urlToCopy = urlToCopy;
		this.previousScreen = previousScreen;
		this.notice = notice;

		buttonCopy = UtilitiesClient.newButton(Text.translatable("gui.mtr.web_dashboard_copy_link"), button -> onCopy());
		buttonOpen = UtilitiesClient.newButton(Text.translatable("gui.mtr.web_dashboard_open_browser"), button -> onOpen());
		buttonCancel = UtilitiesClient.newButton(Text.translatable("gui.cancel"), button -> onClose());
	}

	@Override
	protected void init() {
		super.init();

		final int totalWidth = BUTTON_WIDTH * 3 + BUTTON_GAP * 2;
		final int startX = (width - totalWidth) / 2;
		final int buttonY = Math.min(height - BUTTON_HEIGHT - 12, height / 2 + SQUARE_SIZE * 3);

		IDrawing.setPositionAndWidth(buttonCopy, startX, buttonY, BUTTON_WIDTH);
		IDrawing.setPositionAndWidth(buttonOpen, startX + BUTTON_WIDTH + BUTTON_GAP, buttonY, BUTTON_WIDTH);
		IDrawing.setPositionAndWidth(buttonCancel, startX + (BUTTON_WIDTH + BUTTON_GAP) * 2, buttonY, BUTTON_WIDTH);

		addDrawableChild(buttonCopy);
		addDrawableChild(buttonOpen);
		addDrawableChild(buttonCancel);
	}

	@Override
	public void render(PoseStack matrices, int mouseX, int mouseY, float delta) {
		renderBackground(matrices);

		final int wrapWidth = Math.max(MIN_URL_WIDTH, width - SQUARE_SIZE * 2);
		final int lineHeight = TEXT_HEIGHT + TEXT_PADDING;
		final List<FormattedCharSequence> urlLines = limit(font.split(Text.literal(urlToCopy), wrapWidth), MAX_URL_LINES);
		final List<FormattedCharSequence> noticeLines = notice == null ? List.of() : font.split(notice, wrapWidth);

		final int blockHeight = urlLines.size() * lineHeight
				+ (noticeLines.isEmpty() ? 0 : noticeLines.size() * lineHeight + TEXT_PADDING);
		final int blockTop = height / 2 - SQUARE_SIZE * 2 - blockHeight;

		Gui.drawCenteredString(matrices, font, title, width / 2, blockTop - lineHeight, ARGB_WHITE);
		int y = blockTop;
		for (final FormattedCharSequence line : urlLines) {
			font.drawShadow(matrices, line, (width - font.width(line)) / 2, y, ARGB_WHITE);
			y += lineHeight;
		}
		y += TEXT_PADDING;
		for (final FormattedCharSequence line : noticeLines) {
			font.drawShadow(matrices, line, (width - font.width(line)) / 2, y, ARGB_LIGHT_GRAY);
			y += lineHeight;
		}

		super.render(matrices, mouseX, mouseY, delta);
	}

	@Override
	public void onClose() {
		if (minecraft != null) {
			UtilitiesClient.setScreen(minecraft, previousScreen);
		}
	}

	private void onCopy() {
		try {
			minecraft.keyboardHandler.setClipboard(urlToCopy);
			buttonCopy.setMessage(Text.translatable("gui.mtr.web_dashboard_copied"));
		} catch (Exception e) {
			WebDashboardLog.warn(WebDashboardErrorCode.INTERNAL, "could not copy the dashboard link to the clipboard", e);
			buttonCopy.setMessage(Text.translatable("gui.mtr.web_dashboard_copy_failed"));
		}
	}

	private void onOpen() {
		try {
			Util.getPlatform().openUri(urlToOpen);
		} catch (Exception e) {
			WebDashboardLog.warn(WebDashboardErrorCode.INTERNAL, "could not open a browser for the dashboard link", e);
		}
		onClose();
	}

	private static List<FormattedCharSequence> limit(List<FormattedCharSequence> lines, int maxLines) {
		if (lines.size() <= maxLines) {
			return lines;
		}
		final List<FormattedCharSequence> kept = new ArrayList<>(lines.subList(0, maxLines));
		kept.set(maxLines - 1, Text.literal("…").getVisualOrderText());
		return kept;
	}
}
