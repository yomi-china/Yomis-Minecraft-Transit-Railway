package mtr.webdashboard;

import mtr.MTR;
import mtr.packet.IPacket;
import mtr.webdashboard.servlet.HealthServletHandler;
import mtr.webdashboard.servlet.LoginServletHandler;
import mtr.webdashboard.servlet.LogoutServletHandler;
import mtr.webdashboard.servlet.RootIndexFilter;
import mtr.webdashboard.servlet.SessionServletHandler;
import mtr.webdashboard.servlet.StatusServletHandler;
import mtr.webdashboard.servlet.TracksServletHandler;
import mtr.webdashboard.servlet.TrainDispatchServletHandler;
import mtr.webdashboard.servlet.TrainsServletHandler;
import mtr.webdashboard.servlet.TrainsStreamServletHandler;
import mtr.webdashboard.servlet.WebDashboardAsyncServlet;
import mtr.webdashboard.servlet.WebDashboardWriteServlet;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.gzip.GzipHandler;
import org.eclipse.jetty.servlet.DefaultServlet;
import org.eclipse.jetty.servlet.FilterHolder;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.eclipse.jetty.util.resource.Resource;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

import javax.servlet.DispatcherType;
import java.net.BindException;
import java.net.URL;
import java.nio.file.Path;
import java.util.EnumSet;

/**
 * The server-side HTTP service: one Jetty on exactly the configured port.
 * <p>
 * There is deliberately no port fallback here. The port in the configuration is what the owner
 * asked for, and silently listening somewhere else is what made the old behaviour impossible to
 * explain. A failed bind is recorded in {@link WebDashboardRuntime} and logged once with its code;
 * the in-game button and {@code status} command then report the same reason.
 */
public final class WebDashboardServer {

	private static final int THREAD_POOL_MAX = 40;
	private static final int THREAD_POOL_MIN = 4;
	private static final int THREAD_POOL_IDLE_TIMEOUT_MS = 120;

	private static Server server = null;
	private static boolean assetsAvailable = false;

	public static synchronized boolean hasAssets() {
		return assetsAvailable;
	}

	private WebDashboardServer() {
	}

	public static synchronized void start() {
		if (server != null && server.isRunning()) {
			return;
		}
		TracksServletHandler.reset();
		TrainsServletHandler.reset();

		final WebDashboardSettings settings = WebDashboardSettings.get();
		final int requestedPort = settings.getPort();
		final String bindHost = settings.getBindHost();

		final Server newServer = new Server(new QueuedThreadPool(THREAD_POOL_MAX, THREAD_POOL_MIN, THREAD_POOL_IDLE_TIMEOUT_MS));
		final ServerConnector newConnector = new ServerConnector(newServer);
		newConnector.setHost(bindHost);
		newConnector.setPort(requestedPort);
		newServer.setConnectors(new Connector[]{newConnector});

		final ServletContextHandler context = new ServletContextHandler();
		assetsAvailable = resolveAssets(context);

		context.setWelcomeFiles(new String[]{WebDashboardAssets.INDEX_PAGE});

		final ServletHolder staticHolder = new ServletHolder("webdashboard-static", DefaultServlet.class);
		staticHolder.setInitParameter("dirAllowed", "false");
		staticHolder.setInitParameter("cacheControl", "no-store, no-cache, must-revalidate");
		staticHolder.setInitParameter("welcomeFiles", WebDashboardAssets.INDEX_PAGE);

		context.addServlet(new ServletHolder(new StatusServletHandler()), StatusServletHandler.PATH);
		context.addServlet(new ServletHolder(new HealthServletHandler()), HealthServletHandler.PATH);
		context.addServlet(new ServletHolder(new SessionServletHandler()), SessionServletHandler.PATH);
		context.addServlet(new ServletHolder(new LoginServletHandler()), LoginServletHandler.PATH);
		context.addServlet(new ServletHolder(new LogoutServletHandler()), LogoutServletHandler.PATH);
		context.addServlet(new ServletHolder(new WebDashboardAsyncServlet(serverObject -> WebDashboardDataService.buildMeta(serverObject).toString())), "/api/meta");
		context.addServlet(new ServletHolder(new WebDashboardAsyncServlet(serverObject -> WebDashboardDataService.buildData(serverObject).toString())), "/api/data");
		context.addServlet(new ServletHolder(new TracksServletHandler()), TracksServletHandler.PATH);
		context.addServlet(new ServletHolder(new TrainsServletHandler()), TrainsServletHandler.PATH);
		context.addServlet(new ServletHolder(new TrainsStreamServletHandler()), TrainsStreamServletHandler.PATH);

		context.addServlet(new ServletHolder(new WebDashboardWriteServlet("station", IPacket.PACKET_UPDATE_STATION)), "/api/station/*");
		context.addServlet(new ServletHolder(new WebDashboardWriteServlet("route", IPacket.PACKET_UPDATE_ROUTE)), "/api/route/*");
		context.addServlet(new ServletHolder(new WebDashboardWriteServlet("depot", IPacket.PACKET_UPDATE_DEPOT)), "/api/depot/*");
		context.addServlet(new ServletHolder(new WebDashboardWriteServlet("platform", IPacket.PACKET_UPDATE_PLATFORM)), "/api/platform/*");
		context.addServlet(new ServletHolder(new WebDashboardWriteServlet("siding", IPacket.PACKET_UPDATE_SIDING)), "/api/siding/*");
		context.addServlet(new ServletHolder(new TrainDispatchServletHandler()), TrainDispatchServletHandler.PATH);

		context.addServlet(staticHolder, "/");
		context.addFilter(new FilterHolder(new RootIndexFilter()), "/*", EnumSet.of(DispatcherType.REQUEST));

		// Track and data responses are large JSON documents; compress only those. Static assets keep
		// their no-store behaviour, and the event stream is explicitly excluded so it is never
		// buffered by a compressor.
		final GzipHandler gzipHandler = new GzipHandler();
		gzipHandler.setMinGzipSize(1024);
		gzipHandler.setIncludedMimeTypes("application/json");
		gzipHandler.addExcludedPaths(TrainsStreamServletHandler.PATH);
		gzipHandler.setHandler(context);
		newServer.setHandler(gzipHandler);

		try {
			newServer.start();
		} catch (Exception e) {
			final int code = classifyStartFailure(e);
			final String detail = describeStartFailure(e, bindHost, requestedPort);
			WebDashboardLog.error(code, detail, e);
			try {
				newServer.stop();
			} catch (Exception ignored) {
				// Nothing was listening, so there is nothing to release.
			}
			WebDashboardRuntime.setFailed(code, detail, requestedPort);
			server = null;
			return;
		}

		server = newServer;
		final int activePort = newConnector.getLocalPort() > 0 ? newConnector.getLocalPort() : requestedPort;
		WebDashboardRuntime.set(activePort, requestedPort);
		if (settings.isTrainsStreamEnabled()) {
			WebDashboardTrainStreams.start();
			WebDashboardTrainTracker.start();
		}
	}

	public static synchronized void stop() {
		WebDashboardTrainStreams.stop();
		WebDashboardTrainTracker.stop();
		TracksServletHandler.reset();
		TrainsServletHandler.reset();
		if (server != null) {
			try {
				server.stop();
			} catch (Exception e) {
				WebDashboardLog.error(WebDashboardErrorCode.INTERNAL, "web dashboard did not stop cleanly", e);
			}
		}
		server = null;
		WebDashboardRuntime.clear();
	}

	public static synchronized boolean isRunning() {
		return server != null && server.isRunning();
	}

	public static synchronized int getPort() {
		final int activePort = WebDashboardRuntime.getPort();
		return activePort > 0 ? activePort : WebDashboardSettings.get().getPort();
	}

	public static synchronized String getUrl() {
		return String.format("http://%s:%s/", WebDashboardSettings.get().getClientHost(), getPort());
	}

	public static synchronized String getLoginUrl(String token) {
		return token == null || token.isEmpty() ? getUrl() : getUrl() + "#token=" + token;
	}

	public static void loadSettingsAndStart(Path configDirectory) {
		WebDashboardSettings.load(configDirectory);
		start();
	}

	/**
	 * Resolves the bundled page and returns whether the jar actually contains it. A missing resource
	 * root is a packaging problem, not a user problem, but it still has to be reported with a code
	 * because the browser will otherwise show nothing at all.
	 */
	private static boolean resolveAssets(ServletContextHandler context) {
		final URL resourceRoot = MTR.class.getResource(WebDashboardAssets.RESOURCE_ROOT);
		if (resourceRoot == null) {
			WebDashboardLog.error(WebDashboardErrorCode.ASSETS_MISSING,
					"web dashboard assets are not on the classpath; only the API endpoints will answer");
			return false;
		}
		try {
			context.setBaseResource(Resource.newResource(resourceRoot.toURI()));
			return true;
		} catch (Exception e) {
			WebDashboardLog.error(WebDashboardErrorCode.ASSETS_MISSING,
					"could not resolve the web dashboard resource root " + resourceRoot, e);
			return false;
		}
	}

	private static int classifyStartFailure(Throwable throwable) {
		for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
			if (cause instanceof BindException) {
				return WebDashboardErrorCode.PORT_IN_USE;
			}
			if (cause instanceof SecurityException || cause instanceof java.net.UnknownHostException) {
				return WebDashboardErrorCode.BIND_FAILED;
			}
		}
		return WebDashboardErrorCode.BIND_FAILED;
	}

	private static String describeStartFailure(Throwable throwable, String host, int port) {
		Throwable root = throwable;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		final String reason = root.getMessage() == null || root.getMessage().isEmpty()
				? root.getClass().getSimpleName() : root.getMessage();
		return "failed to bind " + host + ":" + port + ": " + reason;
	}
}
