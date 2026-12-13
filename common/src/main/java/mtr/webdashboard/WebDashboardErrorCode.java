package mtr.webdashboard;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

public final class WebDashboardErrorCode {

	public static final int PORT_IN_USE = 1001;
	public static final int PORT_INVALID = 1002;
	public static final int BIND_FAILED = 1003;
	public static final int ASSETS_MISSING = 1004;

	public static final int NET_UNREACHABLE = 2001;
	public static final int NET_TIMEOUT = 2002;

	public static final int TUNNEL_UNAVAILABLE = 3001;
	public static final int TUNNEL_TIMEOUT = 3002;
	public static final int TUNNEL_RESET = 3003;
	public static final int TUNNEL_BUSY = 3004;
	public static final int TUNNEL_PROTOCOL = 3005;

	public static final int DASHBOARD_OFFLINE = 4001;
	public static final int NO_SERVER = 4002;
	public static final int GAME_THREAD_TIMEOUT = 4003;
	public static final int INTERNAL = 4004;

	public static final int MISSING_TOKEN = 5001;
	public static final int INVALID_TOKEN = 5002;
	public static final int TOKEN_EXPIRED = 5003;
	public static final int PERMISSION_REVOKED = 5004;
	public static final int NOT_AUTHENTICATED = 5005;
	public static final int CROSS_ORIGIN = 5006;
	public static final int RATE_LIMITED = 5007;

	public static final int BAD_REQUEST = 6001;
	public static final int INVALID_FIELD = 6002;
	public static final int CONFLICT = 6003;
	public static final int NOT_FOUND = 6004;

	private static final Gson GSON = new Gson();

	private WebDashboardErrorCode() {
	}

	public static int of(String machine) {
		if (machine == null) {
			return BAD_REQUEST;
		}
		return switch (machine) {
			case "port_in_use" -> PORT_IN_USE;
			case "port_invalid" -> PORT_INVALID;
			case "bind_failed" -> BIND_FAILED;
			case "assets_missing" -> ASSETS_MISSING;
			case "net_unreachable" -> NET_UNREACHABLE;
			case "net_timeout" -> NET_TIMEOUT;
			case "tunnel_unavailable", "not_connected" -> TUNNEL_UNAVAILABLE;
			case "tunnel_timeout", "open_timeout" -> TUNNEL_TIMEOUT;
			case "tunnel_reset", "tunnel_empty", "tunnel_error" -> TUNNEL_RESET;
			case "tunnel_busy", "busy" -> TUNNEL_BUSY;
			case "tunnel_protocol", "unsupported_version" -> TUNNEL_PROTOCOL;
			case "dashboard_offline" -> DASHBOARD_OFFLINE;
			case "no_server", "server_stopping" -> NO_SERVER;
			case "game_thread_timeout", "tracks_timeout", "trains_timeout" -> GAME_THREAD_TIMEOUT;
			case "build_failed", "async_unavailable", "edit_failed", "internal_error" -> INTERNAL;
			case "missing_token" -> MISSING_TOKEN;
			case "invalid_token" -> INVALID_TOKEN;
			case "token_expired" -> TOKEN_EXPIRED;
			case "permission_revoked", "not_permitted" -> PERMISSION_REVOKED;
			case "not_authenticated", "session_expired" -> NOT_AUTHENTICATED;
			case "cross_origin" -> CROSS_ORIGIN;
			case "rate_limited" -> RATE_LIMITED;
			case "invalid_field", "unsupported_field" -> INVALID_FIELD;
			case "conflict", "stale_state" -> CONFLICT;
			case "not_found", "train_not_found", "world_not_found" -> NOT_FOUND;
			default -> BAD_REQUEST;
		};
	}

	public static String json(String machine, String detail) {
		final JsonObject body = new JsonObject();
		body.addProperty("error", machine == null ? "bad_request" : machine);
		body.addProperty("code", of(machine));
		if (detail != null && !detail.isEmpty()) {
			body.addProperty("detail", detail);
		}
		return GSON.toJson(body);
	}
}
