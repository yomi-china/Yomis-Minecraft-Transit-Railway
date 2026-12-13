package mtr.screen;

import mtr.client.IDrawing;
import mtr.data.IGui;
import mtr.mappings.ScreenMapper;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardLog;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * Shown after pressing "Web Dashboard" in a dashboard screen: presents the address and lets the
 * player decide what to do with it.
 * <p>
 * The signed-in link carries a one-time token in its fragment. It is handed to the clipboard and to
 * the browser, but deliberately never drawn on screen: it would otherwise end up in screenshots and
 * streams, which is exactly what keeping it out of the address bar's query string was meant to avoid.
 */
public class WebDashboardUrlScreen extends ScreenMapper implements IGui {

	/** Opens the given URL in the system browser. */
	private final String urlToOpen;
	/** Copied to the clipboard: the same address, including the sign-in fragment. */
	private final String urlToCopy;
	/**
	 * Where Cancel and the close key return to.
	 * <p>
	 * Typed as {@link ScreenMapper} rather than {@code Screen} because
	 * {@code UtilitiesClient.setScreen} only accepts a {@code ScreenMapper} - that wrapper exists to
	 * centralise screen switching across the two loaders.
	 */
	private final ScreenMapper previousScreen;
	/** Extra line drawn under the address, e.g. the local proxy's port fallback. */
	private final Component notice;

	private final Button buttonCopy;
	private final Button buttonOpen;
	private final Button buttonCancel;

	private static final int BUTTON_HEIGHT = 20;
	/** Sized to fit "Open in browser", the longest of the three labels, without the text spilling. */
	private static final int BUTTON_WIDTH = 116;
	private static final int BUTTON_GAP = 8;
	/** Guards against a nonsense width on a tiny window. */
	private static final int MIN_URL_WIDTH = 80;
	/**
	 * Enough for a sign-in address on a normal window. A signed-in link is around ninety characters,
	 * which at this font's width runs to four or five lines; the rest is truncated with an ellipsis.
	 */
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
		// Below the wrapped address, which is drawn upwards from here.
		final int buttonY = Math.min(height - BUTTON_HEIGHT - 12, height / 2 + SQUARE_SIZE * 3);

		IDrawing.setPositionAndWidth(buttonCopy, startX, buttonY, BUTTON_WIDTH);
		IDrawing.setPositionAndWidth(buttonOpen, startX + BUTTON_WIDTH + BUTTON_GAP, buttonY, BUTTON_WIDTH);
		IDrawing.setPositionAndWidth(buttonCancel, startX + (BUTTON_WIDTH + BUTTON_GAP) * 2, buttonY, BUTTON_WIDTH);

		addDrawableChild(buttonCopy);
		addDrawableChild(buttonOpen);
		addDrawableChild(buttonCancel);
	}

	@Override
	public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
		renderBackground(guiGraphics);

		final int wrapWidth = Math.max(MIN_URL_WIDTH, width - SQUARE_SIZE * 2);
		final int lineHeight = TEXT_HEIGHT + TEXT_PADDING;
		final List<FormattedCharSequence> urlLines = limit(font.split(Text.literal(urlToCopy), wrapWidth), MAX_URL_LINES);
		final List<FormattedCharSequence> noticeLines = notice == null ? List.of() : font.split(notice, wrapWidth);

		final int blockHeight = urlLines.size() * lineHeight
				+ (noticeLines.isEmpty() ? 0 : noticeLines.size() * lineHeight + TEXT_PADDING);
		final int blockTop = height / 2 - SQUARE_SIZE * 2 - blockHeight;

		guiGraphics.drawCenteredString(font, title, width / 2, blockTop - lineHeight, ARGB_WHITE);
		int y = blockTop;
		for (final FormattedCharSequence line : urlLines) {
			guiGraphics.drawString(font, line, (width - font.width(line)) / 2, y, ARGB_WHITE);
			y += lineHeight;
		}
		y += TEXT_PADDING;
		for (final FormattedCharSequence line : noticeLines) {
			guiGraphics.drawString(font, line, (width - font.width(line)) / 2, y, ARGB_LIGHT_GRAY);
			y += lineHeight;
		}

		super.render(guiGraphics, mouseX, mouseY, delta);
	}

	@Override
	public void onClose() {
		if (minecraft != null) {
			UtilitiesClient.setScreen(minecraft, previousScreen);
		}
	}

	/**
	 * Copies the link, confirming on the button itself.
	 * <p>
	 * The clipboard lives on {@code Minecraft.keyboardHandler} in this version - {@code Screen} has no
	 * {@code setClipboard} of its own, which is what vanilla's own "copy to clipboard" buttons use. The
	 * {@code Exception} catch is because the underlying GLFW clipboard call can fail on a restricted
	 * environment, and a failure to copy must not take the screen down.
	 */
	private void onCopy() {
		try {
			minecraft.keyboardHandler.setClipboard(urlToCopy);
			buttonCopy.setMessage(Text.translatable("gui.mtr.web_dashboard_copied"));
		} catch (Exception e) {
			WebDashboardLog.warn(WebDashboardErrorCode.INTERNAL, "could not copy the dashboard link to the clipboard", e);
			buttonCopy.setMessage(Text.translatable("gui.mtr.web_dashboard_copy_failed"));
		}
	}

	/**
	 * Hands the address to the system browser. The screen closes first so the player is not left
	 * staring at a dialog if the browser takes a moment to appear.
	 */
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
