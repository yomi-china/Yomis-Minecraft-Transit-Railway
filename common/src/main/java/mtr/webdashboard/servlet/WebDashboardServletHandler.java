package mtr.webdashboard.servlet;

import com.google.gson.JsonObject;
import mtr.webdashboard.WebDashboardDataService;
import mtr.webdashboard.WebDashboardErrorCode;
import mtr.webdashboard.WebDashboardLog;

import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * Shared response helpers for the dashboard endpoints.
 * <p>
 * Every failure body carries the fine-grained {@code error} key plus the numeric code derived from
 * it, and any harmless technical detail the caller can supply. The page shows the number, the log
 * shows the same number, and the mapping lives in {@link WebDashboardErrorCode} only.
 */
public interface WebDashboardServletHandler {

	String CONTENT_TYPE_JSON = "application/json; charset=utf-8";
	long ASYNC_TIMEOUT_MILLIS = WebDashboardDataService.REQUEST_TIMEOUT_MILLIS + 2000L;

	static void sendJson(HttpServletResponse response, String json) {
		writeBody(response, HttpServletResponse.SC_OK, json);
	}

	static void sendError(HttpServletResponse response, int status, String error) {
		sendError(response, status, error, null);
	}

	static void sendError(HttpServletResponse response, int status, String error, String detail) {
		writeBody(response, status, WebDashboardErrorCode.json(error, detail));
	}

	static void writeBody(HttpServletResponse response, int status, String json) {
		try {
			final byte[] body = json.getBytes(StandardCharsets.UTF_8);
			response.setStatus(status);
			response.setContentType(CONTENT_TYPE_JSON);
			response.setCharacterEncoding(StandardCharsets.UTF_8.name());
			response.setContentLength(body.length);
			response.setHeader("Cache-Control", "no-store");
			response.getOutputStream().write(body);
			response.getOutputStream().flush();
		} catch (Exception e) {
			WebDashboardLog.error(WebDashboardErrorCode.INTERNAL, "could not write an HTTP response", e);
		}
	}

	static void completeWith(AsyncContext asyncContext, int status, String body) {
		synchronized (asyncContext) {
			if (asyncContext.getResponse().isCommitted()) {
				return;
			}
			try {
				final HttpServletResponse response = (HttpServletResponse) asyncContext.getResponse();
				response.setStatus(status);
				response.setContentType(CONTENT_TYPE_JSON);
				response.setCharacterEncoding("UTF-8");
				response.setHeader("Cache-Control", "no-store");
				try (PrintWriter writer = response.getWriter()) {
					writer.write(body);
				}
			} catch (Exception e) {
				WebDashboardLog.debug(WebDashboardErrorCode.INTERNAL, "the client went away before the response was written");
			} finally {
				complete(asyncContext);
			}
		}
	}

	static void completeWithError(AsyncContext asyncContext, int status, String error) {
		completeWithError(asyncContext, status, error, null);
	}

	static void completeWithError(AsyncContext asyncContext, int status, String error, String detail) {
		completeWith(asyncContext, status, WebDashboardErrorCode.json(error, detail));
	}

	private static void complete(AsyncContext asyncContext) {
		try {
			asyncContext.complete();
		} catch (Exception ignored) {
		}
	}

	final class TimeoutListener implements AsyncListener {

		private final AsyncContext asyncContext;

		public TimeoutListener(AsyncContext asyncContext) {
			this.asyncContext = asyncContext;
		}

		@Override
		public void onTimeout(AsyncEvent event) {
			WebDashboardLog.error(WebDashboardErrorCode.GAME_THREAD_TIMEOUT,
					"the game thread did not answer within " + ASYNC_TIMEOUT_MILLIS + " ms");
			WebDashboardServletHandler.completeWithError(asyncContext, HttpServletResponse.SC_GATEWAY_TIMEOUT,
					"game_thread_timeout", "no answer from the game thread within " + ASYNC_TIMEOUT_MILLIS + " ms");
		}

		@Override
		public void onComplete(AsyncEvent event) {
		}

		@Override
		public void onError(AsyncEvent event) {
			WebDashboardServletHandler.complete(asyncContext);
		}

		@Override
		public void onStartAsync(AsyncEvent event) {
		}
	}
}
