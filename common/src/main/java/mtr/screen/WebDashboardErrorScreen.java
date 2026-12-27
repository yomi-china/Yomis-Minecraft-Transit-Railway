package mtr.screen;

import com.mojang.blaze3d.vertex.PoseStack;
import mtr.client.IDrawing;
import mtr.data.IGui;
import mtr.mappings.ScreenMapper;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

public class WebDashboardErrorScreen extends ScreenMapper implements IGui {

	private static final int BUTTON_WIDTH = 116;
	private static final int MIN_TEXT_WIDTH = 160;

	private final ScreenMapper previousScreen;
	private final int code;
	private final String detail;
	private final Button buttonDone;

	public WebDashboardErrorScreen(ScreenMapper previousScreen, int code, String detail) {
		super(Text.translatable("gui.mtr.web_dashboard_error_title"));
		this.previousScreen = previousScreen;
		this.code = code;
		this.detail = detail == null ? "" : detail;
		buttonDone = UtilitiesClient.newButton(Text.translatable("gui.done"), button -> onClose());
	}

	@Override
	protected void init() {
		super.init();
		IDrawing.setPositionAndWidth(buttonDone, (width - BUTTON_WIDTH) / 2,
				Math.min(height - SQUARE_SIZE - 12, height / 2 + SQUARE_SIZE * 4), BUTTON_WIDTH);
		addDrawableChild(buttonDone);
	}

	@Override
	public void render(PoseStack matrices, int mouseX, int mouseY, float delta) {
		renderBackground(matrices);

		final int wrapWidth = Math.max(MIN_TEXT_WIDTH, width - SQUARE_SIZE * 4);
		final int lineHeight = TEXT_HEIGHT + TEXT_PADDING;
		final List<FormattedCharSequence> codeLines = font.split(
				Text.translatable("gui.mtr.web_dashboard_error_code", String.valueOf(code)), wrapWidth);
		final List<FormattedCharSequence> detailLines = detail.isEmpty()
				? List.of() : font.split(Text.literal(detail), wrapWidth);
		final List<FormattedCharSequence> hintLines = font.split(hint(), wrapWidth);

		final int totalLines = codeLines.size() + detailLines.size() + hintLines.size();
		int y = Math.max(TEXT_PADDING, height / 2 - SQUARE_SIZE * 2 - totalLines * lineHeight / 2);
		Gui.drawCenteredString(matrices, font, title, width / 2, y, ARGB_WHITE);
		y += lineHeight + TEXT_PADDING;

		y = drawLines(matrices, codeLines, y, lineHeight);
		y = drawLines(matrices, detailLines, y, lineHeight);
		y += TEXT_PADDING;
		drawLines(matrices, hintLines, y, lineHeight);

		super.render(matrices, mouseX, mouseY, delta);
	}

	private int drawLines(PoseStack matrices, List<FormattedCharSequence> lines, int startY, int lineHeight) {
		int y = startY;
		for (final FormattedCharSequence line : lines) {
			font.drawShadow(matrices, line, (width - font.width(line)) / 2, y, ARGB_WHITE);
			y += lineHeight;
		}
		return y;
	}

	@Override
	public void onClose() {
		if (minecraft != null) {
			UtilitiesClient.setScreen(minecraft, previousScreen);
		}
	}

	private Component hint() {
		if (code >= 1000 && code < 2000) {
			return Text.translatable("gui.mtr.web_dashboard_error_hint_port");
		}
		if (code >= 3000 && code < 4000) {
			return Text.translatable("gui.mtr.web_dashboard_error_hint_tunnel");
		}
		if (code >= 4000 && code < 5000) {
			return Text.translatable("gui.mtr.web_dashboard_error_hint_server");
		}
		return Text.translatable("gui.mtr.web_dashboard_error_hint_generic");
	}
}
