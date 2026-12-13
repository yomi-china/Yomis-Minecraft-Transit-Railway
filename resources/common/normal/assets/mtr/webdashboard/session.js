import { ErrorCode, codeOfBody, codeForStatus } from './errors.js?v=115';

const LOGIN_ENDPOINT = '/api/login';
const LOGOUT_ENDPOINT = '/api/logout';
const SESSION_ENDPOINT = '/api/session';
const STATUS_ENDPOINT = '/api/status';
const REQUEST_TIMEOUT_MS = 5000;

const TOKEN_FRAGMENT_PREFIX = '#token=';

export const SessionError = {
	UNREACHABLE: 'unreachable',
	REJECTED: 'rejected'
};

export class SessionFailure extends Error {
	/**
	 * @param {string} kind one of SessionError
	 * @param {string} detail short technical description
	 * @param {{code?: number, status?: number, error?: string|null, detail?: string|null, endpoint?: string|null}} [info]
	 */
	constructor(kind, detail, info = {}) {
		super(kind + (detail ? ': ' + detail : ''));
		this.kind = kind;
		this.code = info.code || 0;
		this.status = info.status || 0;
		this.error = info.error || null;
		this.detail = info.detail || null;
		this.endpoint = info.endpoint || null;
	}
}

async function request(path, options = {}) {
	const controller = new AbortController();
	const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

	try {
		return await fetch(path, {
			cache: 'no-store',
			credentials: 'same-origin',
			signal: controller.signal,
			...options
		});
	} catch (error) {
		const timedOut = error && error.name === 'AbortError';
		throw new SessionFailure(SessionError.UNREACHABLE, timedOut ? 'the request timed out' : String(error && error.message), {
			code: timedOut ? ErrorCode.NET_TIMEOUT : ErrorCode.NET_UNREACHABLE,
			endpoint: path
		});
	} finally {
		clearTimeout(timer);
	}
}

/** Best-effort JSON body: a 503 from the proxy is JSON, a Jetty 404 is not. */
async function readBody(response) {
	try {
		const parsed = await response.json();
		return parsed && typeof parsed === 'object' ? parsed : null;
	} catch (error) {
		return null;
	}
}

function httpFailure(kind, path, response, body, message) {
	return new SessionFailure(kind, message, {
		code: codeOfBody(body, codeForStatus(response.status, ErrorCode.BAD_REQUEST)),
		status: response.status,
		error: body && typeof body.error === 'string' ? body.error : null,
		detail: body && typeof body.detail === 'string' ? body.detail : null,
		endpoint: path
	});
}

async function getJson(path) {
	const response = await request(path);
	if (!response.ok) {
		throw httpFailure(SessionError.UNREACHABLE, path, response, await readBody(response), 'HTTP ' + response.status);
	}
	const parsed = await readBody(response);
	if (!parsed) {
		throw new SessionFailure(SessionError.UNREACHABLE, 'malformed response', {
			code: ErrorCode.BAD_REQUEST,
			status: response.status,
			endpoint: path
		});
	}
	return parsed;
}

/**
 * @returns {Promise<{authenticated: boolean, canEdit: boolean, username: string|null}>}
 * @throws {SessionFailure} with kind UNREACHABLE when the service did not answer usefully.
 */
export async function fetchSession() {
	return await getJson(SESSION_ENDPOINT);
}

/**
 * @returns {Promise<{version: string, port: number, lanAccess: boolean}>}
 * @throws {SessionFailure}
 */
export async function fetchStatus() {
	return await getJson(STATUS_ENDPOINT);
}

/**
 * @throws {SessionFailure} with kind REJECTED when the server refused the token (the code says
 *         why), or UNREACHABLE when it could not be reached at all.
 */
export async function login(token) {
	const response = await request(LOGIN_ENDPOINT, {
		method: 'POST',
		headers: { 'Content-Type': 'application/json' },
		body: JSON.stringify({ token })
	});

	if (response.status === 401 || response.status === 400 || response.status === 403) {
		const body = await readBody(response);
		throw httpFailure(SessionError.REJECTED, LOGIN_ENDPOINT, response, body, 'HTTP ' + response.status);
	}
	if (!response.ok) {
		const body = await readBody(response);
		throw httpFailure(SessionError.UNREACHABLE, LOGIN_ENDPOINT, response, body, 'HTTP ' + response.status);
	}
	const parsed = await readBody(response);
	if (!parsed) {
		throw new SessionFailure(SessionError.UNREACHABLE, 'malformed response', {
			code: ErrorCode.BAD_REQUEST,
			status: response.status,
			endpoint: LOGIN_ENDPOINT
		});
	}
	return parsed;
}

/**
 * @returns {Promise<boolean>} true when the server confirmed the sign-out.
 */
export async function logout() {
	try {
		const response = await request(LOGOUT_ENDPOINT, { method: 'POST' });
		return response.ok;
	} catch (error) {
		console.warn('[MTR-WebDashboard] Sign-out request failed:', error);
		return false;
	}
}

/**
 * @returns {string|null} the sign-in token from the URL fragment, if there is one.
 */
export function readTokenFromUrl() {
	const hash = window.location.hash;
	if (!hash.startsWith(TOKEN_FRAGMENT_PREFIX)) {
		return null;
	}
	const token = hash.substring(TOKEN_FRAGMENT_PREFIX.length).trim();
	return token.length > 0 ? token : null;
}

export function clearTokenFromUrl() {
	if (window.location.hash) {
		window.history.replaceState(null, '', window.location.pathname + window.location.search);
	}
}
