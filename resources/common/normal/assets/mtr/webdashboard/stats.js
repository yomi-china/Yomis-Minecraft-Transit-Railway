// Controller for the statistics dialog. Every figure is aggregated from the world the dashboard has
// already loaded, so opening the dialog never asks the server to scan anything.
//
// The panel is built around the network itself: stations are placed from their platforms' world
// coordinates and every route is drawn in stop order, so the map is the player's own layout drawn as a
// signal diagram. The figures sit beside it as a departure board and a per-mode table.

import { f, t } from './i18n.js?v=114';
import { MODES, formatName } from './lists.js?v=114';

const SVG_NS = 'http://www.w3.org/2000/svg';
const countFormatter = new Intl.NumberFormat();

const FOCUSABLE = 'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

const el = {
	trigger: null,
	backdrop: null,
	dialog: null,
	close: null,
	body: null
};

let getSnapshot = () => ({ world: null, index: null });
let isOpen = false;
let lastFocus = null;
let closeTimer = 0;
let revealFrame = 0;

function buildText(tag, className, text) {
	const element = document.createElement(tag);
	if (className) {
		element.className = className;
	}
	element.textContent = text;
	return element;
}

function formatLength(value) {
	const rounded = Math.round(value * 10) / 10;
	return f('statsLength', Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1));
}

function platformLabel(platform, index) {
	const name = formatName(platform.name) || t('untitled');
	const station = platform.stationId && index.stationById ? index.stationById.get(platform.stationId) : null;
	const stationName = station ? formatName(station.name) : '';
	return stationName ? stationName + ' · ' + name : name;
}

function sidingLabel(siding, index) {
	const name = formatName(siding.name) || t('untitled');
	const depot = siding.depotId && index.depotById ? index.depotById.get(siding.depotId) : null;
	const depotName = depot ? formatName(depot.name) : '';
	return depotName ? depotName + ' · ' + name : name;
}

/** Equal lengths are broken by name so a refresh cannot swap two records at random. */
function longer(current, candidate) {
	if (!current) {
		return candidate;
	}
	if (candidate.length !== current.length) {
		return candidate.length > current.length ? candidate : current;
	}
	return candidate.name < current.name ? candidate : current;
}

/** @returns {Array<object>} one record per transport mode, skipping modes with nothing to count. */
function collectModes(world, index) {
	const modes = new Map(MODES.map(mode => [mode, {
		mode,
		platforms: index.modeCounts.platforms.get(mode) || 0,
		sidings: index.modeCounts.sidings.get(mode) || 0,
		tracks: 0,
		longestPlatform: null,
		longestSiding: null
	}]));

	const railStats = world.railStats || {};
	modes.forEach(record => {
		const rails = railStats[record.mode];
		if (!rails) {
			return;
		}
		record.tracks = Number(rails.count) || 0;
	});

	(world.platforms || []).forEach(platform => {
		const record = modes.get(platform.transportMode);
		if (!record || !Number.isFinite(platform.length)) {
			return;
		}
		record.longestPlatform = longer(record.longestPlatform, {
			length: platform.length,
			name: platformLabel(platform, index)
		});
	});

	(world.sidings || []).forEach(siding => {
		const record = modes.get(siding.transportMode);
		if (!record || !Number.isFinite(siding.railLength)) {
			return;
		}
		record.longestSiding = longer(record.longestSiding, {
			length: siding.railLength,
			name: sidingLabel(siding, index)
		});
	});

	return Array.from(modes.values()).filter(record => record.platforms > 0 || record.sidings > 0 || record.tracks > 0);
}

/* ------------------------------------------------------------------ the atlas */

/**
 * One point per station. Platforms carry the real world position of the stop, so their average is a
 * better anchor than the area corners (which are (0,0) for a station that was never given an area).
 * @returns {Map<string, {id: string, x: number, z: number, name: string, platforms: number}>}
 */
function stationCenters(world) {
	const sums = new Map();
	let platformCount = new Map();
	(world.platforms || []).forEach(platform => {
		const stationId = platform.stationId == null ? null : String(platform.stationId);
		if (stationId == null || !Number.isFinite(platform.midX) || !Number.isFinite(platform.midZ)) {
			return;
		}
		const entry = sums.get(stationId) || { x: 0, z: 0, n: 0 };
		entry.x += platform.midX;
		entry.z += platform.midZ;
		entry.n += 1;
		sums.set(stationId, entry);
	});

	const points = new Map();
	(world.stations || []).forEach(station => {
		const id = String(station.id);
		const sum = sums.get(id);
		let x = null;
		let z = null;
		if (sum && sum.n > 0) {
			x = sum.x / sum.n;
			z = sum.z / sum.n;
		} else if (station.corner1 && station.corner2) {
			const c1 = station.corner1;
			const c2 = station.corner2;
			if (c1.x !== 0 || c1.z !== 0 || c2.x !== 0 || c2.z !== 0) {
				x = (c1.x + c2.x) / 2;
				z = (c1.z + c2.z) / 2;
			}
		}
		if (x == null || !Number.isFinite(x) || !Number.isFinite(z)) {
			return;
		}
		let area = null;
		const c1 = station.corner1;
		const c2 = station.corner2;
		if (c1 && c2 && (c1.x !== 0 || c1.z !== 0 || c2.x !== 0 || c2.z !== 0)) {
			area = {
				x1: Math.min(c1.x, c2.x),
				z1: Math.min(c1.z, c2.z),
				x2: Math.max(c1.x, c2.x),
				z2: Math.max(c1.z, c2.z)
			};
		}
		points.set(id, {
			id,
			x,
			z,
			area,
			name: formatName(station.name) || t('untitled'),
			platforms: sum ? sum.n : 0
		});
	});
	return points;
}

/** @returns {Array<{d: string, color: string, name: string}>} one polyline per route, in stop order. */
function routePaths(world, index, centers, dark) {
	const paths = [];
	(world.routes || []).forEach(route => {
		const stops = Array.isArray(route.platformIds) ? route.platformIds : [];
		const points = [];
		stops.forEach(entry => {
			const platformId = entry && typeof entry === 'object' ? (entry.platformId ?? entry.id) : entry;
			const platform = platformId == null || !index.platformById ? null : index.platformById.get(String(platformId));
			const point = platform && platform.stationId != null ? centers.get(String(platform.stationId)) : null;
			if (!point) {
				return;
			}
			if (points.length > 0 && points[points.length - 1].id === point.id) {
				return;
			}
			points.push(point);
		});
		if (points.length < 2) {
			return;
		}
		paths.push({ points, color: readableRouteColor(route.color, dark), name: formatName(route.name) || t('untitled') });
	});
	return paths;
}

/** Near-black or near-white route colours have to be pulled toward the card, or the line disappears. */
function readableRouteColor(value, dark) {
	const color = Number(value) || 0;
	if (!color) {
		return 'var(--ui-accent-text)';
	}
	let r = (color >> 16) & 255;
	let g = (color >> 8) & 255;
	let b = color & 255;
	const luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
	if (dark && luminance < 46) {
		r = blend(r, 255, 0.55);
		g = blend(g, 255, 0.55);
		b = blend(b, 255, 0.55);
	} else if (!dark && luminance > 205) {
		r = blend(r, 0, 0.42);
		g = blend(g, 0, 0.42);
		b = blend(b, 0, 0.42);
	}
	return 'rgb(' + r + ',' + g + ',' + b + ')';
}

function blend(from, to, amount) {
	return Math.round(from + (to - from) * amount);
}

function svgNode(tag, attributes) {
	const node = document.createElementNS(SVG_NS, tag);
	Object.keys(attributes).forEach(key => node.setAttribute(key, attributes[key]));
	return node;
}

function buildAtlas(world, index, width, height) {
	const centers = stationCenters(world);
	const stations = Array.from(centers.values());
	if (stations.length === 0) {
		return buildText('p', 'stats-atlas__empty', t('statsAtlasEmpty'));
	}

	let minX = Infinity;
	let maxX = -Infinity;
	let minZ = Infinity;
	let maxZ = -Infinity;
	stations.forEach(point => {
		minX = Math.min(minX, point.x);
		maxX = Math.max(maxX, point.x);
		minZ = Math.min(minZ, point.z);
		maxZ = Math.max(maxZ, point.z);
	});
	const spanX = Math.max(1, maxX - minX);
	const spanZ = Math.max(1, maxZ - minZ);
	const scale = Math.min((width - 32) / spanX, (height - 32) / spanZ);
	const centerX = (minX + maxX) / 2;
	const centerZ = (minZ + maxZ) / 2;
	const project = point => [
		width / 2 + (point.x - centerX) * scale,
		height / 2 + (point.z - centerZ) * scale
	];

	const dark = typeof document !== 'undefined' && document.body.dataset.theme !== 'light';
	const routes = routePaths(world, index, centers, dark);

	const svg = svgNode('svg', {
		class: 'stats-atlas__svg',
		viewBox: '0 0 ' + width + ' ' + height,
		role: 'img',
		'aria-label': f('statsAtlasAria', stations.length, (world.routes || []).length)
	});

	const grid = svgNode('pattern', { id: 'stats-atlas-grid', width: 24, height: 24, patternUnits: 'userSpaceOnUse' });
	grid.append(svgNode('path', { d: 'M24 0H0V24', fill: 'none', class: 'stats-atlas__grid-line' }));
	svg.append(grid);
	svg.append(svgNode('rect', { width, height, fill: 'url(#stats-atlas-grid)', class: 'stats-atlas__grid' }));

	// Station areas first: they are the player's own footprints, and they anchor the lines in real geography.
	stations.forEach(station => {
		if (!station.area) {
			return;
		}
		const [x, y] = project({ x: station.area.x1, z: station.area.z1 });
		const [x2, y2] = project({ x: station.area.x2, z: station.area.z2 });
		svg.append(svgNode('rect', {
			x: x.toFixed(1),
			y: y.toFixed(1),
			width: Math.max(2, x2 - x).toFixed(1),
			height: Math.max(2, y2 - y).toFixed(1),
			class: 'stats-atlas__area'
		}));
	});

	routes.forEach((route, routeIndex) => {
		const d = route.points
			.map((point, pointIndex) => {
				const [x, y] = project(point);
				return (pointIndex === 0 ? 'M' : 'L') + x.toFixed(1) + ' ' + y.toFixed(1);
			})
			.join('');
		const path = svgNode('path', {
			d,
			class: 'stats-atlas__route',
			stroke: route.color
		});
		const title = svgNode('title', {});
		title.textContent = route.name;
		path.append(title);
		path.style.transitionDelay = Math.min(routeIndex * 45, 280) + 'ms';
		svg.append(path);
	});

	stations.forEach(station => {
		const [x, y] = project(station);
		const radius = 3.4 + Math.min(6, station.platforms) * 0.6;
		const node = svgNode('g', { class: 'stats-atlas__node' });
		const ring = svgNode('circle', {
			cx: x.toFixed(1),
			cy: y.toFixed(1),
			r: (radius + 3.5).toFixed(1),
			class: 'stats-atlas__ring'
		});
		const dot = svgNode('circle', {
			cx: x.toFixed(1),
			cy: y.toFixed(1),
			r: radius.toFixed(1),
			class: 'stats-atlas__station'
		});
		const hit = svgNode('circle', {
			cx: x.toFixed(1),
			cy: y.toFixed(1),
			r: 12,
			class: 'stats-atlas__hit'
		});
		hit.dataset.name = station.name;
		node.append(ring, dot, hit);
		svg.append(node);
	});

	// Scale bar: a map needs one, and it answers "how big is this network" without a number in the board.
	const targetPixels = 92;
	const steps = [10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000];
	const blockStep = steps.find(step => step * scale >= targetPixels) || steps[steps.length - 1];
	const barWidth = blockStep * scale;
	if (barWidth >= 36 && barWidth <= width - 40) {
		const barX = 16;
		const barY = height - 16;
		const bar = svgNode('g', { class: 'stats-atlas__scale' });
		bar.append(svgNode('path', {
			d: 'M' + barX + ' ' + barY + 'h' + barWidth.toFixed(1) + 'M' + barX + ' ' + (barY - 4) + 'v4M'
				+ (barX + barWidth).toFixed(1) + ' ' + (barY - 4) + 'v4'
		}));
		const caption = svgNode('text', { x: barX, y: barY - 8, class: 'stats-atlas__scale-label' });
		caption.textContent = f('statsLength', String(blockStep));
		bar.append(caption);
		svg.append(bar);
	}

	return svg;
}

/* ------------------------------------------------------------------ the figures */

function buildLedger(totals) {
	const board = document.createElement('div');
	board.className = 'stats-ledger';
	[
		['statsTrackSegments', totals.tracks, true],
		['tabStations', totals.stations, false],
		['sectionPlatforms', totals.platforms, false],
		['tabRoutes', totals.routes, false],
		['tabDepots', totals.depots, false],
		['sectionSidings', totals.sidings, false]
	].forEach(([key, value, primary]) => {
		const row = document.createElement('div');
		row.className = 'stats-ledger__row' + (primary ? ' is-primary' : '');
		row.append(
			buildText('span', 'stats-ledger__label', t(key)),
			buildText('b', 'stats-ledger__value', countFormatter.format(value))
		);
		board.append(row);
	});
	return board;
}

function buildRecord(entry) {
	const cell = document.createElement('span');
	cell.className = 'stats-table__record';
	if (!entry) {
		cell.append(buildText('span', 'stats-table__record-name', '—'));
		return cell;
	}
	const name = buildText('span', 'stats-table__record-name', entry.name);
	name.title = entry.name;
	cell.append(name, buildText('span', 'stats-table__record-value', formatLength(entry.length)));
	return cell;
}

function buildTable(modes) {
	const table = document.createElement('table');
	table.className = 'stats-table';

	const colgroup = document.createElement('colgroup');
	[18, 9, 9, 10, 27, 27].forEach(percent => {
		const col = document.createElement('col');
		col.style.width = percent + '%';
		colgroup.append(col);
	});
	table.append(colgroup);

	const head = table.createTHead();
	const headRow = head.insertRow();
	['statsTransport', 'sectionPlatforms', 'sectionSidings', 'statsTrackSegments', 'statsLongestPlatform', 'statsLongestSiding']
		.forEach((key, column) => {
			const cell = document.createElement('th');
			cell.scope = 'col';
			cell.className = column === 0 ? '' : column < 4 ? 'is-numeric' : 'is-record';
			cell.textContent = t(key);
			headRow.append(cell);
		});

	const body = table.createTBody();
	modes.forEach(record => {
		const row = body.insertRow();
		const name = document.createElement('th');
		name.scope = 'row';
		name.textContent = t('mode' + record.mode);
		row.append(name);

		[record.platforms, record.sidings, record.tracks].forEach((value, column) => {
			const cell = row.insertCell();
			cell.className = 'is-numeric';
			cell.textContent = countFormatter.format(value);
			if (column === 2) {
				cell.classList.add('stats-table__tracks');
			}
		});

		const platform = row.insertCell();
		platform.className = 'is-record';
		platform.append(buildRecord(record.longestPlatform));

		const siding = row.insertCell();
		siding.className = 'is-record';
		siding.append(buildRecord(record.longestSiding));
	});

	return table;
}

/* ------------------------------------------------------------------ the dialog */

function render(world, index) {
	if (!el.body) {
		return;
	}
	if (!world) {
		el.body.replaceChildren(buildText('p', 'stats-empty', t('dataUnavailable')));
		return;
	}

	const modes = collectModes(world, index);
	const totals = {
		stations: (world.stations || []).length,
		routes: (world.routes || []).length,
		depots: (world.depots || []).length,
		platforms: 0,
		sidings: 0,
		tracks: 0
	};
	modes.forEach(record => {
		totals.platforms += record.platforms;
		totals.sidings += record.sidings;
		totals.tracks += record.tracks;
	});

	if (totals.stations === 0 && totals.routes === 0 && totals.platforms === 0) {
		el.body.replaceChildren(buildText('p', 'stats-empty', t('statsEmpty')));
		return;
	}

	const atlas = document.createElement('div');
	atlas.className = 'stats-atlas';
	const hero = document.createElement('div');
	hero.className = 'stats-hero';
	hero.append(atlas, buildLedger(totals));

	const children = [hero];
	if (modes.length > 0) {
		children.push(buildTable(modes));
	}
	el.body.replaceChildren(...children);

	const box = atlas.getBoundingClientRect();
	const width = Math.round(box.width) > 80 ? Math.round(box.width) : 520;
	const height = Math.round(box.height) > 80 ? Math.round(box.height) : 330;
	atlas.append(buildAtlas(world, index, width, height));

	// Names are hover-only: a dense save has more stations than the panel could ever label.
	const tip = document.createElement('div');
	tip.className = 'stats-atlas__tip';
	tip.hidden = true;
	atlas.append(tip);
	atlas.addEventListener('pointerover', event => {
		const hit = event.target && event.target.closest ? event.target.closest('.stats-atlas__hit') : null;
		if (hit) {
			showStationTip(atlas, tip, hit);
		}
	});
	atlas.addEventListener('pointerout', event => {
		if (event.target && event.target.classList && event.target.classList.contains('stats-atlas__hit')) {
			tip.hidden = true;
		}
	});

	// Path lengths are only known once the SVG is live; the draw-in needs them as dash lengths.
	atlas.querySelectorAll('.stats-atlas__route').forEach(path => {
		path.style.setProperty('--len', path.getTotalLength().toFixed(1));
	});

	revealAtlas(atlas);
}

function showStationTip(atlas, tip, hit) {
	const cx = Number(hit.getAttribute('cx'));
	const cy = Number(hit.getAttribute('cy'));
	tip.textContent = hit.dataset.name || '';
	tip.hidden = false;
	const panelWidth = atlas.clientWidth || 0;
	const tipWidth = tip.offsetWidth || 0;
	const margin = tipWidth / 2 + 6;
	const left = Math.min(Math.max(cx, margin), Math.max(margin, panelWidth - margin));
	tip.style.left = left.toFixed(1) + 'px';
	tip.style.top = Math.max(18, cy - 8).toFixed(1) + 'px';
}

function revealAtlas(atlas) {
	if (typeof requestAnimationFrame !== 'function') {
		atlas.classList.add('is-revealed');
		return;
	}
	const reduced = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
	if (reduced) {
		atlas.classList.add('is-revealed');
		return;
	}
	cancelAnimationFrame(revealFrame);
	revealFrame = requestAnimationFrame(() => {
		revealFrame = requestAnimationFrame(() => atlas.classList.add('is-revealed'));
	});
}

function focusables() {
	return el.dialog ? Array.from(el.dialog.querySelectorAll(FOCUSABLE)).filter(element => element.offsetParent !== null) : [];
}

function onKeydown(event) {
	if (!isOpen) {
		return;
	}
	if (event.key === 'Escape') {
		event.preventDefault();
		close();
		return;
	}
	if (event.key !== 'Tab') {
		return;
	}
	const items = focusables();
	if (items.length === 0) {
		event.preventDefault();
		return;
	}
	const first = items[0];
	const last = items[items.length - 1];
	if (document.activeElement === el.dialog) {
		event.preventDefault();
		(event.shiftKey ? last : first).focus();
		return;
	}
	if (event.shiftKey && document.activeElement === first) {
		event.preventDefault();
		last.focus();
	} else if (!event.shiftKey && document.activeElement === last) {
		event.preventDefault();
		first.focus();
	}
}

function open() {
	if (isOpen || !el.backdrop) {
		return;
	}
	isOpen = true;
	lastFocus = document.activeElement;
	clearTimeout(closeTimer);
	const snapshot = getSnapshot();
	// Unhide before rendering: the atlas is measured from its box, and a display:none box measures 0.
	el.backdrop.hidden = false;
	render(snapshot.world, snapshot.index);
	el.trigger?.setAttribute('aria-expanded', 'true');
	const show = () => {
		el.backdrop.classList.add('is-open');
		el.dialog.focus({ preventScroll: true });
	};
	if (typeof requestAnimationFrame === 'function') {
		requestAnimationFrame(show);
	} else {
		show();
	}
}

function close() {
	if (!isOpen) {
		return;
	}
	isOpen = false;
	cancelAnimationFrame(revealFrame);
	el.backdrop.classList.remove('is-open');
	el.trigger?.setAttribute('aria-expanded', 'false');
	clearTimeout(closeTimer);
	closeTimer = window.setTimeout(() => {
		if (!isOpen) {
			el.backdrop.hidden = true;
		}
	}, 240);
	if (lastFocus && typeof lastFocus.focus === 'function') {
		lastFocus.focus();
	}
}

/**
 * @param {{getData: () => {world: object|null, index: object}}} options
 */
export function initStatistics(options) {
	if (options && typeof options.getData === 'function') {
		getSnapshot = options.getData;
	}

	el.trigger = document.getElementById('statistics');
	el.backdrop = document.getElementById('stats-backdrop');
	el.dialog = document.getElementById('stats-dialog');
	el.close = document.getElementById('stats-close');
	el.body = document.getElementById('stats-body');
	if (!el.trigger || !el.backdrop || !el.dialog || !el.close || !el.body) {
		return;
	}

	el.trigger.setAttribute('aria-haspopup', 'dialog');
	el.trigger.setAttribute('aria-controls', 'stats-dialog');
	el.trigger.setAttribute('aria-expanded', 'false');
	el.dialog.tabIndex = -1;

	el.trigger.addEventListener('click', open);
	el.close.addEventListener('click', close);
	el.backdrop.addEventListener('click', event => {
		if (event.target === el.backdrop) {
			close();
		}
	});
	el.dialog.addEventListener('keydown', onKeydown);
}
