// Numeric dashboard error codes. The leading digit is the stage, so the number says where the
// chain broke: 1 startup, 2 browser to origin, 3 client local proxy and tunnel, 4 game server,
// 5 sign-in, 6 request. Kept in step with mtr/webdashboard/WebDashboardErrorCode.java.

export const ErrorCode = {
	PORT_IN_USE: 1001,
	PORT_INVALID: 1002,
	BIND_FAILED: 1003,
	ASSETS_MISSING: 1004,

	NET_UNREACHABLE: 2001,
	NET_TIMEOUT: 2002,

	TUNNEL_UNAVAILABLE: 3001,
	TUNNEL_TIMEOUT: 3002,
	TUNNEL_RESET: 3003,
	TUNNEL_BUSY: 3004,
	TUNNEL_PROTOCOL: 3005,

	DASHBOARD_OFFLINE: 4001,
	NO_SERVER: 4002,
	GAME_THREAD_TIMEOUT: 4003,
	INTERNAL: 4004,

	MISSING_TOKEN: 5001,
	INVALID_TOKEN: 5002,
	TOKEN_EXPIRED: 5003,
	PERMISSION_REVOKED: 5004,
	NOT_AUTHENTICATED: 5005,
	CROSS_ORIGIN: 5006,
	RATE_LIMITED: 5007,

	BAD_REQUEST: 6001,
	INVALID_FIELD: 6002,
	CONFLICT: 6003,
	NOT_FOUND: 6004
};

/** Codes that mean "the sign-in itself was refused", as opposed to "the service did not answer". */
export const EXPIRED_CODES = new Set([
	ErrorCode.MISSING_TOKEN,
	ErrorCode.INVALID_TOKEN,
	ErrorCode.TOKEN_EXPIRED,
	ErrorCode.PERMISSION_REVOKED,
	ErrorCode.NOT_AUTHENTICATED
]);

const STAGES = [
	[1000, 2000, 'startup'],
	[2000, 3000, 'browser->origin'],
	[3000, 4000, 'local-proxy'],
	[4000, 5000, 'game-server'],
	[5000, 6000, 'sign-in'],
	[6000, 7000, 'request']
];

const STATUS_CODES = {
	400: ErrorCode.BAD_REQUEST,
	401: ErrorCode.NOT_AUTHENTICATED,
	403: ErrorCode.CROSS_ORIGIN,
	404: ErrorCode.NOT_FOUND,
	409: ErrorCode.CONFLICT,
	413: ErrorCode.BAD_REQUEST,
	429: ErrorCode.RATE_LIMITED,
	500: ErrorCode.INTERNAL,
	503: ErrorCode.DASHBOARD_OFFLINE,
	504: ErrorCode.GAME_THREAD_TIMEOUT
};

/** @returns {string} the chain segment the code belongs to, as a technical token. */
export function stageOf(code) {
	const value = Number(code);
	for (const [from, to, name] of STAGES) {
		if (value >= from && value < to) {
			return name;
		}
	}
	return 'unknown';
}

/**
 * The numeric code for an HTTP status, used only when the server did not send one (older build,
 * an intermediary, or a non-JSON body).
 */
export function codeForStatus(status, fallback = ErrorCode.BAD_REQUEST) {
	return STATUS_CODES[status] || fallback;
}

/** Lets a server-provided code win over the status-derived one. */
export function codeOfBody(body, fallback) {
	if (body && Number.isInteger(body.code) && body.code > 0) {
		return body.code;
	}
	return fallback;
}

/**
 * Turns a failure into the compact technical block the welcome sheet expands. Values are technical
 * on purpose: they are meant to be pasted into a report, not read as prose.
 *
 * @returns {{code: number, stage: string, facts: Array<[string, string]>}}
 */
export function describe(error) {
	const code = error && error.code ? Number(error.code) : ErrorCode.BAD_REQUEST;
	const facts = [];
	const endpoint = error && error.endpoint ? String(error.endpoint) : null;
	const status = error && error.status ? String(error.status) : null;
	const machine = error && error.error ? String(error.error) : null;
	const detail = error && error.detail ? String(error.detail) : null;

	facts.push(['endpoint', endpoint || location.pathname + location.search]);
	if (status) {
		facts.push(['http', status]);
	}
	if (machine || detail) {
		facts.push(['error', [machine, detail].filter(Boolean).join(' / ')]);
	}
	facts.push(['hop', stageOf(code)]);
	facts.push(['service', location.origin]);
	facts.push(['port', location.port || (location.protocol === 'https:' ? '443' : '80')]);
	facts.push(['time', new Date().toISOString()]);
	return { code, stage: stageOf(code), facts };
}
