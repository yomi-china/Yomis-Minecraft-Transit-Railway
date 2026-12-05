/**
 * The route stop table, as data rather than DOM.
 *
 * A route's stops live in one model field (`Route.platformIds`), so every change - adding, removing,
 * reordering, and editing the per-stop options - is a whole-table replacement on the wire. Keeping that table
 * in one small module means the payload shape, the unit rounding and the "is this route circular" rule can be
 * checked without a browser, which is where the expensive mistakes live.
 */

/** The model stores dwell and wait times as whole half-seconds, so the UI works in half-second steps. */
export const STOP_TIME_STEP = 0.5;

/** The game's defaults for a stop that has never been configured. */
export const DEFAULT_DWELL_SECONDS = 10;
export const DEFAULT_ADC_SECONDS = 0;

/** Route platform dwell and wait ranges, in seconds, matching `SavedRailBase`. */
export const MIN_DWELL_SECONDS = 0.5;
export const MAX_DWELL_SECONDS = 600;
export const MIN_ADC_SECONDS = 0;
export const MAX_ADC_SECONDS = 600;

/** The server refuses a table longer than this, so the page stops before building one. */
export const MAX_STOPS = 1000;

/** The in-game custom destination field is 128 characters wide. */
export const MAX_DESTINATION_LENGTH = 128;

/**
 * @param {object} stop a route platform from `/api/data`, or a stop the page built itself.
 * @returns {{platformId: string, customDestination: string, stopWithoutOpeningDoors: boolean,
 *            customDwellTime: boolean, dwellTimeSeconds: number, customAdcTime: boolean,
 *            adcTimeSeconds: number}} the canonical editable stop.
 */
export function normalizeStop(stop) {
	const source = stop || {};
	return {
		platformId: source.platformId == null ? '' : String(source.platformId),
		customDestination: typeof source.customDestination === 'string' ? source.customDestination : '',
		stopWithoutOpeningDoors: source.stopWithoutOpeningDoors === true,
		customDwellTime: source.customDwellTime === true,
		dwellTimeSeconds: readSeconds(source.dwellTimeSeconds, DEFAULT_DWELL_SECONDS),
		customAdcTime: source.customAdcTime === true,
		adcTimeSeconds: readSeconds(source.adcTimeSeconds, DEFAULT_ADC_SECONDS)
	};
}

/** @returns {number} a half-second-rounded, in-range dwell or wait time. */
function readSeconds(value, fallback) {
	const number = Number(value);
	if (!Number.isFinite(number)) {
		return fallback;
	}
	return Math.round(number / STOP_TIME_STEP) * STOP_TIME_STEP;
}

/**
 * @param {object|null} route a route payload.
 * @returns {Array<object>} its stop table, normalised, in stop order.
 */
export function stopsFromRoute(route) {
	const table = route && Array.isArray(route.platformIds) ? route.platformIds : [];
	return normalizeStops(table);
}

export function normalizeStops(stops) {
	return (Array.isArray(stops) ? stops : [])
		.filter(stop => stop && stop.platformId != null && String(stop.platformId) !== '')
		.map(normalizeStop);
}

/** @returns {boolean} whether two tables are the same, for the form's dirty check. */
export function stopsEqual(a, b) {
	return JSON.stringify(normalizeStops(a)) === JSON.stringify(normalizeStops(b));
}

/** @param {string|number} platformId @returns {Array<object>} the table with one more stop at the end. */
export function appendStop(stops, platformId) {
	const list = normalizeStops(stops);
	if (list.length >= MAX_STOPS) {
		return list;
	}
	list.push(normalizeStop({ platformId }));
	return list;
}

/** @param {number} index @returns {Array<object>} the table without the stop at `index`. */
export function removeStopAt(stops, index) {
	const list = normalizeStops(stops);
	if (index < 0 || index >= list.length) {
		return list;
	}
	list.splice(index, 1);
	return list;
}

/**
 * Moves one stop to another position, shifting the rest. Out-of-range positions clamp to the ends so a drag
 * that overshoots still does the obvious thing.
 *
 * @returns {Array<object>} a new table, or the same contents when the move is a no-op.
 */
export function moveStop(stops, from, to) {
	const list = normalizeStops(stops);
	if (list.length < 2) {
		return list;
	}
	const source = Math.max(0, Math.min(list.length - 1, Math.round(from)));
	const target = Math.max(0, Math.min(list.length - 1, Math.round(to)));
	if (source === target) {
		return list;
	}
	const [moved] = list.splice(source, 1);
	list.splice(target, 0, moved);
	return list;
}

/** @returns {number} how many times a platform appears in the table (round trips legitimately repeat stops). */
export function stopCount(stops, platformId) {
	const id = String(platformId);
	return (Array.isArray(stops) ? stops : []).filter(stop => String(stop.platformId) === id).length;
}

/** @returns {Array<object>} the table in the exact shape `PATCH /api/route/<id>` accepts as `stops`. */
export function stopsPayload(stops) {
	return normalizeStops(stops).map(stop => ({
		platformId: stop.platformId,
		customDestination: stop.customDestination,
		stopWithoutOpeningDoors: stop.stopWithoutOpeningDoors,
		customDwellTime: stop.customDwellTime,
		dwellTimeSeconds: stop.dwellTimeSeconds,
		customAdcTime: stop.customAdcTime,
		adcTimeSeconds: stop.adcTimeSeconds
	}));
}

/**
 * @param {object} lookup `{platformById, stationById}` from the page's index.
 * @returns {string|null} the id of the station a stop's platform belongs to.
 */
export function stopStationId(stop, lookup) {
	const platform = stop && lookup && lookup.platformById ? lookup.platformById.get(String(stop.platformId)) : null;
	if (!platform || platform.stationId == null) {
		return null;
	}
	return String(platform.stationId);
}

/**
 * The game's own test for a circular route: the first and the last stop are in the same station. A single
 * stop therefore counts as circular, which is exactly what the in-game editor does.
 *
 * @returns {boolean}
 */
export function isCircularStops(stops, lookup) {
	const list = Array.isArray(stops) ? stops : [];
	if (list.length === 0) {
		return false;
	}
	const first = stopStationId(list[0], lookup);
	const last = stopStationId(list[list.length - 1], lookup);
	return first != null && last != null && first === last;
}

/** @returns {string} a stop time with at most one decimal and no trailing zero, for an input value. */
export function formatStopSeconds(value) {
	const number = Number(value);
	if (!Number.isFinite(number)) {
		return '';
	}
	return Number.isInteger(number) ? String(number) : String(number.toFixed(1)).replace(/0$/, '');
}

/**
 * @returns {number} the value an input should store: half-second rounded, or the fallback when it is unusable
 *          or out of range. The game clamps the same way, but silently; the row explains it separately.
 */
export function sanitizeStopSeconds(value, min, max, fallback) {
	const number = Number(value);
	if (!Number.isFinite(number)) {
		return fallback;
	}
	const rounded = Math.round(number / STOP_TIME_STEP) * STOP_TIME_STEP;
	if (rounded < min || rounded > max) {
		return fallback;
	}
	return rounded;
}
