package mtr.webdashboard.servlet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import mtr.dispatch.TrainDispatchAction;
import mtr.dispatch.TrainDispatchResult;
import mtr.dispatch.TrainDispatchService;
import mtr.dispatch.TrainDispatchStatus;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardLog;
import mtr.webdashboard.WebDashboardPermissions;
import mtr.webdashboard.WebDashboardRuntime;
import mtr.webdashboard.WebDashboardSession;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import javax.servlet.AsyncContext;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Locale;

/**
 * Server-authoritative dispatch endpoint: {@code POST /api/train/{id}}.
 *
 * <p>This is an action endpoint rather than a PATCH on railway data, so it lives separately from
 * {@link WebDashboardWriteServlet}. The browser cannot send Minecraft packets, so this HTTP path and
 * the C2S packets both call the same {@link TrainDispatchService}.
 */
public class TrainDispatchServletHandler extends HttpServlet {

	public static final String PATH = "/api/train/*";
	public static final int MAX_BODY_CHARS = 4096;
	private static final long ASYNC_TIMEOUT_MILLIS = 5000L;

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) {
		if (!WebDashboardSession.isSameOrigin(request)) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_FORBIDDEN, "cross_origin");
			return;
		}

		final String contentType = request.getContentType();
		if (contentType == null || !contentType.toLowerCase(Locale.ENGLISH).contains("application/json")) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type");
			return;
		}
		if (request.getContentLengthLong() > MAX_BODY_CHARS) {
			WebDashboardServletHandler.sendError(response, 413, "payload_too_large");
			return;
		}

		final WebDashboardSession session = WebDashboardSession.fromRequest(request);
		if (!session.isAuthenticated()) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_UNAUTHORIZED, "not_authenticated");
			return;
		}
		if (!session.canEdit()) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_FORBIDDEN, "not_permitted");
			return;
		}

		final long trainId = parseId(request);
		if (trainId == Long.MIN_VALUE) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "bad_id");
			return;
		}

		final JsonObject body = WebDashboardSession.readJsonBody(request);
		if (body == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "bad_request");
			return;
		}
		final TrainDispatchAction action = TrainDispatchAction.byId(WebDashboardSession.getString(body, "action"));
		if (action == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "invalid_action");
			return;
		}

		final long expectedRevision = readLong(body, "expectedRevision");
		if (expectedRevision == Long.MIN_VALUE) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "invalid_expected_revision");
			return;
		}
		final String requestId = WebDashboardSession.getString(body, "requestId");
		final String world = WebDashboardSession.getString(body, "world");
		if (world == null || world.trim().isEmpty()) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_BAD_REQUEST, "missing_world");
			return;
		}

		final MinecraftServer server = WebDashboardRuntime.getServer();
		if (server == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "no_server");
			return;
		}
		final ServerLevel level = findLevel(server, world.trim());
		if (level == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_NOT_FOUND, "world_not_found");
			return;
		}
		final ServerPlayer actor = WebDashboardPermissions.getOnlinePlayer(session.getUuid());
		if (actor == null) {
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "web_editor_offline");
			return;
		}

		final AsyncContext asyncContext;
		try {
			asyncContext = request.startAsync();
		} catch (Exception e) {
			WebDashboardLog.error(WebDashboardErrorCode.INTERNAL,
					"could not start an async context for " + request.getRequestURI(), e);
			WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "async_unavailable");
			return;
		}
		asyncContext.setTimeout(ASYNC_TIMEOUT_MILLIS);
		asyncContext.addListener(new WebDashboardServletHandler.TimeoutListener(asyncContext));

		try {
			server.execute(() -> apply(asyncContext, session, level, trainId, action, expectedRevision, requestId));
		} catch (Exception e) {
			WebDashboardLog.error(WebDashboardErrorCode.NO_SERVER,
					"could not schedule a dispatch command on the game thread", e);
			WebDashboardServletHandler.completeWithError(asyncContext, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "server_stopping");
		}
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) {
		response.setHeader("Allow", "POST");
		WebDashboardServletHandler.sendError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "method_not_allowed");
	}

	private static void apply(AsyncContext asyncContext, WebDashboardSession session, ServerLevel level,
							  long trainId, TrainDispatchAction action, long expectedRevision, String requestId) {
		if (!session.canEdit()) {
			WebDashboardServletHandler.completeWithError(asyncContext, HttpServletResponse.SC_FORBIDDEN, "not_permitted");
			return;
		}
		final ServerPlayer online = WebDashboardPermissions.getOnlinePlayer(session.getUuid());
		if (online == null) {
			WebDashboardServletHandler.completeWithError(asyncContext, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "web_editor_offline");
			return;
		}

		try {
			final TrainDispatchResult result = TrainDispatchService.execute(online, level, trainId, action,
					expectedRevision, requestId, true);
			final int status = httpStatus(result.status());
			if (status == 429) {
				((HttpServletResponse) asyncContext.getResponse()).setHeader("Retry-After", "1");
			}
			WebDashboardServletHandler.completeWith(asyncContext, status, toJson(result, requestId).toString());
		} catch (Exception e) {
			WebDashboardLog.error(WebDashboardErrorCode.INTERNAL,
					"failed to apply a dispatch command to train " + trainId, e);
			WebDashboardServletHandler.completeWithError(asyncContext, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
					"dispatch_failed", "the dispatch command could not be applied");
		}
	}

	private static JsonObject toJson(TrainDispatchResult result, String requestId) {
		final JsonObject json = new JsonObject();
		json.addProperty("ok", result.ok());
		if (result.ok()) {
			json.addProperty("changed", result.changed());
		} else {
			json.addProperty("error", result.status().errorId());
			json.addProperty("message", result.detail());
		}
		json.addProperty("trainId", String.valueOf(result.trainId()));
		json.addProperty("revision", result.revision());
		json.addProperty("phase", result.phase() == null ? "none" : result.phase().json());
		json.addProperty("hold", result.hold());
		if (result.by() != null && !result.by().isEmpty()) {
			json.addProperty("by", result.by());
		}
		if (requestId != null && !requestId.isEmpty()) {
			json.addProperty("requestId", requestId);
		}
		return json;
	}

	private static int httpStatus(TrainDispatchStatus status) {
		switch (status) {
			case OK:
				return HttpServletResponse.SC_OK;
			case INVALID_ACTION:
			case PROTOCOL_MISMATCH:
				return HttpServletResponse.SC_BAD_REQUEST;
			case NOT_PERMITTED:
				return HttpServletResponse.SC_FORBIDDEN;
			case TRAIN_NOT_FOUND:
				return HttpServletResponse.SC_NOT_FOUND;
			case TRAIN_SHUNTING:
			case TRAIN_OFF_ROUTE:
			case TRAIN_MANUAL:
			case STALE_STATE:
				return HttpServletResponse.SC_CONFLICT;
			case RATE_LIMITED:
				return 429;
			case EDITOR_OFFLINE:
			case NO_SERVER:
				return HttpServletResponse.SC_SERVICE_UNAVAILABLE;
			default:
				return HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
		}
	}

	private static ServerLevel findLevel(MinecraftServer server, String world) {
		final ResourceLocation location = ResourceLocation.tryParse(world);
		if (location == null) {
			return null;
		}
		for (final ServerLevel level : server.getAllLevels()) {
			if (level.dimension().location().equals(location)) {
				return level;
			}
		}
		return null;
	}

	private static long parseId(HttpServletRequest request) {
		final String path = request.getPathInfo() == null ? request.getRequestURI() : request.getPathInfo();
		if (path == null) {
			return Long.MIN_VALUE;
		}
		final int lastSlash = path.lastIndexOf('/');
		if (lastSlash < 0 || lastSlash == path.length() - 1) {
			return Long.MIN_VALUE;
		}
		try {
			return Long.parseLong(path.substring(lastSlash + 1));
		} catch (NumberFormatException e) {
			return Long.MIN_VALUE;
		}
	}

	private static long readLong(JsonObject body, String key) {
		if (body == null || !body.has(key) || !body.get(key).isJsonPrimitive()) {
			return 0;
		}
		try {
			final JsonElement element = body.get(key);
			return element.getAsLong();
		} catch (Exception e) {
			return Long.MIN_VALUE;
		}
	}
}
