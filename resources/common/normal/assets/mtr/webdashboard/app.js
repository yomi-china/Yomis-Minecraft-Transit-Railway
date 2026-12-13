import { t, f, applyTranslations } from './i18n.js?v=115';
import { SessionError, SessionFailure, clearTokenFromUrl, fetchSession, fetchStatus, login, logout, readTokenFromUrl } from './session.js?v=115';
import { DataErrorKind, DataFailure, fetchData, fetchMeta, patch, selectWorld, trainAction } from './api.js?v=115';
import { EXPIRED_CODES, describe } from './errors.js?v=115';
import { MODE_ALL, buildIndex, buildRows, compareByDisplayName } from './lists.js?v=115';
import * as views from './views.js?v=115';
import * as map from './map.js?v=115';
import * as tracks from './tracks.js?v=115';
import * as trains from './trains.js?v=115';
import * as trainToast from './train-toast.js?v=115';
import * as popover from './popover.js?v=115';
import { CHILD_KINDS, contextFor } from './editor.js?v=115';
import { hasOriginCorner } from './areafit.js?v=115';
import * as welcome from './welcome.js?v=115';
import { initSettings } from './settings.js?v=115';
import { initStatistics } from './stats.js?v=115';
import * as overlayToast from './overlay-toast.js?v=115';
import { getTrainSettings, setTrainSetting } from './train-settings.js?v=115';
import { createSearchBox } from './searchbox.js?v=115';
import './theme.js?v=115';
import './fx.js?v=115';

const EDITABLE_KINDS = new Set(['station', 'route', 'depot']);

function kindForTab(tab) {
	return tab === 'stations' ? 'station' : tab === 'routes' ? 'route' : tab === 'depots' ? 'depot' : null;
}

const elements = {
	statusBadge: document.getElementById('status-badge'),
	statusLabel: document.querySelector('#status-badge [data-i18n]'),
	accountBadge: document.getElementById('account-badge'),
	accountName: document.getElementById('account-name'),
	meta: document.getElementById('meta'),
	version: document.getElementById('meta-version'),
	port: document.getElementById('meta-port'),
	lanWarning: document.getElementById('lan-warning'),
	signOut: document.getElementById('sign-out'),
	trainStatus: document.getElementById('map-trains-status'),
	saveToast: document.getElementById('save-toast'),
	saveToastText: document.getElementById('save-toast-text'),
	saveToastUndo: document.getElementById('save-toast-undo')
};

const state = {
	tab: 'stations',
	mode: MODE_ALL,
	search: '',
	editing: null,
	// The open card's target is also the sidebar selection, and views reads the selection as
	// `selectedId`; deriving it here keeps both in step instead of leaving one of them stale.
	get selectedId() {
		return this.editing ? this.editing.id : null;
	},
	world: null,
	index: buildIndex(null),
	meta: null
};

function selectedId() {
	return state.selectedId;
}

function selectedKind() {
	return state.editing ? state.editing.kind : null;
}

let canEdit = false;
let authenticated = false;
let editingArea = false;
let initialLoadPending = true;
let childFocusId = null;
let trainAnchor = null;
let mapCanvas = null;
let mapRect = null;
let rectListenerAttached = false;
/** Whether the open route card is waiting for a platform to be clicked on the map. */
let stopPickArmed = false;
/** The platform whose stop row is open, so a transient flash can restore it. */
let stopFocusId = null;
let stopFlashTimer = 0;

function activeMapSelection() {
	return childFocusId || selectedId();
}

function setView(view) {
	views.setView(view);
	welcome.setView(view);
}

function setStatus(stateName, labelKey) {
	if (elements.statusBadge) {
		elements.statusBadge.dataset.state = stateName;
	}
	if (elements.statusLabel) {
		elements.statusLabel.textContent = t(labelKey);
	}
}

function setAccount(username) {
	if (!elements.accountBadge || !elements.accountName) {
		return;
	}
	elements.accountName.textContent = username || '';
	elements.accountBadge.hidden = !username;
}

function setServiceMeta(status) {
	const features = status && status.features ? status.features : {};
	const canSeeLive = authenticated && features.trains === true;
	tracks.setAvailable(authenticated && features.tracks === true);
	trains.setAvailable(canSeeLive);
	trains.setStreamAvailable(canSeeLive && features.trainStream === true && features.trainStreamVersion === 1);
	trainToast.setDispatchAvailable(authenticated && features.dispatch === true && features.dispatchVersion === 1);
	overlayToast.setTrainsAvailable(canSeeLive);
	if (!elements.meta) {
		return;
	}
	elements.meta.hidden = false;
	if (elements.version) {
		elements.version.textContent = status.version || '—';
	}
	if (elements.port) {
		elements.port.textContent = status.port != null ? String(status.port) : '—';
	}
	if (elements.lanWarning) {
		elements.lanWarning.hidden = !status.lanAccess;
	}
}

function dispatchErrorKey(error) {
	const code = error && error.body && typeof error.body.error === 'string' ? error.body.error : null;
	switch (code) {
		case 'train_shunting':
			return 'trainDispatchErrorShunting';
		case 'train_off_route':
			return 'trainDispatchErrorOffRoute';
		case 'train_manual':
			return 'trainDispatchErrorManual';
		case 'stale_state':
			return 'trainDispatchErrorStale';
		case 'train_not_found':
		case 'world_not_found':
			return 'trainDispatchErrorNotFound';
		case 'not_permitted':
		case 'not_authenticated':
			return 'trainDispatchErrorDenied';
		case 'web_editor_offline':
			return 'trainDispatchErrorOffline';
		case 'no_server':
			return 'trainDispatchErrorUnavailable';
		case 'rate_limited':
			return 'trainDispatchErrorRateLimited';
		default:
			break;
	}
	if (error && error.kind === DataErrorKind.RATE_LIMITED) {
		return 'trainDispatchErrorRateLimited';
	}
	if (error && error.kind === DataErrorKind.NOT_FOUND) {
		return 'trainDispatchErrorNotFound';
	}
	if (error && error.kind === DataErrorKind.EDITOR_OFFLINE) {
		return 'trainDispatchErrorOffline';
	}
	if (error && error.kind === DataErrorKind.FORBIDDEN) {
		return 'trainDispatchErrorDenied';
	}
	if (error && error.kind === DataErrorKind.AUTH) {
		return 'trainDispatchErrorDenied';
	}
	if (error && error.kind === DataErrorKind.CONFLICT) {
		return 'trainDispatchErrorStale';
	}
	if (error && error.kind === DataErrorKind.NO_SERVER) {
		return 'trainDispatchErrorUnavailable';
	}
	if (error && error.kind === DataErrorKind.TIMEOUT) {
		return 'trainDispatchErrorTimeout';
	}
	if (error && error.kind === DataErrorKind.UNREACHABLE) {
		return 'trainDispatchErrorUnavailable';
	}
	return 'trainDispatchErrorFailed';
}

async function refreshServiceMeta() {
	try {
		setServiceMeta(await fetchStatus());
	} catch (error) {
		console.warn('[MTR-WebDashboard] Could not read service status:', error);
	}
}

function setTrainStatus(state) {
	const node = elements.trainStatus;
	if (!node) {
		return;
	}
	const parts = [];
	if (state && state.enabled && state.available) {
		if (state.degraded) {
			parts.push(t('trainDegraded'));
		}
		if (state.stale) {
			parts.push(t('trainStale'));
		}
		if (state.truncated && state.total > state.rendered) {
			parts.push(f('trainShowing', state.rendered, state.total));
		} else if (state.total > 0) {
			parts.push(f('trainCount', state.total));
		}
	}
	const text = parts.join(' · ');
	node.hidden = text.length === 0;
	if (text && node.textContent !== text) {
		node.textContent = text;
	}
}

function render() {
	try {
		const rows = buildRows(state.world, state.index, state.tab, state.mode, state.search);
		const totalRows = rows.length;
		let listState = 'ready';
		let emptyKey = null;
		if (!state.world) {
			listState = initialLoadPending ? 'loading' : 'unavailable';
		} else if (totalRows === 0 && state.search) {
			listState = 'noresults';
		} else if (totalRows === 0) {
			listState = 'empty';
			emptyKey = state.tab === 'routes' ? 'emptyRoutes' : state.tab === 'depots' ? 'emptyDepots' : 'emptyStations';
		}
		const derived = { rows, totalRows, listState, emptyKey };

		views.renderSidebar(state, derived, {
			canEdit,
			rowKind: kindForTab(state.tab),
			editableKinds: EDITABLE_KINDS
		});
		if (state.world) {
			views.setWorldLabel(state.world.dimension);
		}
		const playerCount = state.world && Array.isArray(state.world.players) ? state.world.players.length : 0;
		views.setFocusPlayerEnabled(playerCount > 0);
		tracks.setWorld(state.world);
		tracks.setMode(state.mode);
		trains.setWorld(state.world);
		trainToast.setIndex(state.index);
		if (state.world) {
			keepTrainFilterValid();
		}
		map.setWorld(state.world, state.index);
		map.setMode(state.mode);
		map.setTab(state.tab);
		map.setSelectedId(activeMapSelection());
	} catch (error) {
		console.error('[MTR-WebDashboard] render failed for state', { ...state }, error);
		throw error;
	}
}

function keepTrainFilterValid() {
	const settings = getTrainSettings();
	if (settings.route !== 'all' && !state.index.routeById.has(settings.route)) {
		setTrainSetting('route', 'all');
	}
	if (settings.depot !== 'all' && !state.index.depotById.has(settings.depot)) {
		setTrainSetting('depot', 'all');
	}
}

function resolveSelected() {
	const kind = selectedKind();
	const id = selectedId();
	if (!kind || !id || !state.world) {
		return null;
	}
	const collection = kind === 'station' ? state.world.stations
		: kind === 'depot' ? state.world.depots
			: kind === 'route' ? state.world.routes
				: kind === 'platform' ? state.world.platforms
					: kind === 'siding' ? state.world.sidings
						: null;
	return (collection || []).find(candidate => candidate.id === id) || null;
}

function getEditableArea() {
	const kind = selectedKind();
	if (kind !== 'station' && kind !== 'depot') {
		return null;
	}
	return resolveSelected();
}

let metaPromise = null;

function fetchMetaOnce() {
	if (!metaPromise) {
		metaPromise = fetchMeta().catch(error => {
			console.warn('[MTR-WebDashboard] could not read the service metadata:', error);
			metaPromise = null;
			return null;
		});
	}
	return metaPromise;
}

async function loadData() {
	views.setBusy(true);
	try {
		const [data, meta] = await Promise.all([fetchData(), fetchMetaOnce()]);
		state.meta = meta;
		state.world = selectWorld(data);
		state.index = buildIndex(state.world);
		keepSelectionIfStillPresent();
		render();
	} catch (error) {
		if (error instanceof DataFailure && error.kind === DataErrorKind.AUTH) {
			console.warn('[MTR-WebDashboard] the session is no longer valid; returning to read-only');
			renderReadOnly();
			await refreshServiceMeta();
			return;
		}
		if (error instanceof DataFailure && error.kind === DataErrorKind.NO_SERVER) {
			initialLoadPending = false;
			state.world = null;
			state.index = buildIndex(null);
			render();
			return;
		}
		console.warn('[MTR-WebDashboard] could not read the railway data:', error);
		views.renderSidebar(state, { rows: [], totalRows: 0, listState: 'failed' });
	} finally {
		initialLoadPending = false;
		views.setBusy(false);
	}
}

function keepSelectionIfStillPresent() {
	if (!state.editing) {
		return;
	}
	if (resolveSelected()) {
		return;
	}
	console.info('[MTR-WebDashboard] the edited object no longer exists:', state.editing);
	state.editing = null;
	popover.close({ force: true });
}

function renderReadOnly() {
	authenticated = false;
	tracks.setAvailable(false);
	trains.setAvailable(false);
	trains.setStreamAvailable(false);
	overlayToast.setTrainsAvailable(false);
	trainToast.setCanEdit(false);
	trainToast.hide();
	setStatus('readonly', 'statusReadOnly');
	setView('readonly');
}

function exposeDiagnostics(session) {
	window.mtrDashboard = {
		state,
		session: () => ({ ...session }),
		counts: () => {
			const perTab = {};
			['stations', 'routes', 'depots'].forEach(tab => {
				perTab[tab] = buildRows(state.world, state.index, tab, state.mode, state.search).length;
			});
			return {
				tab: state.tab,
				mode: state.mode,
				search: state.search,
				perTab,
				modes: {
					routes: Object.fromEntries(state.index.modeCounts.routes),
					depots: Object.fromEntries(state.index.modeCounts.depots)
				}
			};
		},
		raw: () => state.world,
		map: () => ({ view: map.getView(), editing: map.isAreaEditing(), draft: map.getAreaDraft() }),
		tracks: () => tracks.getDebugState(),
		trains: () => trains.getDebugState(),
		show: tab => {
			state.tab = tab;
			render();
		}
	};
}

async function showDashboard(session) {
	authenticated = true;
	setAccount(session.username || null);
	setStatus('ready', 'statusReady');
	canEdit = Boolean(session.canEdit);
	views.setCanEdit(canEdit);
	trainToast.setCanEdit(canEdit);
	setView('dashboard');
	exposeDiagnostics(session);
	initMap();
	await loadData();
}

function initMap() {
	const canvas = document.getElementById('map');
	if (!canvas || canvas.dataset.initialised === 'true') {
		return;
	}
	canvas.dataset.initialised = 'true';
	mapCanvas = canvas;
	mapRect = null;
	if (!rectListenerAttached && typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
		rectListenerAttached = true;
		window.addEventListener('resize', () => {
			mapRect = null;
		});
	}

	map.init(canvas, {
		trainCanvas: document.getElementById('map-trains'),
		onSelect: (id, detail) => {
			selectOnMap(id, detail);
		},
		onEditArea: area => {
			state.draftArea = area;
			refreshAreaPanel();
		},
		onDraftChange: draft => {
			state.draftArea = draft;
			refreshAreaPanel();
		},
		onPointerMove: point => {
			views.setMapReadout(point);
		},
		drawOverlay: (context, mapView, mapTheme) => {
			tracks.draw(context, mapView, mapTheme);
		},
		drawTrains: (context, mapView, mapTheme) => {
			trains.draw(context, mapView, mapTheme);
		},
		onViewChange: mapView => {
			tracks.onViewChange(mapView);
			trains.onViewChange(mapView);
		}
	});

	tracks.init({
		redraw: () => map.redraw(),
		onState: tracksState => {
			views.setTracksAvailable(tracksState.available);
			views.setTracksEnabled(tracksState.enabled);
			views.setTracksBusy(tracksState.busy);
			views.setTracksDegraded(tracksState.degraded);
		},
		onAuthFailure: () => {
			console.warn('[MTR-WebDashboard] the track overlay lost its session; returning to read-only');
			tracks.setAvailable(false);
			trains.setAvailable(false);
			overlayToast.setTrainsAvailable(false);
			trainToast.hide();
			renderReadOnly();
		}
	});

	trains.init({
		redraw: () => map.redraw(),
		redrawTrains: () => map.redrawTrains(),
		onState: state => setTrainStatus(state),
		onSelect: record => {
			if (!record) {
				trainToast.hide();
				return;
			}
			if (trainToast.isOpen() && trainToast.getTrainId() === record.id) {
				trainToast.update(record);
			} else {
				trainToast.show(record, trainAnchor);
			}
		},
		onTracking: record => {
			if (!record) {
				return;
			}
			if (trainToast.getTrainId() !== record.id) {
				trainToast.show(record, trainAnchor);
			}
			trainToast.update(record);
			trainToast.setTracked(true);
		},
		onTrackingLost: () => {
			trainToast.setTracked(false);
			trainToast.hide();
		},
		onTrackingMove: (x, y) => {
			if (!mapCanvas) {
				mapCanvas = document.getElementById('map');
			}
			if (!mapCanvas) {
				return;
			}
			if (!mapRect) {
				mapRect = mapCanvas.getBoundingClientRect();
			}
			trainToast.moveTo({ clientX: mapRect.left + x, clientY: mapRect.top + y });
		},
		focus: (x, z, scale, durationMs) => {
			map.flyTo({ ...map.getView(), centerX: x, centerZ: z, scale }, durationMs);
		},
		follow: (x, z) => map.followTo(x, z, 0.22),
		onAuthFailure: () => {
			console.warn('[MTR-WebDashboard] the train overlay lost its session; returning to read-only');
			trains.setAvailable(false);
			tracks.setAvailable(false);
			overlayToast.setTrainsAvailable(false);
			trainToast.hide();
			renderReadOnly();
		}
	});

	trainToast.init({
		onTrack: id => trains.track(id),
		onStop: () => trains.stopTracking(),
		onDispatch: async (id, action, expectedRevision) => {
			if (!state.world) {
				return { ok: false, message: t('trainDispatchErrorUnavailable') };
			}
			try {
				const result = await trainAction(id, action, {
					world: state.world.dimension,
					expectedRevision
				});
				return {
					ok: true,
					changed: Boolean(result && result.changed),
					revision: Number(result && result.revision) || 0,
					phase: result && result.phase ? result.phase : 'none',
					hold: Boolean(result && result.hold)
				};
			} catch (error) {
				return { ok: false, message: t(dispatchErrorKey(error)) };
			}
		},
		onClose: () => {
			trains.stopTracking();
			trains.clearSelection();
		}
	});

	wireMapControls();
	views.setMapEditing(false);
	views.setMapDraftSize(null);
	views.setMapReadout(null);
}

function refreshAreaPanel() {
	const bounds = toBounds(state.draftArea);
	if (!bounds) {
		views.setMapDraftSize(null);
		return;
	}

	views.setMapDraftSize({
		...bounds,
		invalid: hasOriginCorner({ x: bounds.minX, z: bounds.minZ }, { x: bounds.maxX, z: bounds.maxZ })
	});
}

function toBounds(draft) {
	if (!draft) {
		return null;
	}
	if (Number.isFinite(draft.minX) && Number.isFinite(draft.minZ) && Number.isFinite(draft.maxX) && Number.isFinite(draft.maxZ)) {
		return { minX: draft.minX, minZ: draft.minZ, maxX: draft.maxX, maxZ: draft.maxZ };
	}
	if (draft.corner1 && draft.corner2) {
		return {
			minX: Math.min(draft.corner1.x, draft.corner2.x),
			minZ: Math.min(draft.corner1.z, draft.corner2.z),
			maxX: Math.max(draft.corner1.x, draft.corner2.x),
			maxZ: Math.max(draft.corner1.z, draft.corner2.z)
		};
	}
	return null;
}

function wireMapControls() {
	const buttons = views.getMapButtons();
	if (buttons.zoomIn) {
		buttons.zoomIn.addEventListener('click', () => map.zoomBy(map.ZOOM_STEP));
	}
	if (buttons.zoomOut) {
		buttons.zoomOut.addEventListener('click', () => map.zoomBy(1 / map.ZOOM_STEP));
	}
	if (buttons.focusPlayer) {
		buttons.focusPlayer.addEventListener('click', () => {
			const players = state.world && Array.isArray(state.world.players) ? state.world.players : [];
			map.focusOnPlayer(players.length > 0 ? players[0] : null);
		});
	}
	if (buttons.tracks) {
		buttons.tracks.setAttribute('aria-expanded', 'false');
	}
	if (buttons.cancelEdit) {
		buttons.cancelEdit.addEventListener('click', () => {
			stopAreaEditing();
		});
	}
	if (buttons.saveEdit) {
		buttons.saveEdit.addEventListener('click', () => saveAreaDraft());
	}

	document.addEventListener('keydown', event => {
		if (event.key !== 'Escape') {
			return;
		}
		if (popover.isConfirming()) {
			event.preventDefault();
			popover.cancelConfirm();
			return;
		}
		if (map.isAreaEditing()) {
			stopAreaEditing();
			return;
		}
		if (popover.isPicking()) {
			// Esc leaves the pick mode before it can close the card: dropping a draft because a mode was left
			// over would be a surprise.
			event.preventDefault();
			popover.endPickMode();
			return;
		}
		if (popover.isOpen()) {
			event.preventDefault();
			popover.close();
		}
	});

	window.addEventListener('beforeunload', event => {
		if (!popover.isDirty()) {
			return;
		}
		event.preventDefault();
		event.returnValue = '';
	});
}

function startAreaEditing() {
	const area = getEditableArea();
	if (!area) {
		return;
	}

	popover.close({
		then: () => {
			map.beginAreaEdit(state.tab === 'depots' ? 'depot' : 'station', area);
			editingArea = true;
			views.setMapEditing(true);
			views.setMapDraftSize(null);
			state.draftArea = null;
			render();
		}
	});
}

function stopAreaEditing(options) {
	const opts = options || {};
	map.cancelAreaEdit();
	editingArea = false;
	views.setMapEditing(false);
	views.setMapDraftSize(null);
	state.draftArea = null;
	render();

	if (!opts.silent && state.editing && canEdit && EDITABLE_KINDS.has(state.editing.kind)) {
		openEditor(state.editing.kind, state.editing.id);
	}
}

async function saveAreaDraft() {
	const bounds = toBounds(state.draftArea);
	const target = state.editing;
	if (!bounds || !target || !editingArea) {
		return;
	}

	views.setMapSaveEnabled(false);
	try {
		await patch(target.kind, target.id, {
			corners: { corner1: { x: bounds.minX, z: bounds.minZ }, corner2: { x: bounds.maxX, z: bounds.maxZ } }
		});

		map.cancelAreaEdit();
		editingArea = false;
		views.setMapEditing(false);
		views.setMapDraftSize(null);
		state.draftArea = null;
		await loadData();

		if (state.editing) {
			openEditor(state.editing.kind, state.editing.id);
		}
	} catch (error) {
		views.setMapSaveEnabled(true);
		console.warn('[MTR-WebDashboard] could not save the selection:', error);
		showErrorToast(t('editSaveFailed'));
	}
}

function bindSidebar() {
	views.bindSidebar({
		onTab: tab => {
			if (state.tab === tab) {
				return;
			}
			cancelAreaEditingIfNeeded();
			popover.close({
				then: () => {
					clearSelectionState();
					state.tab = tab;
					render();
				}
			});
		},
		onMode: mode => {
			if (state.mode === mode) {
				return;
			}
			cancelAreaEditingIfNeeded();
			popover.close({
				then: () => {
					clearSelectionState();
					state.mode = mode;
					render();
				}
			});
		},
		onSearch: search => {
			state.search = search;
			render();
		},
		onSelect: id => {
			selectFromList(id);
		},
		onFilter: (kind, id) => {
			if (!trains.isAvailable() || (kind !== 'route' && kind !== 'depot')) {
				return;
			}
			const settings = getTrainSettings();
			const key = kind === 'route' ? 'route' : 'depot';
			const other = kind === 'route' ? 'depot' : 'route';
			const next = settings[key] === String(id) ? 'all' : String(id);
			setTrainSetting('enabled', true);
			if (next !== 'all') {
				setTrainSetting(other, 'all');
			}
			setTrainSetting(key, next);
			render();
		},
		onRefresh: () => {
			tracks.invalidate();
			trains.invalidate();
			loadData();
		}
	});
}

function selectFromList(id) {
	if (!id) {
		return;
	}
	if (selectedId() === id) {
		clearSelection();
		render();
		return;
	}

	cancelAreaEditingIfNeeded();
	popover.close({
		then: () => {
			trainToast.hide();
			if (trains.isTracking()) {
				trains.stopTracking();
			}
			trains.clearSelection();

			const kind = kindForId(id);
			if (!kind) {
				return;
			}
			state.editing = { kind, id };
			render();
			if (canEdit && EDITABLE_KINDS.has(kind)) {
				openEditor(kind, id);
			}
		}
	});
}

function selectOnMap(id, detail) {
	if (stopPickArmed) {
		pickStopOnMap(id);
		return;
	}
	if (detail) {
		trainAnchor = detail;
	}
	if (detail && trains.trySelect(detail)) {
		return;
	}
	if (id) {
		// An area click is the same action as clicking its row: select it and open the card.
		if (detail && (detail.kind === 'station' || detail.kind === 'depot')) {
			selectFromList(id);
			return;
		}
		trainToast.hide();
		if (trains.isTracking()) {
			trains.stopTracking();
		}
		trains.clearSelection();
		map.setSelectedId(id);
		return;
	}
	clearSelection();
	render();
}

/**
 * A click on the map while a route card is picking a stop. Only a platform of the route's own transport mode
 * is accepted; anything else keeps the draft untouched and explains why on the card, because silently doing
 * nothing reads as a broken click.
 */
function pickStopOnMap(id) {
	const platform = id ? state.index.platformById.get(String(id)) : null;
	const route = state.editing && state.editing.kind === 'route' ? resolveSelected() : null;
	if (!platform || !route) {
		return;
	}
	if (platform.transportMode !== route.transportMode) {
		popover.warnPick();
		return;
	}
	if (popover.addStop(platform.id)) {
		flashStopFocus(String(platform.id));
	}
}

function clearSelection() {
	popover.close({
		then: () => {
			clearSelectionState();
			render();
		}
	});
	return true;
}

/** Clears the selected object without touching the card; the close path owns the confirmation. */
function clearSelectionState() {
	state.editing = null;
	trainToast.hide();
	if (trains.isTracking()) {
		trains.stopTracking();
	}
	trains.clearSelection();
}

function kindForId(id) {
	if (!state.world || !id) {
		return null;
	}
	const collections = [['platform', state.world.platforms], ['station', state.world.stations], ['route', state.world.routes], ['depot', state.world.depots], ['siding', state.world.sidings]];
	for (const [kind, collection] of collections) {
		if ((collection || []).some(candidate => candidate.id === id)) {
			return kind;
		}
	}
	return null;
}

function openEditor(kind, id) {
	const object = resolveSelected();
	if (!object) {
		return;
	}
	if (childFocusId != null) {
		childFocusId = null;
		map.setChildFocusId(null);
	}

	const childKind = CHILD_KINDS[kind] || null;
	const plan = map.focusOnTarget(kind, object, state.index);
	popover.open({
		kind,
		object,
		context: { ...contextFor(object, state.meta), lookup: state.index },
		meta: state.meta,
		canEdit,
		childKind,
		childObjects: childKind ? childObjectsFor(kind, object) : [],
		anchor: plan.anchorScreen,
		container: document.getElementById('map-area'),
		onSubmit: (editKind, editId, fields) => patch(editKind, editId, fields),
		onSubmitChild: async (childKindId, childId, fields) => {
			const result = await patch(childKindId, childId, fields);
			updateObjectInWorld(childKindId, childId, result && result.object);
			map.refresh();
			return result;
		},
		onChildFocus: childId => {
			childFocusId = childId;
			map.setChildFocusId(childId);
			map.setSelectedId(activeMapSelection());
		},
		onPickModeChange: picking => setStopPickMode(picking),
		onStopFocus: platformId => {
			stopFocusId = platformId;
			map.setChildFocusId(platformId);
		},
		onStopFlash: platformId => flashStopFocus(platformId),
		onStopsChange: stops => map.setRouteStops(stops),
		onRedrawArea: () => {
			startAreaEditing();
		},
		onSave: saved => {
			childFocusId = null;
			map.setChildFocusId(null);
			cleanupStopEditing();
			const object = resolveSelected();
			const name = saved && saved.fields && typeof saved.fields.name === 'string'
				? saved.fields.name
				: object ? object.name : '';
			showSavedToast({ ...saved, name });
			loadData().then(() => {
				if (state.editing) {
					views.revealRow(state.editing.id);
				}
			});
		},
		onClose: () => {
			childFocusId = null;
			map.setChildFocusId(null);
			cleanupStopEditing();
			map.setSelectedId(activeMapSelection());
		}
	});

	if (kind === 'route') {
		map.setRouteStops(object.platformIds || []);
	}
}

/**
 * Arms or disarms the map's stop pick mode. The map needs the route's transport mode so it only highlights
 * platforms that can actually be added to this route.
 */
function setStopPickMode(on) {
	stopPickArmed = Boolean(on);
	const route = state.editing && state.editing.kind === 'route' ? resolveSelected() : null;
	map.setPickMode(stopPickArmed, route ? route.transportMode : null);
}

/** Pulses a freshly added stop on the map, then falls back to the stop row that is open. */
function flashStopFocus(platformId) {
	map.setChildFocusId(platformId);
	clearTimeout(stopFlashTimer);
	stopFlashTimer = setTimeout(() => {
		stopFlashTimer = 0;
		if (popover.isOpen()) {
			map.setChildFocusId(stopFocusId);
		}
	}, 900);
}

function cleanupStopEditing() {
	setStopPickMode(false);
	stopFocusId = null;
	clearTimeout(stopFlashTimer);
	stopFlashTimer = 0;
	map.setRouteStops(null);
}

/** @returns {Array<object>} the platforms of a station or the sidings of a depot, in display order. */
function childObjectsFor(kind, object) {
	const childKind = CHILD_KINDS[kind];
	if (!childKind || !state.world) {
		return [];
	}

	const byId = childKind === 'platform' ? state.index.platformById : state.index.sidingById;
	const ids = childKind === 'platform'
		? (Array.isArray(object.platformIds) ? object.platformIds : [])
		: (((state.world.depotIdToSidingIds || {})[object.id]) || []);

	return ids
		.map(id => byId.get(id))
		.filter(Boolean)
		.sort(compareByDisplayName);
}

/**
 * Replaces the cached object in place after a child edit, so the card, the map labels and the sidebar all read
 * the same instance. Rebuilding the whole dataset here would discard whatever the card's other rows hold.
 */
function updateObjectInWorld(kind, id, updated) {
	if (!updated || !state.world) {
		return;
	}
	const collection = kind === 'platform' ? state.world.platforms : kind === 'siding' ? state.world.sidings : null;
	const existing = (collection || []).find(entry => entry.id === id);
	if (existing) {
		Object.assign(existing, updated);
	}
}

function cancelAreaEditingIfNeeded() {
	if (editingArea) {
		stopAreaEditing();
	}
}

function returnHome() {
	if (document.body.dataset.view !== 'dashboard') {
		return;
	}
	cancelAreaEditingIfNeeded();
	popover.close({ then: () => setView('home') });
}

function enterDashboard() {
	if (document.body.dataset.view !== 'home') {
		return;
	}
	setView('dashboard');
	render();
	requestAnimationFrame(() => {
		map.redraw();
	});
}

function bindViewSwitch() {
	const homeButton = document.getElementById('home');
	if (homeButton) {
		homeButton.addEventListener('click', returnHome);
	}
	const enterButton = document.getElementById('welcome-enter');
	if (enterButton) {
		enterButton.addEventListener('click', enterDashboard);
	}
}

async function bindSignOut() {
	if (!elements.signOut) {
		return;
	}
	elements.signOut.addEventListener('click', async () => {
		elements.signOut.disabled = true;
		if (await logout()) {
			window.location.reload();
		} else {
			elements.signOut.disabled = false;
			elements.signOut.textContent = t('signOutFailed');
		}
	});
}

function bindSearchBox() {
	createSearchBox({
		wrap: document.getElementById('search-wrap'),
		root: document.getElementById('search-box'),
		trigger: document.getElementById('search-trigger'),
		field: document.getElementById('search-field'),
		input: document.getElementById('search'),
		modifier: document.querySelector('#search-box [data-modifier]'),
		key: document.querySelector('#search-box [data-key]')
	});
}

let saveToastTimer = 0;
let saveToastUndo = null;

function hideSavedToast() {
	if (!elements.saveToast) {
		return;
	}
	elements.saveToast.hidden = true;
	saveToastUndo = null;
	window.clearTimeout(saveToastTimer);
}

function showSavedToast(info) {
	if (!elements.saveToast || !elements.saveToastText || !elements.saveToastUndo) {
		return;
	}
	elements.saveToast.dataset.state = 'success';
	elements.saveToastText.textContent = f('savedToast', info && info.name ? info.name : t('untitled'));
	saveToastUndo = info && info.undo && Object.keys(info.undo).length
		? { kind: info.kind, id: info.id, fields: info.undo }
		: null;
	elements.saveToastUndo.hidden = !saveToastUndo;
	elements.saveToast.hidden = false;
	window.clearTimeout(saveToastTimer);
	saveToastTimer = window.setTimeout(hideSavedToast, 5000);
}

/** Same surface as the save toast, without an undo action: used when a save cannot complete. */
function showErrorToast(message) {
	if (!elements.saveToast || !elements.saveToastText || !elements.saveToastUndo) {
		return;
	}
	elements.saveToast.dataset.state = 'error';
	elements.saveToastText.textContent = message;
	saveToastUndo = null;
	elements.saveToastUndo.hidden = true;
	elements.saveToast.hidden = false;
	window.clearTimeout(saveToastTimer);
	saveToastTimer = window.setTimeout(hideSavedToast, 6000);
}

/** Icon-only topbar buttons explain themselves on hover and on keyboard focus. */
function wireIconTooltips() {
	document.querySelectorAll('.topbar__actions .icon-button').forEach(button => {
		const label = button.getAttribute('aria-label');
		if (!label || button.dataset.tip) {
			return;
		}
		button.dataset.tip = label;
		button.removeAttribute('title');
	});
}

function bindSaveToast() {
	if (!elements.saveToastUndo) {
		return;
	}
	elements.saveToastUndo.addEventListener('click', async () => {
		const pending = saveToastUndo;
		hideSavedToast();
		if (!pending) {
			return;
		}
		try {
			await patch(pending.kind, pending.id, pending.fields);
			await loadData();
		} catch (error) {
			console.warn('[MTR-WebDashboard] could not undo the last edit:', error);
		}
	});
}

async function main() {
	applyTranslations(document);
	wireIconTooltips();
	welcome.init();
	initSettings();
	initStatistics({
		getData: () => ({ world: state.world, index: state.index })
	});
	overlayToast.initOverlayToast();
	setStatus('loading', 'statusLoading');
	bindSidebar();
	bindSearchBox();
	bindSaveToast();
	bindViewSwitch();
	await bindSignOut();

	const token = readTokenFromUrl();

	if (token) {
		try {
			const session = await login(token);
			clearTokenFromUrl();
			await enter(await fetchSession());
			return;
		} catch (error) {
			clearTokenFromUrl();
			if (error instanceof SessionFailure && error.kind === SessionError.REJECTED) {
				console.warn('[MTR-WebDashboard] the server refused the sign-in token:', error.message);
				// A refused token is one of several distinct codes now; only the sign-in ones mean
				// "expired". A cross-origin refusal, for example, is not an expiry.
				showFailure(EXPIRED_CODES.has(error.code) ? 'expired' : 'offline', error);
				await refreshServiceMeta();
				return;
			}
			console.warn('[MTR-WebDashboard] sign-in could not complete:', error);
			renderOffline(error);
			return;
		}
	}

	try {
		await enter(await fetchSession());
	} catch (error) {
		renderOffline(error);
	}
}

async function enter(session) {
	if (session.authenticated) {
		await showDashboard(session);
	} else {
		renderReadOnly();
	}
	await refreshServiceMeta();
}

/** A failed bootstrap: keep the code, the stage and the technical facts on the page. */
function renderOffline(error) {
	setStatus('offline', 'statusOffline');
	setView('offline');
	welcome.setDiagnostic(describe(error));
}

/** A refused sign-in: same surface, different headline. */
function showFailure(view, error) {
	setStatus('offline', 'statusOffline');
	setView(view);
	welcome.setDiagnostic(describe(error));
}

main();
