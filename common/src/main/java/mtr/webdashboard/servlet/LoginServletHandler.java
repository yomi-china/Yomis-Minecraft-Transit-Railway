package mtr.webdashboard.servlet;

import com.google.gson.JsonObject;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardPermissions;
import mtr.webdashboard.WebDashboardSession;
import mtr.webdashboard.WebDashboardSettings;
import mtr.webdashboard.WebDashboardTokenStore;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

public class LoginServletHandler extends HttpServlet {

	public static final String PATH = "/api/login";

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) {
		if (!WebDashboardSession.isSameOrigin(request)) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_FORBIDDEN, "cross_origin");
			return;
		}

		final JsonObject body = WebDashboardSession.readJsonBody(request);
		if (body == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "bad_request");
			return;
		}

		final String token = WebDashboardSession.getString(body, "token");
		if (token == null || token.isEmpty()) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST,
					"missing_token", "the link did not contain a sign-in token");
			return;
		}

		final WebDashboardTokenStore.Redemption redemption = WebDashboardTokenStore.redeemLoginToken(token);
		if (redemption.session() == null) {
			WebDashboardServletHandler.sendError(response,
					redemption.code() == WebDashboardErrorCode.MISSING_TOKEN
							? HttpServletResponse.SC_BAD_REQUEST : HttpServletResponse.SC_UNAUTHORIZED,
					machineFor(redemption.code()), detailFor(redemption.code()));
			return;
		}
		final WebDashboardTokenStore.Session session = redemption.session();

		WebDashboardSession.writeSessionCookie(request, response, session.token());

		final JsonObject result = new JsonObject();
		result.addProperty("authenticated", true);
		result.addProperty("canEdit", WebDashboardPermissions.canEdit(session.uuid));
		result.addProperty("username", session.username);
		WebDashboardServletHandler.sendJson(response, result.toString());
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) {
		WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "method_not_allowed");
	}

	private static String machineFor(int code) {
		return switch (code) {
			case WebDashboardErrorCode.MISSING_TOKEN -> "missing_token";
			case WebDashboardErrorCode.TOKEN_EXPIRED -> "token_expired";
			case WebDashboardErrorCode.PERMISSION_REVOKED -> "permission_revoked";
			default -> "invalid_token";
		};
	}

	private static String detailFor(int code) {
		return switch (code) {
			case WebDashboardErrorCode.MISSING_TOKEN -> "the link did not contain a sign-in token";
			case WebDashboardErrorCode.TOKEN_EXPIRED -> "the token exceeded its "
					+ WebDashboardSettings.get().getLoginTokenTtlSeconds() + " s lifetime";
			case WebDashboardErrorCode.PERMISSION_REVOKED -> "edit access was withdrawn after the token was issued";
			default -> "the token is unknown or was already used";
		};
	}
}
