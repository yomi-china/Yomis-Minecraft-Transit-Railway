package mtr.webdashboard;

import java.net.URL;
import java.nio.file.Path;
import java.util.EnumSet;
import javax.servlet.DispatcherType;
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

public final class WebDashboardServer {

	private static final int THREAD_POOL_MAX = 40;
	private static final int THREAD_POOL_MIN = 4;
	private static final int THREAD_POOL_IDLE_TIMEOUT_MS = 120;

	private static Server server = null;
	private static ServerConnector serverConnector = null;
	private static String resourceDiagnostic = "not initialised";

	public static synchronized String getResourceDiagnostic() {
		return resourceDiagnostic;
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
		final Server newServer = new Server(new QueuedThreadPool(THREAD_POOL_MAX, THREAD_POOL_MIN, THREAD_POOL_IDLE_TIMEOUT_MS));
		final ServerConnector newConnector = new ServerConnector(newServer);
		newConnector.setHost(settings.getBindHost());
		newConnector.setPort(settings.getPort());
		newServer.setConnectors(new Connector[]{newConnector});

		final ServletContextHandler context = new ServletContextHandler();

		final URL resourceRoot = MTR.class.getResource(WebDashboardAssets.RESOURCE_ROOT);
		if (resourceRoot == null) {
			resourceDiagnostic = WebDashboardAssets.RESOURCE_ROOT + " is NOT on the classpath - the web assets did not reach the jar";
			System.out.println("[MTR-WebDashboard] WARNING: " + resourceDiagnostic + ". Only the API endpoints will respond.");
		} else {
			try {
				final Resource baseResource = Resource.newResource(resourceRoot.toURI());
				context.setBaseResource(baseResource);
				final Resource indexResource = baseResource.addPath(WebDashboardAssets.INDEX_PAGE);
				resourceDiagnostic = baseResource + " (exists=" + baseResource.exists() + ", directory=" + baseResource.isDirectory() + ", " + WebDashboardAssets.INDEX_PAGE + "=" + indexResource.exists() + ")";
				System.out.println("[MTR-WebDashboard] Resource root " + resourceDiagnostic);
			} catch (Exception e) {
				resourceDiagnostic = "could not resolve " + resourceRoot + ": " + e;
				System.out.println("[MTR-WebDashboard] WARNING: " + resourceDiagnostic);
			}
		}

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

		// Track responses are large JSON documents. Compress only JSON so static resources and the
		// existing no-store behaviour are untouched; the response itself is written off the game
		// thread by the async servlets.
		final GzipHandler gzipHandler = new GzipHandler();
		gzipHandler.setMinGzipSize(1024);
		gzipHandler.setIncludedMimeTypes("application/json");
		// text/event-stream is not in the included types, so it is not compressed today; excluding it
		// explicitly keeps a future change to that list from buffering the stream.
		gzipHandler.addExcludedPaths(TrainsStreamServletHandler.PATH);
		gzipHandler.setHandler(context);
		newServer.setHandler(gzipHandler);

		System.out.println("[MTR-WebDashboard] Registered API paths: "
				+ StatusServletHandler.PATH + ", " + HealthServletHandler.PATH + ", " + SessionServletHandler.PATH
				+ ", " + LoginServletHandler.PATH + ", " + LogoutServletHandler.PATH
				+ ", /api/meta, /api/data, " + TracksServletHandler.PATH + ", " + TrainsServletHandler.PATH
				+ ", " + TrainsStreamServletHandler.PATH
				+ "; writing: PATCH /api/station/<id>, /api/route/<id>, /api/depot/<id>, /api/platform/<id>, /api/siding/<id>"
				+ "; dispatch: POST /api/train/<id>"
				+ "; everything else is served as a static file.");

		try {
			newServer.start();
		} catch (Exception e) {
			System.out.println("[MTR-WebDashboard] Could not start on " + settings.getBindHost() + ":" + settings.getPort() + " (is the port already in use?): " + e);
			try {
				newServer.stop();
			} catch (Exception ignored) {
			}
			WebDashboardRuntime.clear();
			return;
		}

		server = newServer;
		serverConnector = newConnector;
		WebDashboardRuntime.set(settings.getPort());
		if (settings.isTrainsStreamEnabled()) {
			WebDashboardTrainStreams.start();
			WebDashboardTrainTracker.start();
		}
		System.out.println("[MTR-WebDashboard] Listening on " + getUrl()
				+ (settings.isTrainsStreamEnabled() ? " (train stream enabled at " + settings.getTrainsPushHz() + " Hz)" : " (train stream disabled)"));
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
				System.out.println("[MTR-WebDashboard] Error while stopping: " + e);
			}
		}
		server = null;
		serverConnector = null;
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
}
