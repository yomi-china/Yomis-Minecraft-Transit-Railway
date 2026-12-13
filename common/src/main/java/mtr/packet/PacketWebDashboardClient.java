package mtr.packet;

import io.netty.buffer.Unpooled;
import mtr.RegistryClient;
import mtr.mappings.ScreenMapper;
import mtr.mappings.Text;
import mtr.screen.WebDashboardErrorScreen;
import mtr.screen.WebDashboardUrlScreen;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardLog;
import mtr.webdashboard.WebDashboardRuntime;
import mtr.webdashboard.WebDashboardServer;
import mtr.webdashboard.tunnel.WebDashboardLocalProxy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;

/**
 * Client side of the web dashboard sign-in.
 * <p>
 * Receives the one-time token from the server and shows the address dialog. It deliberately does not
 * launch a browser: having one appear because a button was pressed inside a game is unwelcome, and
 * there was previously no way to obtain the address without letting it open.
 * <p>
 * When the page cannot be opened at all, the reason is shown in a dialog rather than the chat: the
 * player is looking at the dashboard, where chat is not visible.
 */
public class PacketWebDashboardClient implements IPacket {

	/**
	 * Requests a sign-in token for the local player.
	 * <p>
	 * Single player talks to the integrated server's Jetty directly, exactly as before. Multiplayer
	 * needs the local proxy, because the server's Jetty is only reachable from the server machine;
	 * the proxy serves the page itself and tunnels only API requests.
	 */
	public static void requestLoginToken() {
		final Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.hasSingleplayerServer()) {
			if (!WebDashboardRuntime.isRunning()) {
				showFailure(minecraft, serviceFailure());
				return;
			}
			if (!WebDashboardServer.hasAssets()) {
				showFailure(minecraft, assetsFailure());
				return;
			}
		} else {
			if (minecraft.getConnection() == null) {
				showFailure(minecraft, new Diagnostic(WebDashboardErrorCode.TUNNEL_UNAVAILABLE,
						"the game connection is not open"));
				return;
			}
			if (!WebDashboardLocalProxy.ensureRunning()) {
				showFailure(minecraft, proxyFailure());
				return;
			}
		}

		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		RegistryClient.sendToServer(PACKET_WEB_DASHBOARD_LOGIN_REQUEST, packet);
	}

	public static void openWebDashboard(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final String token = readToken(packet);

		// Bounced onto the client thread: this runs on the network thread, and opening a screen must
		// happen on the game thread.
		minecraftClient.execute(() -> {
			// Screens are switched through UtilitiesClient, which only accepts the mod's ScreenMapper base
			// class, so the current screen is narrowed here. Every screen that can reach the dashboard
			// button - and therefore this code - extends it; a vanilla screen in the way is treated as
			// "nothing to go back to".
			final Screen current = minecraftClient.screen;
			if (current instanceof WebDashboardUrlScreen) {
				// Already showing it - the reply to an earlier press arrived late.
				return;
			}
			if (!(current instanceof ScreenMapper previousScreen)) {
				// Nothing to go back to. Returning keeps an already-open valid dialog, and skips a token that
				// cannot be presented rather than dropping the player onto a blank screen when they close it.
				WebDashboardLog.debug(WebDashboardErrorCode.INTERNAL,
						"ignored a sign-in reply: the current screen is not a dashboard screen");
				return;
			}

			// With no token the plain address is handed over, and opening it lands on the read-only page.
			// That is the intended outcome for a player without edit access rather than a refusal, so the
			// dialog appears either way and the page explains the situation itself.
			final String url;
			Component notice = null;
			if (minecraftClient.hasSingleplayerServer()) {
				if (!WebDashboardRuntime.isRunning()) {
					showFailure(minecraftClient, serviceFailure());
					return;
				}
				if (!WebDashboardServer.hasAssets()) {
					showFailure(minecraftClient, assetsFailure());
					return;
				}
				url = WebDashboardServer.getLoginUrl(token);
			} else {
				if (!WebDashboardLocalProxy.isRunning()) {
					showFailure(minecraftClient, proxyFailure());
					return;
				}
				url = WebDashboardLocalProxy.getLoginUrl(token);
				final WebDashboardLocalProxy.Binding binding = WebDashboardLocalProxy.getBinding();
				if (binding != null && binding.fallback()) {
					notice = Text.translatable("gui.mtr.web_dashboard_port_fallback",
							binding.requestedPort(), binding.port());
				}
			}

			minecraftClient.setScreen(new WebDashboardUrlScreen(url, url, previousScreen, notice));
		});
	}

	private static Diagnostic serviceFailure() {
		final WebDashboardRuntime.Failure failure = WebDashboardRuntime.getFailure();
		if (failure != null) {
			return new Diagnostic(failure.code(), failure.detail());
		}
		return new Diagnostic(WebDashboardErrorCode.DASHBOARD_OFFLINE,
				"the dashboard service is not listening on 127.0.0.1:" + WebDashboardServer.getPort());
	}

	private static Diagnostic proxyFailure() {
		final WebDashboardLocalProxy.StartFailure failure = WebDashboardLocalProxy.getLastFailure();
		return failure == null
				? new Diagnostic(WebDashboardErrorCode.TUNNEL_UNAVAILABLE, "the local proxy did not start")
				: new Diagnostic(failure.code(), failure.detail());
	}

	private static Diagnostic assetsFailure() {
		return new Diagnostic(WebDashboardErrorCode.ASSETS_MISSING,
				"the dashboard page is not on the server's classpath, so only the API endpoints would answer");
	}

	/**
	 * Opens the error dialog on a dashboard screen, and falls back to chat only when there is no
	 * screen to return to. The dialog is the primary surface: chat is invisible from the dashboard.
	 */
	private static void showFailure(Minecraft minecraft, Diagnostic diagnostic) {
		minecraft.execute(() -> {
			final Screen current = minecraft.screen;
			if (current instanceof ScreenMapper previousScreen) {
				minecraft.setScreen(new WebDashboardErrorScreen(previousScreen, diagnostic.code(), diagnostic.detail()));
			} else if (minecraft.player != null) {
				minecraft.player.displayClientMessage(
						Text.translatable("gui.mtr.web_dashboard_error_chat", String.valueOf(diagnostic.code())), false);
			}
		});
	}

	/**
	 * Reads the token defensively. A malformed or truncated packet from a mismatched server build
	 * should degrade to "no token", i.e. the read-only link, rather than throw on the network thread.
	 */
	private static String readToken(FriendlyByteBuf packet) {
		try {
			return packet.readUtf();
		} catch (Exception e) {
			WebDashboardLog.debug(WebDashboardErrorCode.TUNNEL_PROTOCOL,
					"could not read the sign-in token from the server: " + e.getMessage());
			return "";
		}
	}

	private record Diagnostic(int code, String detail) {
	}
}
