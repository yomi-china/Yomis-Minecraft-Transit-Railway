import { ErrorCode, codeOfBody, codeForStatus } from './errors.js?v=115';

const DATA_ENDPOINT = '/api/data';
const META_ENDPOINT = '/api/meta';
const TRACKS_ENDPOINT = '/api/tracks';
const TRAINS_ENDPOINT = '/api/trains';

const REQUEST_TIMEOUT_MS = 12000;
const TRACKS_TIMEOUT_MS = 6000;
const TRAINS_TIMEOUT_MS = 6000;

export const DataErrorKind = {
	AUTH: 'auth',
	FORBIDDEN: 'forbidden',
	NO_SERVER: 'no_server',
	EDITOR_OFFLINE: 'editor_offline',
	NOT_FOUND: 'not_found',
	INVALID_FIELD: 'invalid_field',
	PAYLOAD_TOO_LARGE: 'payload_too_large',
	BAD_REQUEST: 'bad_request',
	CONFLICT: 'conflict',
	RATE_LIMITED: 'rate_limited',
	UNREACHABLE: 'unreachable',
	ABORTED: 'aborted',
	TIMEOUT: 'timeout',
	BUSY: 'busy'
};

export class DataFailure extends Error {
	/**
	 * @param {string} kind one of DataErrorKind
	 * @param {string} detail short technical description
	 * @param {object|null} [body] the parsed error body
	 * @param {{code?: number, status?: number, error?: string|null, detail?: string|null, endpoint?: string|null}} [info]
	 */
	constructor(kind, detail, body, info = {}) {
		super(kind + (detail ? ': ' + detail : ''));
		this.kind = kind;
		this.body = body || null;
		this.code = info.code || 0;
		this.status = info.status || 0;
		this.error = info.error || null;
		this.detail = info.detail || null;
		this.endpoint = info.endpoint || null;
	}

	/** @returns {string|null} the field the server objected to. */
	get field() {
		return this.body && typeof this.body.field === 'string' ? this.body.field : null;
	}
}

/** One place that turns an HTTP failure into a DataFailure carrying the server's numeric code. */
function httpFailure(path, response, body, kind, detail) {
	return new DataFailure(kind, detail, body, {
		code: codeOfBody(body, codeForStatus(response.status, ErrorCode.BAD_REQUEST)),
		status: response.status,
		error: body && typeof body.error === 'string' ? body.error : null,
		detail: body && typeof body.detail === 'string' ? body.detail : null,
		endpoint: path
	});
}

function networkFailure(path, error, timedOut) {
	return new DataFailure(DataErrorKind.UNREACHABLE, error && error.message, null, {
		code: timedOut ? ErrorCode.NET_TIMEOUT : ErrorCode.NET_UNREACHABLE,
		endpoint: path
	});
}

function parseBody(text) {
	if (!text) {
		return null;
	}
	try {
		const parsed = JSON.parse(text);
		return parsed && typeof parsed === 'object' ? parsed : null;
	} catch (error) {
		return null;
	}
}

async function fetchJson(path, init) {
	const controller = new AbortController();
	const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

	let response;
	try {
		response = await fetch(path, {
			cache: 'no-store',
			credentials: 'same-origin',
			signal: controller.signal,
			...(init || {})
		});
	} catch (error) {
		throw networkFailure(path, error, error && error.name === 'AbortError');
	} finally {
		clearTimeout(timer);
	}

	if (!response.ok) {
		const errorBody = parseBody(await response.text());
		if (response.status === 401) {
			throw httpFailure(path, response, errorBody, DataErrorKind.AUTH, 'HTTP 401');
		}
		if (response.status === 403) {
			throw httpFailure(path, response, errorBody, DataErrorKind.FORBIDDEN, 'HTTP 403');
		}
		if (response.status === 503 && errorBody && errorBody.error === 'web_editor_offline') {
			throw httpFailure(path, response, errorBody, DataErrorKind.EDITOR_OFFLINE, 'HTTP 503');
		}
		if (response.status === 503) {
			throw httpFailure(path, response, errorBody, DataErrorKind.NO_SERVER, 'HTTP 503');
		}
		if (response.status === 429) {
			throw httpFailure(path, response, errorBody, DataErrorKind.RATE_LIMITED, 'HTTP 429');
		}
		if (response.status === 409) {
			throw httpFailure(path, response, errorBody, DataErrorKind.CONFLICT, 'HTTP 409');
		}
		if (response.status === 504) {
			throw httpFailure(path, response, errorBody, DataErrorKind.TIMEOUT, 'HTTP 504');
		}
		if (response.status === 404 && errorBody && (errorBody.error === 'not_found' || errorBody.error === 'train_not_found' || errorBody.error === 'world_not_found')) {
			throw httpFailure(path, response, errorBody, DataErrorKind.NOT_FOUND, 'HTTP 404');
		}
		if (response.status === 400 && errorBody && (errorBody.error === 'invalid_field' || errorBody.error === 'unsupported_field')) {
			throw httpFailure(path, response, errorBody, DataErrorKind.INVALID_FIELD, errorBody.message || 'HTTP 400');
		}
		if (response.status === 413) {
			throw httpFailure(path, response, errorBody, DataErrorKind.PAYLOAD_TOO_LARGE, 'HTTP 413');
		}
		throw httpFailure(path, response, errorBody, DataErrorKind.BAD_REQUEST, 'HTTP ' + response.status);
	}

	try {
		return await response.json();
	} catch (error) {
		throw new DataFailure(DataErrorKind.BAD_REQUEST, 'malformed JSON', null, {
			code: ErrorCode.BAD_REQUEST,
			status: response.status,
			endpoint: path
		});
	}
}

/** @throws {DataFailure} */
export async function fetchData() {
	return await fetchJson(DATA_ENDPOINT);
}

/** @throws {DataFailure} */
export async function fetchMeta() {
	return await fetchJson(META_ENDPOINT);
}

/**
 * @param {string} kind 'station' | 'route' | 'depot'; also the URL segment.
 * @param {string} id   the object's id as published, a string because it can exceed 2^53.
 * @returns {Promise<{changed: string[], warnings: string[], object: object}>}
 * @throws {DataFailure}
 */
export async function patch(kind, id, fields) {
	return await fetchJson('/api/' + encodeURIComponent(kind) + '/' + encodeURIComponent(id), {
		method: 'PATCH',
		headers: { 'Content-Type': 'application/json' },
		body: JSON.stringify(fields)
	});
}

/**
 * Server-authoritative train dispatch action.
 *
 * @param {string} id published train id
 * @param {'emergency_stop'|'resume'|'hold'|'release_hold'} action
 * @param {{world: string, expectedRevision?: number, requestId?: string}} options
 * @returns {Promise<{ok: boolean, changed?: boolean, revision?: number, phase?: string, hold?: boolean}>}
 * @throws {DataFailure}
 */
export async function trainAction(id, action, options) {
	const body = {
		world: options.world,
		action
	};
	if (options.expectedRevision != null && options.expectedRevision !== 0) {
		body.expectedRevision = options.expectedRevision;
	}
	if (options.requestId) {
		body.requestId = options.requestId;
	}
	return await fetchJson('/api/train/' + encodeURIComponent(id), {
		method: 'POST',
		headers: { 'Content-Type': 'application/json' },
		body: JSON.stringify(body)
	});
}

/**
 * @returns {object|null} the world to display: the overworld if loaded, otherwise the first one reported.
 */
export function selectWorld(data) {
	const worlds = data && Array.isArray(data.worlds) ? data.worlds : [];
	if (worlds.length === 0) {
		return null;
	}
	return worlds.find(world => world.dimension === 'minecraft:overworld') || worlds[0];
}

function trackCoordinate(value) {
	return String(Math.round(Number(value) * 10) / 10);
}

/**
 * Viewport-scoped rail geometry. The caller owns cancellation through its own AbortController; a
 * separate timer covers a server/game-thread stall. Errors keep their kind so the overlay can tell
 * "too busy to try now" from "this server does not implement the endpoint".
 *
 * @throws {DataFailure}
 */
export async function fetchTracks(options) {
	const params = new URLSearchParams();
	params.set('world', options.world);
	params.set('minX', trackCoordinate(options.minX));
	params.set('minZ', trackCoordinate(options.minZ));
	params.set('maxX', trackCoordinate(options.maxX));
	params.set('maxZ', trackCoordinate(options.maxZ));
	params.set('detail', String(options.detail));
	if (options.mode && options.mode !== 'all') {
		params.set('mode', options.mode);
	}

	const controller = new AbortController();
	let timedOut = false;
	const timer = setTimeout(() => {
		timedOut = true;
		controller.abort();
	}, TRACKS_TIMEOUT_MS);
	const externalSignal = options.signal;
	const relayAbort = () => controller.abort();
	if (externalSignal) {
		if (externalSignal.aborted) {
			controller.abort();
		} else {
			externalSignal.addEventListener('abort', relayAbort, { once: true });
		}
	}

	let response;
	try {
		response = await fetch(TRACKS_ENDPOINT + '?' + params.toString(), {
			cache: 'no-store',
			credentials: 'same-origin',
			signal: controller.signal
		});
	} catch (error) {
		if (externalSignal && externalSignal.aborted) {
			throw new DataFailure(DataErrorKind.ABORTED, 'aborted');
		}
		if (timedOut) {
			throw new DataFailure(DataErrorKind.TIMEOUT, 'the tracks request timed out', null, {
				code: ErrorCode.NET_TIMEOUT,
				endpoint: TRACKS_ENDPOINT
			});
		}
		throw networkFailure(TRACKS_ENDPOINT, error, false);
	} finally {
		clearTimeout(timer);
		if (externalSignal) {
			externalSignal.removeEventListener('abort', relayAbort);
		}
	}

	const body = parseBody(await response.text().catch(() => ''));

	if (response.status === 401) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.AUTH, 'HTTP 401');
	}
	if (response.status === 403) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.FORBIDDEN, 'HTTP 403');
	}
	if (response.status === 404 && body && body.error === 'world_not_found') {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.NOT_FOUND, 'world_not_found');
	}
	if (response.status === 404 && !body) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.NOT_FOUND, 'track endpoint not found');
	}
	if (response.status === 429 || (body && body.error === 'tracks_busy')) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.BUSY, 'tracks_busy');
	}
	if (response.status === 504 || (body && body.error === 'tracks_timeout')) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.TIMEOUT, 'tracks_timeout');
	}
	if (response.status === 503) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.NO_SERVER, 'HTTP 503');
	}
	if (!response.ok) {
		throw httpFailure(TRACKS_ENDPOINT, response, body, DataErrorKind.BAD_REQUEST, 'HTTP ' + response.status);
	}
	if (!body) {
		throw new DataFailure(DataErrorKind.BAD_REQUEST, 'malformed tracks JSON', null, {
			code: ErrorCode.BAD_REQUEST,
			status: response.status,
			endpoint: TRACKS_ENDPOINT
		});
	}
	return body;
}

/**
 * Live train snapshot. Polling is driven by the caller; this helper only owns the request lifetime
 * and the busy/timeout mapping so the overlay can back off instead of retrying immediately.
 *
 * @throws {DataFailure}
 */
export async function fetchTrains(options) {
	const params = new URLSearchParams();
	params.set('world', options.world);
	params.set('limit', String(options.limit));
	if (options.route && options.route !== 'all') {
		params.set('route', options.route);
	}
	if (options.depot && options.depot !== 'all') {
		params.set('depot', options.depot);
	}

	const controller = new AbortController();
	let timedOut = false;
	const timer = setTimeout(() => {
		timedOut = true;
		controller.abort();
	}, TRAINS_TIMEOUT_MS);
	const externalSignal = options.signal;
	const relayAbort = () => controller.abort();
	if (externalSignal) {
		if (externalSignal.aborted) {
			controller.abort();
		} else {
			externalSignal.addEventListener('abort', relayAbort, { once: true });
		}
	}

	let response;
	try {
		response = await fetch(TRAINS_ENDPOINT + '?' + params.toString(), {
			cache: 'no-store',
			credentials: 'same-origin',
			signal: controller.signal
		});
	} catch (error) {
		if (externalSignal && externalSignal.aborted) {
			throw new DataFailure(DataErrorKind.ABORTED, 'aborted');
		}
		if (timedOut) {
			throw new DataFailure(DataErrorKind.TIMEOUT, 'the trains request timed out', null, {
				code: ErrorCode.NET_TIMEOUT,
				endpoint: TRAINS_ENDPOINT
			});
		}
		throw networkFailure(TRAINS_ENDPOINT, error, false);
	} finally {
		clearTimeout(timer);
		if (externalSignal) {
			externalSignal.removeEventListener('abort', relayAbort);
		}
	}

	const body = parseBody(await response.text().catch(() => ''));

	if (response.status === 401) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.AUTH, 'HTTP 401');
	}
	if (response.status === 403) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.FORBIDDEN, 'HTTP 403');
	}
	if (response.status === 404 && body && body.error === 'world_not_found') {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.NOT_FOUND, 'world_not_found');
	}
	if (response.status === 429 || (body && body.error === 'trains_busy')) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.BUSY, 'trains_busy');
	}
	if (response.status === 504 || (body && body.error === 'trains_timeout')) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.TIMEOUT, 'trains_timeout');
	}
	if (response.status === 503) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.NO_SERVER, 'HTTP 503');
	}
	if (!response.ok) {
		throw httpFailure(TRAINS_ENDPOINT, response, body, DataErrorKind.BAD_REQUEST, 'HTTP ' + response.status);
	}
	if (!body || !Array.isArray(body.trains)) {
		throw new DataFailure(DataErrorKind.BAD_REQUEST, 'malformed trains JSON', null, {
			code: ErrorCode.BAD_REQUEST,
			status: response.status,
			endpoint: TRAINS_ENDPOINT
		});
	}
	return body;
}
