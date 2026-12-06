/**
 * The route card's stop table: a reorderable list of stops, an inline platform picker, and an "add from the
 * map" mode.
 *
 * Three things this module owns that the generic form does not:
 *
 *  - **Dragging.** Only the grip starts a drag, so the card still scrolls normally under a finger. The dragged
 *    row stays in place (faded) while a floating copy follows the pointer, the other rows open a real gap with
 *    a transform, and the scroll container auto-scrolls near its edges. `Alt + Up/Down` moves the focused stop,
 *    because a drag is not a keyboard-reachable operation.
 *  - **The picker.** A searchable list of the platforms that belong to this route's transport mode, as a second
 *    way to add a stop when the platform is off screen. It shows how many times a platform is already in the
 *    route, so a round trip that visits one twice is visible rather than mysterious.
 *  - **Layout reporting.** Every change that alters the block's height calls `onLayoutChange`, so the card can
 *    re-place itself instead of growing past the bottom of the map.
 */

import { f, t } from './i18n.js?v=114';
import { formatName } from './lists.js?v=114';
import {
	MAX_ADC_SECONDS,
	MAX_DESTINATION_LENGTH,
	MAX_DWELL_SECONDS,
	MAX_STOPS,
	MIN_ADC_SECONDS,
	MIN_DWELL_SECONDS,
	appendStop,
	formatStopSeconds,
	moveStop,
	normalizeStops,
	removeStopAt,
	sanitizeStopSeconds,
	stopCount
} from './stops.js?v=114';

const SVG_NS = 'http://www.w3.org/2000/svg';
const DRAG_THRESHOLD_PX = 3;
const AUTO_SCROLL_EDGE_PX = 44;
const AUTO_SCROLL_STEP_PX = 12;
const REMOVE_MS = 180;
const GHOST_MS = 170;
/** How long the delete target has to be held before the stop is removed. */
const DELETE_HOLD_MS = 1250;

let fieldSequence = 0;

/**
 * @param {HTMLElement} host where the block is mounted.
 * @param {object} options
 *        value, lookup (`{platformById, stationById}`), transportMode, canEdit,
 *        onChange(stops, layoutChanged), onStopsChange(stops), onPickModeChange(picking),
 *        onStopFocus(platformId|null), onStopFlash(platformId), onLayoutChange()
 * @returns {{addStop: Function, setPicking: Function, isPicking: Function, warnWrongMode: Function,
 *            destroy: Function}}
 */
export function mountStops(host, options) {
	const settings = options || {};
	const lookup = settings.lookup || {};
	const platformById = lookup.platformById instanceof Map ? lookup.platformById : new Map();
	const stationById = lookup.stationById instanceof Map ? lookup.stationById : new Map();
	const transportMode = settings.transportMode || null;
	const canEdit = settings.canEdit !== false;

	let stops = normalizeStops(settings.value);
	const entries = [];
	let expandedEntry = null;
	let picking = false;
	let drag = null;
	let pickerOpen = false;
	let pickerBuilt = false;
	let pickerRows = [];
	let warnTimer = 0;
	let liveTimer = 0;
	let countTimer = 0;
	let hold = null;

	host.textContent = '';

	const section = document.createElement('section');
	section.className = 'stops';
	// A group with a name, not a document section: the card's own title is the heading, and "Stops" is a label
	// for this block. That keeps the type scale (16/14/12) intact instead of promoting a 12px eyebrow to a
	// heading level it cannot visually carry.
	const titleId = nextFieldId('stops-title');
	section.setAttribute('role', 'group');
	section.setAttribute('aria-labelledby', titleId);

	const head = document.createElement('div');
	head.className = 'stops__head';

	const title = document.createElement('span');
	title.className = 'stops__title';
	title.id = titleId;
	title.textContent = t('sectionStops');

	const count = document.createElement('span');
	count.className = 'stops__count';
	count.textContent = String(stops.length);

	const tools = document.createElement('div');
	tools.className = 'stops__tools';

	const listButton = iconButton(t('stopsAddFromList'), iconList());
	listButton.setAttribute('aria-expanded', 'false');

	const pickButton = iconButton(t('stopsPickOnMap'), iconPin());
	pickButton.setAttribute('aria-pressed', 'false');

	if (!canEdit) {
		listButton.disabled = true;
		pickButton.disabled = true;
	}
	tools.append(listButton, pickButton);
	head.append(title, count, tools);

	const hint = document.createElement('p');
	hint.className = 'stops__hint';
	hint.hidden = true;

	const live = document.createElement('p');
	live.className = 'stops__live sr-only';
	live.setAttribute('role', 'status');
	live.setAttribute('aria-live', 'polite');

	const picker = document.createElement('div');
	picker.className = 'stops__picker';
	picker.hidden = true;

	const search = document.createElement('input');
	search.type = 'search';
	search.className = 'stops__search';
	search.placeholder = t('stopsSearchPlaceholder');
	search.setAttribute('aria-label', t('stopsSearchPlaceholder'));
	search.autocomplete = 'off';

	const optionsHost = document.createElement('div');
	optionsHost.className = 'stops__options';

	const pickerEmpty = document.createElement('p');
	pickerEmpty.className = 'stops__picker-empty';
	pickerEmpty.textContent = t('stopsSearchEmpty');
	pickerEmpty.hidden = true;

	picker.append(search, optionsHost, pickerEmpty);

	const list = document.createElement('ul');
	list.className = 'stops__list';

	const empty = document.createElement('p');
	empty.className = 'stops__empty';
	empty.textContent = t('editNoStops');
	empty.hidden = stops.length > 0;

	section.append(head, hint, picker, list, empty, live);
	host.appendChild(section);

	stops.forEach(stop => appendEntry(stop, false));
	renumber();

	listButton.addEventListener('click', () => setPickerOpen(!pickerOpen));
	pickButton.addEventListener('click', () => setPicking(!picking));
	search.addEventListener('input', () => filterOptions(search.value));

	// A drag must not survive the window losing focus: the pointerup that would end it is delivered to another
	// window, which used to leave the ghost and the shifted rows stuck until the card was reopened.
	window.addEventListener('blur', cancelDragOnBlur);
	document.addEventListener('visibilitychange', onVisibilityChange);
	// Transitions are enabled only after the first paint, so the initial rows appear with their summaries
	// already open instead of all animating in at once.
	requestAnimationFrame(() => {
		section.dataset.ready = 'true';
	});

	if (settings.onStopsChange) {
		settings.onStopsChange(stops);
	}

	return {
		addStop(platformId) {
			return addStop(platformId);
		},
		setPicking(next) {
			setPicking(next);
		},
		isPicking() {
			return picking;
		},
		warnWrongMode() {
			warnWrongMode();
		},
		destroy() {
			window.removeEventListener('blur', cancelDragOnBlur);
			document.removeEventListener('visibilitychange', onVisibilityChange);
			cancelHold();
			cancelDrag();
			clearTimeout(warnTimer);
			clearTimeout(liveTimer);
			clearTimeout(countTimer);
			document.body.classList.remove('is-dragging-stop');
			host.textContent = '';
		}
	};

	// ------------------------------------------------------------------ rows

	/** Builds one row (and its closed body) and puts it at the end of the list. */
	function appendEntry(stop, entering) {
		const entry = { stop, li: null, head: null, indexNode: null, body: null, bodyInner: null, open: false };
		const li = document.createElement('li');
		li.className = 'stop';
		li.dataset.open = 'false';

		const row = document.createElement('div');
		row.className = 'stop__row';

		const grip = document.createElement('span');
		grip.className = 'stop__grip';
		grip.setAttribute('aria-hidden', 'true');
		grip.title = t('stopDragHint');
		grip.appendChild(iconGrip());
		grip.addEventListener('pointerdown', event => startDrag(event, entry, grip));

		const button = document.createElement('button');
		button.type = 'button';
		button.className = 'stop__head';
		button.setAttribute('aria-expanded', 'false');

		const indexNode = document.createElement('span');
		indexNode.className = 'stop__index';
		indexNode.textContent = '1';

		const text = document.createElement('span');
		text.className = 'stop__text';
		const line = document.createElement('span');
		line.className = 'stop__line';
		const name = document.createElement('span');
		name.className = 'stop__name';
		const platform = document.createElement('span');
		platform.className = 'stop__platform';
		line.append(name, platform);
		// The summary is an accordion, not a hidden line: revealing it when a switch turns on must grow the row
		// smoothly instead of snapping the list down by one text line.
		const note = document.createElement('span');
		note.className = 'stop__note';
		note.dataset.visible = 'false';
		const summary = document.createElement('span');
		summary.className = 'stop__summary';
		note.appendChild(summary);
		text.append(line, note);

		const remove = document.createElement('button');
		remove.type = 'button';
		remove.className = 'stop__delete';
		remove.title = t('stopDeleteHint');
		remove.setAttribute('aria-description', t('stopDeleteHint'));
		const pie = document.createElement('span');
		pie.className = 'stop__delete-pie';
		pie.setAttribute('aria-hidden', 'true');
		remove.append(pie, iconTrash());
		remove.addEventListener('pointerdown', event => beginDeleteHold(event, entry, remove));
		remove.addEventListener('keydown', event => onDeleteKeyDown(event, entry, remove));
		remove.addEventListener('keyup', event => onDeleteKeyUp(event));
		remove.addEventListener('blur', cancelHold);
		remove.addEventListener('click', event => event.preventDefault());

		const chevron = document.createElementNS(SVG_NS, 'svg');
		chevron.setAttribute('viewBox', '0 0 24 24');
		chevron.setAttribute('width', '18');
		chevron.setAttribute('height', '18');
		chevron.setAttribute('aria-hidden', 'true');
		chevron.setAttribute('focusable', 'false');
		chevron.classList.add('stop__chevron');
		const chevronPath = document.createElementNS(SVG_NS, 'path');
		chevronPath.setAttribute('d', 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6z');
		chevron.appendChild(chevronPath);

		button.append(indexNode, text, chevron);
		row.append(grip, button, remove);

		const body = document.createElement('div');
		body.className = 'stop__body';
		body.dataset.open = 'false';
		body.inert = true;
		const bodyInner = document.createElement('div');
		bodyInner.className = 'stop__body-inner';
		body.appendChild(bodyInner);

		li.append(row, body);

		entry.li = li;
		entry.head = button;
		entry.indexNode = indexNode;
		entry.name = name;
		entry.platform = platform;
		entry.summary = summary;
		entry.note = note;
		entry.remove = remove;
		entry.body = body;
		entry.bodyInner = bodyInner;
		entry.prepare = () => buildBody(entry);

		button.addEventListener('click', () => setExpanded(entry.open ? null : entry));
		button.addEventListener('keydown', event => onHeadKey(event, entry));

		entries.push(entry);
		list.appendChild(li);
		updateRowText(entry);

		if (entering) {
			// Held for the length of the animation: clearing the attribute on the next frame cancels the
			// animation before it can be seen, which is why new stops seemed to appear without any motion.
			li.dataset.entering = 'true';
			let cleared = false;
			const clear = () => {
				if (cleared) {
					return;
				}
				cleared = true;
				delete li.dataset.entering;
				li.removeEventListener('animationend', clear);
			};
			li.addEventListener('animationend', clear);
			setTimeout(clear, 700);
		}
		return entry;
	}

	/** Keeps the row's labels in step with its model stop. */
	function updateRowText(entry) {
		const stop = entry.stop;
		const platform = platformById.get(String(stop.platformId));
		const station = platform && platform.stationId != null ? stationById.get(String(platform.stationId)) : null;

		entry.name.textContent = station ? (formatName(station.name) || t('untitled')) : t('stopUnknownPlatform');
		entry.name.dataset.unknown = platform ? 'false' : 'true';
		const platformName = platform ? formatName(platform.name) : '';
		entry.platform.textContent = platformName;
		entry.platform.hidden = !platformName;

		const parts = [];
		if (stop.customDestination) {
			parts.push(f('stopSummaryDestination', stop.customDestination));
		}
		if (stop.customDwellTime) {
			parts.push(f('stopSummaryDwell', formatStopSeconds(stop.dwellTimeSeconds)));
		}
		if (stop.customAdcTime) {
			parts.push(f('stopSummaryAdc', formatStopSeconds(stop.adcTimeSeconds)));
		}
		if (stop.stopWithoutOpeningDoors) {
			parts.push(t('stopSummaryNoDoors'));
		}
		// A stop that only inherits the platform's dwell time says nothing: repeating "platform dwell 10 s"
		// on twelve rows is noise, and the value is still in the expanded body.
		entry.summary.textContent = parts.join(' · ');
		entry.note.dataset.visible = parts.length === 0 ? 'false' : 'true';
		if (entry.remove) {
			entry.remove.setAttribute('aria-label', f('stopDeleteLabel', platformName ? entry.name.textContent + ' · ' + platformName : entry.name.textContent));
		}
	}

	function renumber() {
		entries.forEach((entry, index) => {
			entry.li.dataset.index = String(index);
			entry.indexNode.textContent = String(index + 1);
		});
		empty.hidden = entries.length > 0;
	}

	function updateCount() {
		const next = String(stops.length);
		if (count.textContent === next) {
			return;
		}
		count.textContent = next;
		count.classList.remove('is-bumped');
		void count.offsetWidth;
		count.classList.add('is-bumped');
		clearTimeout(countTimer);
		countTimer = setTimeout(() => count.classList.remove('is-bumped'), 340);
	}

	// ------------------------------------------------------------- expanding

	function setExpanded(entry) {
		if (expandedEntry === entry) {
			return;
		}
		const previous = expandedEntry;
		expandedEntry = entry;

		if (previous) {
			previous.open = false;
			previous.li.dataset.open = 'false';
			previous.head.setAttribute('aria-expanded', 'false');
			previous.body.dataset.open = 'false';
			previous.body.inert = true;
		}

		if (entry) {
			entry.open = true;
			entry.prepare();
			entry.li.dataset.open = 'true';
			entry.head.setAttribute('aria-expanded', 'true');
			entry.body.dataset.open = 'true';
			entry.body.inert = false;
		}

		if (settings.onStopFocus) {
			settings.onStopFocus(entry ? String(entry.stop.platformId) : null);
		}
		reportLayout();
		if (entry) {
			reveal(entry.li);
		}
	}

	/** Builds the open row's body from its stop, so it never shows a stale draft. */
	function buildBody(entry) {
		const stop = entry.stop;
		const inner = entry.bodyInner;
		inner.textContent = '';

		const fields = document.createElement('div');
		fields.className = 'stop__fields';

		const destination = document.createElement('div');
		destination.className = 'edit-field';
		const destinationLabel = document.createElement('label');
		destinationLabel.className = 'edit-field__label';
		destinationLabel.textContent = t('stopDestination');
		const destinationId = nextFieldId('destination');
		destinationLabel.htmlFor = destinationId;
		const destinationInput = document.createElement('input');
		destinationInput.id = destinationId;
		destinationInput.className = 'edit-field__input';
		destinationInput.type = 'text';
		destinationInput.maxLength = MAX_DESTINATION_LENGTH;
		destinationInput.value = stop.customDestination;
		destinationInput.placeholder = t('stopDestinationPlaceholder');
		destinationInput.addEventListener('input', () => {
			stop.customDestination = destinationInput.value;
			updateRowText(entry);
			notify(false);
		});
		destination.append(destinationLabel, destinationInput);
		fields.appendChild(destination);

		fields.appendChild(switchField('noDoors', t('stopNoDoors'), stop.stopWithoutOpeningDoors, checked => {
			stop.stopWithoutOpeningDoors = checked;
			updateRowText(entry);
			notify(false);
		}));

		const dwellTime = timeField(t('stopDwell'), stop.dwellTimeSeconds, MIN_DWELL_SECONDS, MAX_DWELL_SECONDS, seconds => {
			stop.dwellTimeSeconds = seconds;
			updateRowText(entry);
			notify(false);
		});
		fields.appendChild(switchField('customDwell', t('stopCustomDwell'), stop.customDwellTime, checked => {
			stop.customDwellTime = checked;
			dwellTime.setVisible(checked);
			updateRowText(entry);
			notify(true);
		}));
		fields.appendChild(dwellTime.root);
		dwellTime.setVisible(stop.customDwellTime);

		const adcTime = timeField(t('stopAdc'), stop.adcTimeSeconds, MIN_ADC_SECONDS, MAX_ADC_SECONDS, seconds => {
			stop.adcTimeSeconds = seconds;
			updateRowText(entry);
			notify(false);
		});
		fields.appendChild(switchField('customAdc', t('stopCustomAdc'), stop.customAdcTime, checked => {
			stop.customAdcTime = checked;
			adcTime.setVisible(checked);
			updateRowText(entry);
			notify(true);
		}));
		fields.appendChild(adcTime.root);
		adcTime.setVisible(stop.customAdcTime);

		const actions = document.createElement('div');
		actions.className = 'stop__actions';
		const remove = document.createElement('button');
		remove.type = 'button';
		remove.className = 'button button--text button--small stop__remove';
		remove.textContent = t('stopRemove');
		remove.addEventListener('click', () => removeEntry(entry));
		actions.appendChild(remove);

		inner.append(fields, actions);
	}

	function switchField(suffix, labelText, checked, onChange) {
		const wrapper = document.createElement('div');
		wrapper.className = 'edit-field edit-field--inline edit-field--collapsible';
		wrapper.dataset.collapsed = 'false';
		const inner = document.createElement('div');
		inner.className = 'edit-field__inner';
		const id = nextFieldId(suffix);

		const label = document.createElement('label');
		label.className = 'edit-field__label';
		label.htmlFor = id;
		label.textContent = labelText;

		const control = document.createElement('span');
		control.className = 'switch';
		const input = document.createElement('input');
		input.id = id;
		input.className = 'switch__input';
		input.type = 'checkbox';
		input.checked = Boolean(checked);
		const track = document.createElement('span');
		track.className = 'switch__track';
		track.setAttribute('aria-hidden', 'true');
		const thumb = document.createElement('span');
		thumb.className = 'switch__thumb';
		track.appendChild(thumb);
		control.append(input, track);
		input.addEventListener('change', () => onChange(input.checked));

		inner.append(label, control);
		wrapper.appendChild(inner);
		return wrapper;
	}

	/**
	 * A seconds field that only appears with its switch. The collapse reuses the card's own dependency field
	 * styling, so opening it animates over the same 260ms as every other conditional field.
	 */
	function timeField(labelText, value, min, max, onCommit) {
		let committed = value;

		const root = document.createElement('div');
		root.className = 'edit-field edit-field--collapsible stop__time';
		root.dataset.collapsed = 'true';

		const inner = document.createElement('div');
		inner.className = 'edit-field__inner';

		const label = document.createElement('label');
		label.className = 'edit-field__label';
		label.textContent = labelText;
		const id = nextFieldId('time');
		label.htmlFor = id;

		const input = document.createElement('input');
		input.id = id;
		input.className = 'edit-field__input';
		input.type = 'text';
		input.inputMode = 'decimal';
		input.value = formatStopSeconds(committed);

		input.addEventListener('input', () => {
			const number = Number(input.value);
			if (input.value.trim() === '' || !Number.isFinite(number) || number < min || number > max) {
				input.dataset.invalid = 'true';
				return;
			}
			delete input.dataset.invalid;
			committed = sanitizeStopSeconds(input.value, min, max, committed);
			onCommit(committed);
		});
		input.addEventListener('blur', () => {
			input.value = formatStopSeconds(committed);
			delete input.dataset.invalid;
		});

		inner.append(label, input);
		root.appendChild(inner);

		return {
			root,
			setVisible(visible) {
				root.dataset.collapsed = String(!visible);
				root.inert = !visible;
			}
		};
	}

	function nextFieldId(suffix) {
		fieldSequence += 1;
		return 'stop-field-' + fieldSequence + '-' + suffix;
	}

	function reveal(element) {
		if (!element || typeof element.scrollIntoView !== 'function') {
			return;
		}
		element.scrollIntoView({ block: 'nearest', behavior: prefersReducedMotion() ? 'auto' : 'smooth' });
	}

	function reportLayout() {
		if (settings.onLayoutChange) {
			settings.onLayoutChange();
		}
	}

	/**
	 * Publishes the table: the form needs the new value, the map needs the new markers, and the card needs to
	 * know whether its height changed.
	 */
	function notify(layoutChanged) {
		updateCount();
		updateOptions();
		if (settings.onStopsChange) {
			settings.onStopsChange(stops);
		}
		if (settings.onChange) {
			settings.onChange(stops, Boolean(layoutChanged));
		}
		if (layoutChanged) {
			reportLayout();
		}
	}

	function announce(message) {
		live.textContent = '';
		clearTimeout(liveTimer);
		liveTimer = setTimeout(() => {
			live.textContent = message;
		}, 30);
	}

	// ------------------------------------------------------------- add/remove

	function describePlatform(platformId) {
		const platform = platformById.get(String(platformId));
		const station = platform && platform.stationId != null ? stationById.get(String(platform.stationId)) : null;
		const stationName = station ? (formatName(station.name) || t('untitled')) : t('stopUnknownPlatform');
		const platformName = platform ? formatName(platform.name) : '';
		return platformName ? stationName + ' · ' + platformName : stationName;
	}

	function addStop(platformId) {
		if (!canEdit) {
			return false;
		}
		const id = String(platformId);
		if (!platformById.has(id)) {
			return false;
		}
		if (stops.length >= MAX_STOPS) {
			announce(t('stopsLimitReached'));
			return false;
		}

		const previousLength = stops.length;
		stops = appendStop(stops, id);
		if (stops.length === previousLength) {
			return false;
		}

		entries.forEach((entry, index) => {
			entry.stop = stops[index];
		});
		const entry = appendEntry(stops[stops.length - 1], true);
		renumber();

		if (settings.onStopFlash) {
			settings.onStopFlash(id);
		}
		notify(true);
		announce(f('stopAdded', describePlatform(id)));
		reveal(entry.li);
		return true;
	}

	function removeEntry(entry) {
		const index = entries.indexOf(entry);
		if (index < 0) {
			return;
		}

		if (expandedEntry === entry) {
			expandedEntry = null;
			if (settings.onStopFocus) {
				settings.onStopFocus(null);
			}
		}

		const reduced = prefersReducedMotion();
		entry.li.classList.add('stop--leaving');
		entries.splice(index, 1);
		stops = removeStopAt(stops, index);
		entries.forEach((candidate, position) => {
			candidate.stop = stops[position];
		});

		if (reduced) {
			entry.li.remove();
		} else {
			setTimeout(() => {
				entry.li.remove();
				reportLayout();
			}, REMOVE_MS);
		}

		renumber();
		announce(t('stopRemoved'));
		notify(true);
	}

	/**
	 * A delete that cannot happen by accident: the button only acts after it has been held for 1.25 seconds,
	 * and the pie fill shows how much of that time is left. Releasing early rewinds the pie instead of
	 * deleting; a plain click does nothing at all. Hold works with the pointer and with Space/Enter.
	 */
	function beginDeleteHold(event, entry, button) {
		if (!canEdit || hold) {
			return;
		}
		if (event.type === 'pointerdown') {
			if (event.button != null && event.button !== 0) {
				return;
			}
			event.preventDefault();
			try {
				button.setPointerCapture(event.pointerId);
			} catch (error) {
				// Capture is a nicety; the button's own listeners still see the release.
			}
		} else {
			event.preventDefault();
		}

		hold = {
			entry,
			button,
			pointerId: event.pointerId,
			startedAt: performance.now(),
			frame: 0
		};
		button.classList.add('is-holding');
		button.style.setProperty('--stop-hold', '0');

		const tick = now => {
			if (!hold) {
				return;
			}
			const progress = Math.min(1, (now - hold.startedAt) / DELETE_HOLD_MS);
			button.style.setProperty('--stop-hold', progress.toFixed(3));
			if (progress >= 1) {
				finishDeleteHold(true);
				return;
			}
			hold.frame = requestAnimationFrame(tick);
		};
		hold.frame = requestAnimationFrame(tick);

		if (event.type === 'pointerdown') {
			button.addEventListener('pointerup', onDeleteRelease);
			button.addEventListener('pointercancel', onDeleteRelease);
			button.addEventListener('lostpointercapture', onDeleteRelease);
		}
	}

	function onDeleteRelease(event) {
		if (!hold) {
			return;
		}
		if (event.pointerId != null && hold.pointerId != null && event.pointerId !== hold.pointerId) {
			return;
		}
		finishDeleteHold(false);
	}

	/** @param {boolean} completed true when the half second elapsed, false when the gesture was let go early. */
	function finishDeleteHold(completed) {
		if (!hold) {
			return;
		}
		const active = hold;
		hold = null;
		cancelAnimationFrame(active.frame);
		active.button.removeEventListener('pointerup', onDeleteRelease);
		active.button.removeEventListener('pointercancel', onDeleteRelease);
		active.button.removeEventListener('lostpointercapture', onDeleteRelease);
		try {
			active.button.releasePointerCapture(active.pointerId);
		} catch (error) {
			// Already released, or capture was never taken.
		}
		active.button.classList.remove('is-holding');

		if (completed) {
			active.button.style.setProperty('--stop-hold', '1');
			removeEntry(active.entry);
			return;
		}
		// The custom property is registered with @property, so the rewind is a real transition.
		active.button.style.setProperty('--stop-hold', '0');
	}

	function onDeleteKeyDown(event, entry, button) {
		if ((event.key !== ' ' && event.key !== 'Enter') || event.repeat) {
			return;
		}
		beginDeleteHold(event, entry, button);
	}

	function onDeleteKeyUp(event) {
		if (event.key !== ' ' && event.key !== 'Enter') {
			return;
		}
		finishDeleteHold(false);
	}

	function cancelHold() {
		if (hold) {
			finishDeleteHold(false);
		}
	}

	/**
	 * Reorders both the model and the DOM. Kept in one place so the drag and the keyboard shortcut cannot drift
	 * apart - both end up here with an index pair.
	 */
	function moveEntry(from, to) {		if (from === to || from < 0 || to < 0 || from >= entries.length || to >= entries.length) {
			return;
		}

		const moved = entries[from];
		stops = moveStop(stops, from, to);
		entries.splice(from, 1);
		entries.splice(to, 0, moved);
		entries.forEach((entry, index) => {
			entry.stop = stops[index];
			entry.li.style.transform = '';
		});
		entries.forEach(entry => list.appendChild(entry.li));
		renumber();

		announce(f('stopMovedTo', to + 1));
		notify(true);
		moved.head.focus({ preventScroll: true });
	}

	function onHeadKey(event, entry) {
		if (!event.altKey || (event.key !== 'ArrowUp' && event.key !== 'ArrowDown')) {
			return;
		}
		const index = entries.indexOf(entry);
		const target = index + (event.key === 'ArrowUp' ? -1 : 1);
		if (target < 0 || target >= entries.length) {
			return;
		}
		event.preventDefault();
		moveEntry(index, target);
	}

	// ----------------------------------------------------------------- picker

	function setPickerOpen(open) {
		const next = Boolean(open) && canEdit;
		if (next === pickerOpen) {
			return;
		}
		pickerOpen = next;
		listButton.classList.toggle('is-active', pickerOpen);
		listButton.setAttribute('aria-expanded', String(pickerOpen));

		if (pickerOpen) {
			setPicking(false);
			buildPicker();
			picker.hidden = false;
			filterOptions(search.value);
			search.focus({ preventScroll: true });
		} else {
			picker.hidden = true;
		}
		reportLayout();
	}

	function buildPicker() {
		if (pickerBuilt) {
			return;
		}
		pickerBuilt = true;

		const collator = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
		pickerRows = Array.from(platformById.values())
			.filter(platform => platform && (!transportMode || platform.transportMode === transportMode))
			.map(platform => {
				const station = platform.stationId != null ? stationById.get(String(platform.stationId)) : null;
				return {
					platform,
					stationName: station ? (formatName(station.name) || t('untitled')) : t('stopUnknownPlatform'),
					platformName: platform ? formatName(platform.name) : ''
				};
			})
			.sort((a, b) => collator.compare(a.stationName, b.stationName) || collator.compare(a.platformName, b.platformName));

		optionsHost.textContent = '';
		pickerRows.forEach(row => {
			const button = document.createElement('button');
			button.type = 'button';
			button.className = 'stops__option';
			button.dataset.id = String(row.platform.id);
			button.dataset.search = (row.stationName + ' ' + row.platformName).toLowerCase();
			button.dataset.label = row.platformName ? row.stationName + ' · ' + row.platformName : row.stationName;

			const text = document.createElement('span');
			text.className = 'stops__option-text';
			const station = document.createElement('span');
			station.className = 'stops__option-station';
			station.textContent = row.stationName;
			const platform = document.createElement('span');
			platform.className = 'stops__option-platform';
			platform.textContent = row.platformName;
			platform.hidden = !row.platformName;
			text.append(station, platform);

			const badge = document.createElement('span');
			badge.className = 'stops__option-count';
			badge.hidden = true;

			const plus = document.createElementNS(SVG_NS, 'svg');
			plus.setAttribute('viewBox', '0 0 24 24');
			plus.setAttribute('width', '16');
			plus.setAttribute('height', '16');
			plus.setAttribute('aria-hidden', 'true');
			plus.setAttribute('focusable', 'false');
			plus.classList.add('stops__option-plus');
			const plusPath = document.createElementNS(SVG_NS, 'path');
			plusPath.setAttribute('d', 'M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6V5z');
			plus.appendChild(plusPath);

			button.append(text, badge, plus);
			button.addEventListener('click', () => {
				if (addStop(row.platform.id)) {
					flashOption(button);
				}
			});
			optionsHost.appendChild(button);
		});

		updateOptions();
	}

	function flashOption(button) {
		button.classList.remove('is-added');
		void button.offsetWidth;
		button.classList.add('is-added');
		setTimeout(() => button.classList.remove('is-added'), 620);
	}

	function filterOptions(query) {
		if (!pickerBuilt) {
			return;
		}
		const needle = String(query || '').trim().toLowerCase();
		let shown = 0;
		optionsHost.querySelectorAll('.stops__option').forEach(button => {
			const match = needle === '' || (button.dataset.search || '').includes(needle);
			button.hidden = !match;
			if (match) {
				shown += 1;
			}
		});
		pickerEmpty.hidden = shown > 0;
	}

	/** Refreshes the "already in this route N times" counters without rebuilding the option buttons. */
	function updateOptions() {
		if (!pickerBuilt) {
			return;
		}
		optionsHost.querySelectorAll('.stops__option').forEach(button => {
			const times = stopCount(stops, button.dataset.id);
			const badge = button.querySelector('.stops__option-count');
			badge.textContent = '×' + times;
			badge.hidden = times === 0;
			button.dataset.added = times > 0 ? 'true' : 'false';
			const label = button.dataset.label || '';
			button.setAttribute('aria-label', times > 0
				? f('stopAddOptionLabel', label, times)
				: f('stopAddLabel', label));
		});
	}

	// ------------------------------------------------------------- map pick

	function setPicking(next) {
		const value = Boolean(next) && canEdit;
		if (picking === value) {
			return;
		}
		picking = value;
		pickButton.classList.toggle('is-active', picking);
		pickButton.setAttribute('aria-pressed', String(picking));

		if (picking) {
			if (pickerOpen) {
				setPickerOpen(false);
			}
			showHint(t('stopsPickHint'), null);
		} else {
			hideHint();
		}

		if (settings.onPickModeChange) {
			settings.onPickModeChange(picking);
		}
		reportLayout();
	}

	function showHint(text, tone) {
		hint.textContent = text;
		hint.hidden = false;
		if (tone) {
			hint.dataset.tone = tone;
		} else {
			delete hint.dataset.tone;
		}
	}

	function hideHint() {
		hint.hidden = true;
		delete hint.dataset.tone;
		clearTimeout(warnTimer);
	}

	function warnWrongMode() {
		if (!picking) {
			return;
		}
		showHint(t('stopsPickWrongMode'), 'warn');
		clearTimeout(warnTimer);
		warnTimer = setTimeout(() => {
			if (picking) {
				showHint(t('stopsPickHint'), null);
			}
		}, 1600);
	}

	// ------------------------------------------------------------------ drag

	function startDrag(event, entry, grip) {
		if (!canEdit || entries.length < 2 || drag) {
			return;
		}
		if (event.button != null && event.button !== 0) {
			return;
		}
		event.preventDefault();
		event.stopPropagation();
		cancelHold();

		const rect = entry.li.getBoundingClientRect();
		const scroller = scrollParent(list);

		drag = {
			pointerId: event.pointerId,
			grip,
			entry,
			index: entries.indexOf(entry),
			startY: event.clientY,
			grabOffset: event.clientY - rect.top,
			left: rect.left,
			width: rect.width,
			rowHeight: rect.height,
			step: rect.height + readGap(list),
			scroller,
			scrollStart: scroller ? scroller.scrollTop : 0,
			active: false,
			target: entries.indexOf(entry),
			lastY: event.clientY,
			scrollDir: 0,
			contentTops: [],
			ghost: null,
			offsetY: 0,
			frame: 0
		};

		try {
			grip.setPointerCapture(event.pointerId);
		} catch (error) {
			// Pointer capture is a nicety; the grip's own listeners still receive the move events.
		}
		grip.addEventListener('pointermove', onDragMove);
		grip.addEventListener('pointerup', onDragEnd);
		grip.addEventListener('pointercancel', onDragCancel);
		grip.addEventListener('lostpointercapture', onDragCancel);
	}

	function onDragMove(event) {
		if (!drag || event.pointerId !== drag.pointerId) {
			return;
		}
		// A mouse move with no buttons held means the release happened somewhere the page never saw (another
		// window, a native menu). Treating it as a drag would leave the row floating under the cursor.
		if (drag.active && event.pointerType === 'mouse' && event.buttons === 0) {
			cancelDrag();
			return;
		}
		drag.lastY = event.clientY;
		if (!drag.active) {
			if (Math.abs(event.clientY - drag.startY) < DRAG_THRESHOLD_PX) {
				return;
			}
			activateDrag();
		}
		updateShifts();
		updateGhost();
		updateAutoScroll(event.clientY);
		event.preventDefault();
	}

	function activateDrag() {
		drag.active = true;
		section.dataset.dragging = 'true';
		document.body.classList.add('is-dragging-stop');
		drag.entry.li.classList.add('stop--dragging');

		const listTop = list.getBoundingClientRect().top;
		drag.contentTops = entries.map(entry => entry.li.getBoundingClientRect().top - listTop + drag.scrollStart);

		// One ghost only: a leftover from an interrupted drag must never stack under the new one.
		document.querySelectorAll('.stop-ghost').forEach(node => node.remove());
		const ghost = drag.entry.li.cloneNode(true);
		const body = ghost.querySelector('.stop__body');
		if (body) {
			body.remove();
		}
		ghost.classList.add('stop-ghost');
		ghost.classList.remove('stop--dragging', 'stop--leaving', 'stop--moved');
		ghost.removeAttribute('data-index');
		ghost.removeAttribute('data-open');
		ghost.removeAttribute('data-entering');
		ghost.style.left = drag.left + 'px';
		ghost.style.width = drag.width + 'px';
		ghost.style.top = (drag.startY - drag.grabOffset) + 'px';
		document.body.appendChild(ghost);
		drag.ghost = ghost;

		drag.frame = requestAnimationFrame(dragFrame);
	}

	function dragFrame() {
		if (!drag || !drag.active) {
			return;
		}
		if (drag.scrollDir && drag.scroller) {
			const before = drag.scroller.scrollTop;
			drag.scroller.scrollTop = before + drag.scrollDir * AUTO_SCROLL_STEP_PX;
			if (drag.scroller.scrollTop !== before) {
				updateShifts();
			}
		}
		drag.frame = requestAnimationFrame(dragFrame);
	}

	/** @returns {number} the pointer's Y in the list's own (scroll-independent) coordinates. */
	function pointerContentY(clientY) {
		const scroll = drag.scroller ? drag.scroller.scrollTop : 0;
		return clientY - list.getBoundingClientRect().top + scroll;
	}

	function updateShifts() {
		const pointer = pointerContentY(drag.lastY);
		let target = 0;
		for (let index = 0; index < drag.contentTops.length; index += 1) {
			if (pointer >= drag.contentTops[index] + drag.rowHeight / 2) {
				target = index;
			}
		}
		drag.target = target;

		entries.forEach((entry, index) => {
			if (index === drag.index) {
				return;
			}
			let shift = 0;
			if (drag.index < target && index > drag.index && index <= target) {
				shift = -drag.step;
			} else if (drag.index > target && index >= target && index < drag.index) {
				shift = drag.step;
			}
			entry.li.style.transform = shift === 0 ? '' : 'translateY(' + shift + 'px)';
		});
	}

	function updateGhost() {
		if (!drag.ghost) {
			return;
		}
		drag.offsetY = drag.lastY - drag.startY;
		drag.ghost.style.transform = 'translate3d(0, ' + drag.offsetY + 'px, 0)';
	}

	function updateAutoScroll(clientY) {
		if (!drag.scroller) {
			drag.scrollDir = 0;
			return;
		}
		const rect = drag.scroller.getBoundingClientRect();
		if (clientY < rect.top + AUTO_SCROLL_EDGE_PX) {
			drag.scrollDir = -Math.min(1, Math.max(0, 1 - (clientY - rect.top) / AUTO_SCROLL_EDGE_PX));
		} else if (clientY > rect.bottom - AUTO_SCROLL_EDGE_PX) {
			drag.scrollDir = Math.min(1, Math.max(0, 1 - (rect.bottom - clientY) / AUTO_SCROLL_EDGE_PX));
		} else {
			drag.scrollDir = 0;
		}
	}

	function onDragEnd(event) {
		if (!drag || event.pointerId !== drag.pointerId) {
			return;
		}
		const info = drag;

		if (!info.active) {
			releaseDrag(info);
			return;
		}

		const { index, target } = info;
		const ghost = info.ghost;
		const ghostRect = ghost ? ghost.getBoundingClientRect() : null;
		releaseDrag(info);

		if (target === index || !ghost || !ghostRect) {
			finishGhost(ghost, 0);
			return;
		}

		moveEntry(index, target);

		// The moved row is already in its new place, and still hidden. The ghost flies into its slot, which is
		// what makes the drop read as "the row landed there" instead of a teleport.
		const slot = entries[target];
		if (!slot) {
			finishGhost(ghost, 0);
			return;
		}
		const slotRect = slot.li.getBoundingClientRect();
		const delta = slotRect.top - ghostRect.top;
		ghost.style.transition = 'transform ' + GHOST_MS + 'ms cubic-bezier(0.2, 0, 0.2, 1), opacity ' + GHOST_MS + 'ms linear';
		ghost.style.transform = 'translate3d(0, ' + (info.offsetY + delta) + 'px, 0)';
		ghost.style.opacity = '0';
		setTimeout(() => {
			ghost.remove();
			slot.li.classList.remove('stop--dragging');
			slot.li.classList.add('stop--moved');
			setTimeout(() => slot.li.classList.remove('stop--moved'), 700);
		}, prefersReducedMotion() ? 0 : GHOST_MS);
	}

	function onDragCancel(event) {
		if (!drag || drag.releasing || event.pointerId !== drag.pointerId) {
			return;
		}
		const ghost = drag.ghost;
		releaseDrag(drag);
		finishGhost(ghost, 0);
	}

	/** Detaches the drag without touching the model, and restores every row's transform. */
	function releaseDrag(info) {
		if (!info || info.releasing) {
			return;
		}
		// Releasing the pointer capture can dispatch lostpointercapture synchronously; without this guard the
		// cancel handler would re-enter this function while the first cleanup is still running.
		info.releasing = true;
		cancelAnimationFrame(info.frame);
		try {
			info.grip.releasePointerCapture(info.pointerId);
		} catch (error) {
			// Already released, or capture was never taken.
		}
		info.grip.removeEventListener('pointermove', onDragMove);
		info.grip.removeEventListener('pointerup', onDragEnd);
		info.grip.removeEventListener('pointercancel', onDragCancel);
		info.grip.removeEventListener('lostpointercapture', onDragCancel);
		delete section.dataset.dragging;
		document.body.classList.remove('is-dragging-stop');
		entries.forEach(entry => {
			if (entry.li !== (info.entry && info.entry.li)) {
				entry.li.style.transform = '';
			}
		});
		info.entry.li.classList.remove('stop--dragging');
		if (drag === info) {
			drag = null;
		}
	}

	/** Fades the floating copy away, optionally after a short slide, and then removes it. */
	function finishGhost(ghost, deltaY) {
		if (!ghost) {
			return;
		}
		if (prefersReducedMotion() || !deltaY) {
			ghost.remove();
			return;
		}
		ghost.style.transition = 'transform ' + GHOST_MS + 'ms cubic-bezier(0.2, 0, 0.2, 1), opacity ' + GHOST_MS + 'ms linear';
		ghost.style.transform = 'translate3d(0, ' + deltaY + 'px, 0)';
		ghost.style.opacity = '0';
		setTimeout(() => ghost.remove(), GHOST_MS);
	}

	function cancelDrag() {
		if (drag) {
			const ghost = drag.ghost;
			releaseDrag(drag);
			if (ghost) {
				ghost.remove();
			}
		}
	}

	/**
	 * The pointerup that ends a drag is never delivered when another window takes focus (Windows key, Alt+Tab,
	 * a native menu). Without this the ghost stayed on screen and the rows stayed shifted.
	 */
	function cancelDragOnBlur() {
		cancelHold();
		if (drag) {
			cancelDrag();
		}
	}

	function onVisibilityChange() {
		if (document.hidden) {
			cancelHold();
			if (drag) {
				cancelDrag();
			}
		}
	}

	function scrollParent(element) {
		let node = element.parentNode;
		while (node && node.nodeType === 1) {
			const style = typeof window.getComputedStyle === 'function' ? window.getComputedStyle(node) : null;
			if (style && (style.overflowY === 'auto' || style.overflowY === 'scroll')) {
				return node;
			}
			node = node.parentNode;
		}
		return null;
	}

	function readGap(element) {
		const style = typeof window.getComputedStyle === 'function' ? window.getComputedStyle(element) : null;
		const gap = style ? parseFloat(style.rowGap) : NaN;
		return Number.isFinite(gap) ? gap : 4;
	}
}

function prefersReducedMotion() {
	return typeof window !== 'undefined'
		&& typeof window.matchMedia === 'function'
		&& window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

function iconButton(label, icon) {
	const button = document.createElement('button');
	button.type = 'button';
	button.className = 'stops__tool';
	button.setAttribute('aria-label', label);
	button.title = label;
	button.appendChild(icon);
	return button;
}

function iconList() {
	return icon('M4 6h2v2H4V6zm4 0h12v2H8V6zM4 11h2v2H4v-2zm4 0h12v2H8v-2zM4 16h2v2H4v-2zm4 0h12v2H8v-2z');
}

function iconPin() {
	return icon('M12 2a7 7 0 0 0-7 7c0 5.2 7 13 7 13s7-7.8 7-13a7 7 0 0 0-7-7zm0 9.5A2.5 2.5 0 1 1 14.5 9 2.5 2.5 0 0 1 12 11.5z');
}

function iconTrash() {
	return icon('M6 19a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z');
}

function iconGrip() {
	const svg = document.createElementNS(SVG_NS, 'svg');
	svg.setAttribute('viewBox', '0 0 24 24');
	svg.setAttribute('width', '14');
	svg.setAttribute('height', '14');
	svg.setAttribute('aria-hidden', 'true');
	svg.setAttribute('focusable', 'false');
	[7, 12, 17].forEach(y => {
		[9, 15].forEach(x => {
			const dot = document.createElementNS(SVG_NS, 'circle');
			dot.setAttribute('cx', String(x));
			dot.setAttribute('cy', String(y));
			dot.setAttribute('r', '1.6');
			svg.appendChild(dot);
		});
	});
	return svg;
}

function icon(pathData) {
	const svg = document.createElementNS(SVG_NS, 'svg');
	svg.setAttribute('viewBox', '0 0 24 24');
	svg.setAttribute('width', '18');
	svg.setAttribute('height', '18');
	svg.setAttribute('aria-hidden', 'true');
	svg.setAttribute('focusable', 'false');
	const path = document.createElementNS(SVG_NS, 'path');
	path.setAttribute('d', pathData);
	svg.appendChild(path);
	return svg;
}
