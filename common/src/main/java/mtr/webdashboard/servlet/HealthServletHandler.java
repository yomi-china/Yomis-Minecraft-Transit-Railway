package mtr.webdashboard.servlet;

import com.google.gson.JsonObject;
import mtr.webdashboard.WebDashboardRuntime;
import mtr.webdashboard.WebDashboardServer;
import mtr.webdashboard.WebDashboardSettings;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Unauthenticated liveness probe. It deliberately reports only coarse state: this endpoint is
 * reachable by anyone who can reach the port, so it does not echo filesystem paths.
 */
public class HealthServletHandler extends HttpServlet {

	public static final String PATH = "/api/health";

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) {
		final WebDashboardRuntime.Failure failure = WebDashboardRuntime.getFailure();
		final JsonObject body = new JsonObject();
		body.addProperty("running", WebDashboardRuntime.isRunning());
		body.addProperty("port", WebDashboardRuntime.getPort());
		body.addProperty("configuredPort", WebDashboardSettings.get().getPort());
		body.addProperty("assets", WebDashboardServer.hasAssets());
		if (failure != null) {
			body.addProperty("failureCode", failure.code());
			body.addProperty("failureDetail", failure.detail());
		}
		WebDashboardServletHandler.sendJson(response, body.toString());
	}
}
