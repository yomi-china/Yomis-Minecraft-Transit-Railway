package mtr.webdashboard;

import net.minecraft.server.MinecraftServer;

/**
 * What the web dashboard is doing right now: which port it is really on, which port it was told to
 * use, and why it is not running when it is not.
 * <p>
 * The failure record exists so the in-game button, {@code /mtr-webdashboard status} and the HTTP
 * diagnostics can all say the same thing instead of a generic "not running".
 */
public final class WebDashboardRuntime {

	/**
	 * A bind failure. {@code code} is one of {@link WebDashboardErrorCode}'s numeric codes and
	 * {@code detail} is already a short English technical sentence.
	 */
	public record Failure(int code, String detail) {
	}

	private static volatile int activePort = -1;
	private static volatile int requestedPort = -1;
	private static volatile Failure failure = null;
	private static volatile MinecraftServer server = null;

	private WebDashboardRuntime() {
	}

	static void set(int port, int requestedPort) {
		activePort = port;
		WebDashboardRuntime.requestedPort = requestedPort;
		failure = null;
	}

	static void setFailed(int code, String detail, int requestedPort) {
		activePort = -1;
		WebDashboardRuntime.requestedPort = requestedPort;
		failure = new Failure(code, detail);
	}

	static void clear() {
		activePort = -1;
		requestedPort = -1;
		failure = null;
	}

	public static boolean isRunning() {
		return activePort > 0;
	}

	public static int getPort() {
		return activePort > 0 ? activePort : -1;
	}

	/** The port the configuration asked for, or -1 when it has never been read. */
	public static int getRequestedPort() {
		return requestedPort;
	}

	/** The last bind failure, or null when the service is running or was never started. */
	public static Failure getFailure() {
		return failure;
	}

	public static void setServer(MinecraftServer newServer) {
		server = newServer;
	}

	public static MinecraftServer getServer() {
		return server;
	}
}
