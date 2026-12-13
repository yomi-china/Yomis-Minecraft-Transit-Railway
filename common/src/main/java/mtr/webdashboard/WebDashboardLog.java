package mtr.webdashboard;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class WebDashboardLog {

	private static final Logger LOGGER = LogManager.getLogger("mtr");

	private WebDashboardLog() {
	}

	public static void error(int code, String message) {
		LOGGER.error("[WebDashboard/{}] {}", code, message);
	}

	public static void error(int code, String message, Throwable throwable) {
		LOGGER.error("[WebDashboard/{}] {}", code, message, throwable);
	}

	public static void warn(int code, String message) {
		LOGGER.warn("[WebDashboard/{}] {}", code, message);
	}

	public static void warn(int code, String message, Throwable throwable) {
		LOGGER.warn("[WebDashboard/{}] {}", code, message, throwable);
	}

	public static void debug(int code, String message) {
		LOGGER.debug("[WebDashboard/{}] {}", code, message);
	}
}
