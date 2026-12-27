/**
 * Pure train state: parsing, merging and interpolation.
 *
 * No DOM, no timers, no fetch — the maths that is easy to get subtly wrong and cheap to test in Node.
 * Positions are flat Float64Arrays ([x0, z0, x1, z1, ...]) to avoid allocating one object per car per frame.
 */

const PREDICT_LIMIT_MS = 1200;
const MIN_PREDICT_MS = 120;
const MIN_DURATION_MS = 80;
const MAX_DURATION_MS = 15000;
const CENTER_EPSILON = 1e-6;
const VELOCITY_EPSILON = 1e-9;

function number(value, fallback) {
	const parsed = Number(value);
	return Number.isFinite(parsed) ? parsed : fallback;
}

function toId(value) {
	return value == null ? null : String(value);
}

function finiteArray(raw) {
	if (!Array.isArray(raw) || raw.length === 0 || raw.length % 2 !== 0) {
		return null;
	}
	const out = new Float64Array(raw.length);
	for (let i = 0; i < raw.length; i++) {
		const value = Number(raw[i]);
		if (!Number.isFinite(value)) {
			return null;
		}
		out[i] = value;
	}
	return out;
}

/**
 * @returns {object|null} a validated record, or null when the payload cannot be drawn safely.
 */
export function parseTrain(raw) {
	if (!raw || raw.id == null) {
		return null;
	}
	const centers = finiteArray(raw.centers);
	if (!centers) {
		return null;
	}
	const cars = Number(raw.cars);
	if (!Number.isInteger(cars) || cars < 1 || centers.length !== cars * 2) {
		return null;
	}
	const spacing = Math.max(1, Math.round(number(raw.spacing, 1)));
	const width = Math.max(1, Math.round(number(raw.width, spacing * 0.08)));
	const kind = raw.nextStopKind;
	const nextStopId = toId(raw.nextStopId != null ? raw.nextStopId : raw.nextPlatformId);
	return {
		id: String(raw.id),
		sidingId: toId(raw.sidingId),
		routeId: toId(raw.routeId),
		depotId: toId(raw.depotId),
		nextStopId,
		nextStopKind: kind === 'platform' || kind === 'siding' || kind === 'none'
			? kind
			: nextStopId == null ? 'none' : 'platform',
		cars,
		spacing,
		width,
		color: Math.trunc(number(raw.color, 0)),
		speed: number(raw.speed, 0),
		doors: number(raw.doors, 0),
		onRoute: Boolean(raw.onRoute),
		manual: Boolean(raw.manual),
		reversed: Boolean(raw.reversed),
		emergency: raw.emergency === 'braking' || raw.emergency === 'holding' ? raw.emergency : 'none',
		hold: raw.hold === true,
		dispatchRevision: Number(raw.dispatchRevision) || 0,
		dispatchBy: typeof raw.dispatchBy === 'string' ? raw.dispatchBy : '',
		shunting: raw.shunting === true,
		heading: number(raw.heading, 0),
		centers,
		toCenters: centers,
		fromCenters: centers,
		startVelocity: null,
		endVelocity: null,
		start: 0,
		duration: 0,
		receivedAt: 0
	};
}

export function sameCenters(a, b) {
	if (!a || !b || a.length !== b.length) {
		return false;
	}
	for (let i = 0; i < a.length; i++) {
		if (Math.abs(a[i] - b[i]) > CENTER_EPSILON) {
			return false;
		}
	}
	return true;
}

/**
 * Merge a full payload into the previous record map.
 *
 * @param {Map<string, object>} previous records from the last payload
 * @param {Array<object>} incoming raw trains
 * @param {number} now performance.now() at arrival
 * @param {number} frameDurationMs expected time until the next payload
 * @returns {{records: Map<string, object>, moved: boolean}} the new map and whether anything moved
 */
function applyOne(records, lookup, raw, now, duration) {
	const next = parseTrain(raw);
	if (!next) {
		return false;
	}
	const before = lookup ? lookup.get(next.id) : null;
	const compatible = before != null
		&& before.cars === next.cars
		&& before.reversed === next.reversed
		&& before.toCenters.length === next.centers.length;

	if (compatible) {
		const changed = !sameCenters(before.toCenters, next.centers);
		if (!changed) {
			next.fromCenters = new Float64Array(next.centers);
			next.start = now;
			next.duration = 0;
			next.receivedAt = now;
			records.set(next.id, next);
			return false;
		}

		next.fromCenters = currentCenters(before, now);
		let startVelocity = currentVelocity(before, now);
		if (!hasVelocity(startVelocity)) {
			// A train that was already moving but has no previous curve (first frame after spawn, after a
			// 10 s full resync, or after a long idle) must not ease in from a standstill: start from the
			// observed secant, otherwise it visibly lags behind the data for a whole frame.
			startVelocity = before.speed > 0
				? secantVelocity(next.fromCenters, next.centers, duration)
				: zeroVelocity(next.centers.length);
		}
		next.startVelocity = projectVelocity(
			clampVelocity(startVelocity, Math.max(before.speed, next.speed)),
			next.fromCenters, next.centers, Math.max(before.speed, next.speed));
		next.endVelocity = endVelocityFor(next.fromCenters, next.centers, next.startVelocity, duration, next.speed);
		next.start = now;
		next.duration = duration;
		next.receivedAt = now;
		records.set(next.id, next);
		return true;
	}

	next.fromCenters = new Float64Array(next.centers);
	next.start = now;
	next.duration = 0;
	next.receivedAt = now;
	records.set(next.id, next);
	return false;
}

function clampDuration(frameDurationMs) {
	return Math.min(MAX_DURATION_MS, Math.max(MIN_DURATION_MS, frameDurationMs));
}

/**
 * Rebuild the record map from a full payload.
 *
 * @param {Map<string, object>} previous records from the last payload
 * @param {Array<object>} incoming raw trains
 * @param {number} now performance.now() at arrival
 * @param {number} frameDurationMs expected time until the next payload
 * @returns {{records: Map<string, object>, moved: boolean}} the new map and whether anything moved
 */
export function mergeTrains(previous, incoming, now, frameDurationMs) {
	const records = new Map();
	const duration = clampDuration(frameDurationMs);
	let moved = false;

	for (const raw of Array.isArray(incoming) ? incoming : []) {
		moved = applyOne(records, previous, raw, now, duration) || moved;
	}

	return { records, moved };
}

/**
 * Merge a delta frame: listed trains are updated, {@code gone} ids are removed, everything else is kept.
 *
 * @param {Map<string, object>} previous records from the previous frame
 * @param {Array<object>} incoming changed trains
 * @param {Array<string>} gone ids that disappeared
 * @returns {{records: Map<string, object>, moved: boolean}}
 */
export function mergeFrame(previous, incoming, gone, now, frameDurationMs) {
	const records = new Map(previous || []);
	const duration = clampDuration(frameDurationMs);
	let moved = false;

	for (const id of Array.isArray(gone) ? gone : []) {
		records.delete(String(id));
	}
	for (const raw of Array.isArray(incoming) ? incoming : []) {
		moved = applyOne(records, records, raw, now, duration) || moved;
	}

	return { records, moved };
}

/**
 * @returns {Float64Array} interpolated car centres at {@code now}. Returns the stored target array when
 * the record is static, so the common stopped-train path allocates nothing.
 */
export function currentCenters(record, now) {
	if (!record || !record.toCenters) {
		return new Float64Array(0);
	}
	if (record.duration <= 0 || !record.startVelocity || !record.endVelocity) {
		return record.toCenters;
	}
	const elapsed = now - record.start;
	if (elapsed < record.duration) {
		const t = Math.max(0, elapsed / record.duration);
		return hermiteCenters(record.fromCenters, record.toCenters, record.startVelocity, record.endVelocity, record.duration, t);
	}
	const extra = Math.min(elapsed - record.duration, predictLimit(record.duration));
	const out = new Float64Array(record.toCenters.length);
	const velocity = record.endVelocity;
	for (let i = 0; i < out.length; i++) {
		out[i] = record.toCenters[i] + velocity[i] * extra;
	}
	return out;
}

/**
 * Velocity of the current interpolation segment at {@code now}, in blocks per millisecond. Returns
 * null for a static record. At segment boundaries this is exactly the end velocity the next segment
 * starts from, so {@link currentCenters} is C1 rather than the piecewise-linear path that used to
 * make acceleration and cornering look stepped.
 */
export function currentVelocity(record, now) {
	if (!record || record.duration <= 0 || !record.startVelocity || !record.endVelocity) {
		return null;
	}
	const duration = record.duration;
	const elapsed = now - record.start;
	if (elapsed <= 0) {
		return new Float64Array(record.startVelocity);
	}
	if (elapsed >= duration) {
		return new Float64Array(record.endVelocity);
	}
	const t = elapsed / duration;
	const t2 = t * t;
	const dh00 = 6 * t2 - 6 * t;
	const dh10 = 3 * t2 - 4 * t + 1;
	const dh01 = -6 * t2 + 6 * t;
	const dh11 = 3 * t2 - 2 * t;
	const from = record.fromCenters;
	const to = record.toCenters;
	const v0 = record.startVelocity;
	const v1 = record.endVelocity;
	const out = new Float64Array(to.length);
	for (let i = 0; i < out.length; i++) {
		out[i] = (dh00 * from[i] + dh01 * to[i]) / duration + dh10 * v0[i] + dh11 * v1[i];
	}
	return out;
}

/**
 * Camera/one-car heading. Uses the interpolation velocity when the train is moving, so a single car
 * turns continuously instead of snapping to the last sampled {@code heading}.
 */
export function headingAt(record, now) {
	const velocity = currentVelocity(record, now);
	if (velocity && Math.hypot(velocity[0], velocity[1]) > VELOCITY_EPSILON) {
		return Math.atan2(velocity[1], velocity[0]);
	}
	return record ? record.heading : 0;
}

function predictLimit(duration) {
	return Math.min(PREDICT_LIMIT_MS, Math.max(MIN_PREDICT_MS, duration * 1.2));
}

function hermiteCenters(from, to, v0, v1, duration, t) {
	const t2 = t * t;
	const t3 = t2 * t;
	const h00 = 2 * t3 - 3 * t2 + 1;
	const h10 = t3 - 2 * t2 + t;
	const h01 = -2 * t3 + 3 * t2;
	const h11 = t3 - t2;
	const out = new Float64Array(to.length);
	for (let i = 0; i < out.length; i++) {
		out[i] = h00 * from[i] + h10 * duration * v0[i] + h01 * to[i] + h11 * duration * v1[i];
	}
	return out;
}

function zeroVelocity(length) {
	return new Float64Array(length);
}

function hasVelocity(velocity) {
	if (!velocity) {
		return false;
	}
	for (let i = 0; i < velocity.length; i++) {
		if (Math.abs(velocity[i]) > VELOCITY_EPSILON) {
			return true;
		}
	}
	return false;
}

function secantVelocity(from, to, duration) {
	const out = new Float64Array(to.length);
	const d = Math.max(1, duration);
	for (let i = 0; i < out.length; i++) {
		out[i] = (to[i] - from[i]) / d;
	}
	return out;
}

function maxSpeed(speed) {
	return Math.max(0, Number(speed) || 0) * 20 / 1000 * 1.25;
}

function clampVelocity(velocity, speed) {
	const max = maxSpeed(speed);
	const out = new Float64Array(velocity.length);
	for (let i = 0; i < velocity.length; i += 2) {
		let x = velocity[i];
		let z = velocity[i + 1];
		const length = Math.hypot(x, z);
		if (!(max > 0)) {
			x = 0;
			z = 0;
		} else if (length > max) {
			const scale = max / length;
			x *= scale;
			z *= scale;
		}
		out[i] = x;
		out[i + 1] = z;
	}
	return out;
}

/**
 * Removes the lateral component of the start velocity: only the part along this segment's chord is
 * kept. Without this, {@code v1 = 2 * secant - v0} flips that lateral component every frame, which
 * makes the train wag left and right even on a perfectly straight rail.
 */
function projectVelocity(velocity, from, to, speed) {
	const out = new Float64Array(to.length);
	const max = maxSpeed(speed);
	for (let i = 0; i < out.length; i += 2) {
		const dx = to[i] - from[i];
		const dz = to[i + 1] - from[i + 1];
		const travel = Math.hypot(dx, dz);
		if (travel < 1e-9 || !(max > 0)) {
			continue;
		}
		const dirX = dx / travel;
		const dirZ = dz / travel;
		const along = Math.max(0, Math.min(max, velocity[i] * dirX + velocity[i + 1] * dirZ));
		out[i] = dirX * along;
		out[i + 1] = dirZ * along;
	}
	return out;
}

/**
 * Picks the end velocity so each segment is a constant-acceleration curve from the current velocity:
 * {@code v1 = 2 * secant - v0}. Both ends point along the segment chord (the lateral part was removed
 * by {@link projectVelocity}), so speed is continuous and corners cannot cause a sideways wag.
 */
function endVelocityFor(from, to, v0, duration, speed) {
	const out = new Float64Array(to.length);
	const d = Math.max(1, duration);
	const max = maxSpeed(speed);
	for (let i = 0; i < out.length; i += 2) {
		const dx = to[i] - from[i];
		const dz = to[i + 1] - from[i + 1];
		let x = 2 * (dx / d) - v0[i];
		let z = 2 * (dz / d) - v0[i + 1];
		const v0Length = Math.hypot(v0[i], v0[i + 1]);
		const travel = Math.hypot(dx, dz);
		if (v0Length > 0 && travel < v0Length * d * 0.6 && x * v0[i] + z * v0[i + 1] < 0) {
			x = 0;
			z = 0;
		}
		const length = Math.hypot(x, z);
		if (!(max > 0)) {
			x = 0;
			z = 0;
		} else if (length > max) {
			const scale = max / length;
			x *= scale;
			z *= scale;
		}
		out[i] = x;
		out[i + 1] = z;
	}
	return out;
}

/**
 * @returns {Float64Array|null} per-coordinate velocity in blocks per millisecond, clamped to a little
 * over the train's own speed so a snap in the data cannot launch it across the map.
 */
export function estimateVelocity(previousPoints, nextPoints, elapsedMs, speed) {
	const limit = Math.max(0, speed) * 20 / 1000 * 1.25;
	if (!(limit > 0) || !previousPoints || !nextPoints || previousPoints.length !== nextPoints.length) {
		return null;
	}
	const out = new Float64Array(nextPoints.length);
	const elapsed = Math.max(1, elapsedMs);
	for (let i = 0; i < out.length; i += 2) {
		let x = (nextPoints[i] - previousPoints[i]) / elapsed;
		let z = (nextPoints[i + 1] - previousPoints[i + 1]) / elapsed;
		const length = Math.hypot(x, z);
		if (length > limit) {
			const scale = limit / length;
			x *= scale;
			z *= scale;
		}
		out[i] = x;
		out[i + 1] = z;
	}
	return out;
}

export function centerOf(record, points) {
	const length = points ? points.length : 0;
	if (length < 2) {
		return { x: 0, z: 0 };
	}
	if (record && record.cars === 1) {
		return { x: points[0], z: points[1] };
	}
	let x = 0;
	let z = 0;
	for (let i = 0; i < length; i += 2) {
		x += points[i];
		z += points[i + 1];
	}
	const count = length / 2;
	return { x: x / count, z: z / count };
}

export function clamp(value, min, max) {
	return Math.min(max, Math.max(min, value));
}
