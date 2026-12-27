package mtr.webdashboard.servlet;

import com.google.gson.JsonObject;
import mtr.Keys;
import mtr.webdashboard.WebDashboardPermissions;
import mtr.webdashboard.WebDashboardRuntime;
import mtr.webdashboard.WebDashboardServer;
import mtr.webdashboard.WebDashboardSession;
import mtr.webdashboard.WebDashboardSettings;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

public class StatusServletHandler extends HttpServlet {

	public static final String PATH = "/api/status";

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) {
		final WebDashboardSession session = WebDashboardSession.fromRequest(request);
		final boolean canEdit = session.canEdit();

		final JsonObject features = new JsonObject();
		features.addProperty("terrain", false);
		features.addProperty("editing", canEdit);
		features.addProperty("tracks", true);
		features.addProperty("trains", true);
		features.addProperty("trainStream", WebDashboardSettings.get().isTrainsStreamEnabled());
		features.addProperty("trainStreamVersion", 1);
		features.addProperty("dispatch", true);
		features.addProperty("dispatchVersion", 1);

		final JsonObject body = new JsonObject();
		body.addProperty("version", Keys.MOD_VERSION);
		body.addProperty("port", WebDashboardRuntime.getPort() > 0 ? WebDashboardRuntime.getPort() : WebDashboardSettings.get().getPort());
		body.addProperty("running", WebDashboardRuntime.isRunning());
		body.addProperty("authenticated", session.isAuthenticated());
		body.addProperty("canEdit", canEdit);
		body.addProperty("username", session.getUsername());
		body.addProperty("lanAccess", WebDashboardSettings.get().isAllowLanAccess());
		body.addProperty("permissionEntries", WebDashboardPermissions.describeTable());
		body.add("bind", bindJson());
		body.add("features", features);

		WebDashboardServletHandler.sendJson(response, body.toString());
	}

	/**
	 * The one place that answers "which port, and why not the configured one". The page's expanded
	 * diagnostics and {@code /mtr-webdashboard status} read the same values.
	 */
	private static JsonObject bindJson() {
		final WebDashboardSettings settings = WebDashboardSettings.get();
		final JsonObject bind = new JsonObject();
		bind.addProperty("configuredPort", WebDashboardRuntime.getRequestedPort() > 0
				? WebDashboardRuntime.getRequestedPort() : settings.getPort());
		bind.addProperty("listeningPort", WebDashboardRuntime.isRunning() ? WebDashboardRuntime.getPort() : -1);
		bind.addProperty("listening", WebDashboardRuntime.isRunning());
		bind.addProperty("bindHost", settings.getBindHost());
		bind.addProperty("assets", WebDashboardServer.hasAssets());

		final WebDashboardRuntime.Failure failure = WebDashboardRuntime.getFailure();
		if (failure != null) {
			bind.addProperty("failureCode", failure.code());
			bind.addProperty("failureDetail", failure.detail());
		}
		final int warningCode = settings.getLastConfigWarningCode();
		if (warningCode != 0) {
			bind.addProperty("configWarningCode", warningCode);
			bind.addProperty("configWarningDetail", settings.getLastConfigWarningDetail());
		}
		return bind;
	}
}
