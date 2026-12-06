import { f, t } from './i18n.js?v=114';

const HOLD_MS = 1200;
const HOLD_DONE_MS = 1100;

let elements = null;
let handlers = {};
let index = { routeById: new Map(), depotById: new Map(), sidingById: new Map(), platformById: new Map(), stationById: new Map() };
let currentTrain = null;
let tracked = false;
let canEdit = false;
let dispatchAvailable = false;
let pending = null;
let dispatchOverlay = null;
let dispatchOpen = true;
let dispatchSettleTimer = null;
let dispatchVisibleState = null;
let restoreFocus = false;
let lastStatusKey = null;
let lastNextStopId = null;
let bannerTimer = null;
let toastSize = null;
let panelHeight = 0;
let panelBodyHeight = 0;
let lastLeft = null;
let lastTop = null;
let holdDown = null;

function el() {
    if (elements) {
        return elements;
    }
    const toast = document.getElementById('train-toast');
    if (!toast) {
        return null;
    }
    elements = {
        toast,
        mark: document.getElementById('train-toast-mark'),
        name: document.getElementById('train-toast-name'),
        close: document.getElementById('train-toast-close'),
        status: document.getElementById('train-toast-status'),
        speed: document.getElementById('train-toast-speed'),
        route: document.getElementById('train-toast-route'),
        origin: document.getElementById('train-toast-origin'),
        journey: document.getElementById('train-toast-journey'),
        destination: document.getElementById('train-toast-destination'),
        next: document.getElementById('train-toast-next'),
        depot: document.getElementById('train-toast-depot'),
        formation: document.getElementById('train-toast-formation'),
        id: document.getElementById('train-toast-id'),
        action: document.getElementById('train-toast-action'),
        emergency: document.getElementById('train-toast-emergency'),
        emergencyLabel: document.getElementById('train-toast-emergency-label'),
        emergencyLabelTop: document.getElementById('train-toast-emergency-label-top'),
        dispatchToggle: document.getElementById('train-toast-dispatch-toggle'),
        dispatchPanel: document.getElementById('train-toast-dispatch-panel'),
        dispatchBody: document.getElementById('train-toast-dispatch-body'),
        dispatchHint: document.getElementById('train-toast-dispatch-hint'),
        dispatchRow: document.getElementById('train-toast-dispatch-row'),
        dispatch: document.getElementById('train-toast-dispatch'),
        banner: document.getElementById('train-banner')
    };
    return elements;
}

/** The hold duration is part of the instruction, so every label derives it from the constant. */
function holdSeconds() {
    return (HOLD_MS / 1000).toFixed(1);
}

function prefersReducedMotion() {
    return typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/**
 * The hold control of the dispatch section.
 *
 * The fill is driven linearly while the pointer is down, so the gesture reads as a countdown rather than a
 * spring that may or may not finish. Everything after it is a spring, in the same "stiffness damping" form
 * the design uses: the fill springs back on an early release (and shakes "no"), the control collapses to a
 * square on success, and expands into the next available action when the confirmation beat is over.
 */
function createHold(button, onComplete, onReset) {
    const state = {
        phase: 'idle',
        progress: 0,
        progressV: 0,
        width: 0,
        widthV: 0,
        morph: false,
        full: 0,
        dot: 40,
        squash: 1,
        squashV: 0,
        squashTarget: 1,
        shake: 0,
        shakeV: 0,
        raf: 0,
        last: 0,
        doneTimer: 0
    };

    const RELEASE = [260, 14];
    const MORPH = [320, 20];
    const SQUASH = [520, 20];
    const SHAKE = [700, 9];

    function damping(stiffness, value) {
        return prefersReducedMotion() ? 2 * Math.sqrt(stiffness) : value;
    }

    function spring(key, target, stiffness, dampingValue, dt) {
        const velocityKey = key + 'V';
        const acceleration = -stiffness * (state[key] - target)
            - damping(stiffness, dampingValue) * state[velocityKey];
        state[velocityKey] += acceleration * dt;
        state[key] += state[velocityKey] * dt;
    }

    function render() {
        button.style.setProperty('--train-hold', state.progress.toFixed(4));
        if (state.morph) {
            // The card is only 288px wide; the morph spring's overshoot is capped so the control never
            // pushes past the card's padding, and never pinches narrower than the check it has to hold.
            let width = Math.min(Math.max(0, state.width), state.full || Infinity);
            if (state.phase === 'done' && state.dot) {
                width = Math.max(width, state.dot * 0.9);
            }
            button.style.width = width.toFixed(2) + 'px';
        }
        button.style.transform = 'translateX(' + state.shake.toFixed(2) + 'px) scale(' + state.squash.toFixed(4) + ')';
    }

    function atRest(target) {
        return Math.abs(state.progress - target) < 0.001
            && Math.abs(state.progressV) < 0.02
            && Math.abs(state.squash - 1) < 0.001
            && Math.abs(state.squashV) < 0.02
            && Math.abs(state.shake) < 0.05
            && Math.abs(state.shakeV) < 0.5;
    }

    function active() {
        if (state.phase === 'holding' || state.phase === 'done' || state.morph) {
            return true;
        }
        return !atRest(state.phase === 'pending' ? 1 : 0);
    }

    function step(dt) {
        if (state.phase === 'holding') {
            state.progress = Math.min(1, state.progress + dt / (HOLD_MS / 1000));
            state.progressV = 0;
            if (state.progress >= 1) {
                complete();
                return;
            }
        } else if (state.phase === 'idle') {
            spring('progress', 0, RELEASE[0], RELEASE[1], dt);
        }
        if (state.morph) {
            spring('width', state.phase === 'done' ? state.dot : state.full, MORPH[0], MORPH[1], dt);
            if (state.phase !== 'done' && state.width > state.full - 0.6 && Math.abs(state.widthV) < 8) {
                state.morph = false;
                state.width = state.full;
                button.style.width = '';
            }
        }
        spring('squash', state.squashTarget, SQUASH[0], SQUASH[1], dt);
        spring('shake', 0, SHAKE[0], SHAKE[1], dt);
    }

    function frame(now) {
        state.raf = 0;
        const dt = Math.min(Math.max((now - state.last) / 1000, 0), 1 / 30);
        state.last = now;
        // Four substeps keep the springs stable when a frame is long (tab switch, GC pause).
        for (let i = 0; i < 4; i++) {
            step(dt / 4);
        }
        render();
        if (active()) {
            start();
        }
    }

    function start() {
        if (state.raf) {
            return;
        }
        state.last = performance.now();
        state.raf = requestAnimationFrame(frame);
    }

    function complete() {
        if (state.phase !== 'holding') {
            return;
        }
        state.progress = 1;
        state.progressV = 0;
        state.phase = 'pending';
        state.squashTarget = 1;
        button.dataset.state = 'pending';
        render();
        if (onComplete) {
            onComplete();
        }
    }

    function begin() {
        if (state.phase !== 'idle' || button.disabled) {
            return;
        }
        // A hold may start while the control is still expanding back after a confirmation: drop the morph
        // and measure the natural width instead of ignoring the press.
        state.morph = false;
        button.style.width = '';
        state.full = button.getBoundingClientRect().width || 0;
        state.progress = 0;
        state.progressV = 0;
        state.shake = 0;
        state.shakeV = 0;
        state.phase = 'holding';
        state.squashTarget = 0.97;
        button.dataset.state = 'holding';
        start();
    }

    function release() {
        if (state.phase !== 'holding') {
            return;
        }
        state.phase = 'idle';
        state.squashTarget = 1;
        // The further the fill got, the harder it shakes "no"; it is the only feedback for a near miss.
        state.shakeV += 260 * Math.min(1, state.progress * 2 + 0.3);
        button.dataset.state = 'idle';
        start();
    }

    function cancel() {
        if (state.phase !== 'holding') {
            return;
        }
        state.phase = 'idle';
        state.squashTarget = 1;
        button.dataset.state = 'idle';
        start();
    }

    function succeed() {
        if (state.phase !== 'pending') {
            return;
        }
        state.phase = 'done';
        state.dot = Math.max(24, button.offsetHeight || 40);
        state.full = state.full || button.getBoundingClientRect().width || state.dot;
        if (!state.morph) {
            state.width = state.full;
        }
        state.widthV = 0;
        state.morph = true;
        state.squashV += 2.5;
        button.dataset.state = 'done';
        clearTimeout(state.doneTimer);
        state.doneTimer = setTimeout(reset, HOLD_DONE_MS);
        start();
    }

    function reset() {
        state.phase = 'idle';
        state.progress = 0;
        state.progressV = 0;
        state.squashTarget = 1;
        state.morph = true;
        state.widthV = 0;
        button.dataset.state = 'idle';
        if (onReset) {
            onReset();
        }
        start();
    }

    function fail() {
        if (state.phase !== 'pending') {
            return;
        }
        state.phase = 'idle';
        state.squashTarget = 1;
        state.shakeV += 260 * Math.min(1, state.progress * 2 + 0.3);
        button.dataset.state = 'idle';
        if (onReset) {
            onReset();
        }
        start();
    }

    function abort() {
        clearTimeout(state.doneTimer);
        if (state.raf) {
            cancelAnimationFrame(state.raf);
        }
        state.raf = 0;
        state.phase = 'idle';
        state.progress = 0;
        state.progressV = 0;
        state.width = 0;
        state.widthV = 0;
        state.morph = false;
        state.squash = 1;
        state.squashV = 0;
        state.squashTarget = 1;
        state.shake = 0;
        state.shakeV = 0;
        button.dataset.state = 'idle';
        button.style.width = '';
        button.style.transform = '';
        button.style.setProperty('--train-hold', '0');
    }

    return {
        start: begin,
        release,
        cancel,
        succeed,
        fail,
        abort,
        phase: () => state.phase
    };
}

export function init(options) {
    handlers = options || {};
    const nodes = el();
    if (!nodes) {
        return;
    }
    nodes.close.addEventListener('click', () => {
        hide();
        if (handlers.onClose) {
            handlers.onClose();
        }
    });
    nodes.action.addEventListener('click', () => {
        if (!currentTrain) {
            return;
        }
        if (tracked) {
            if (handlers.onStop) {
                handlers.onStop();
            }
            setTracked(false);
        } else if (handlers.onTrack) {
            handlers.onTrack(currentTrain.id);
        }
    });
    if (nodes.dispatchToggle) {
        nodes.dispatchToggle.addEventListener('click', () => {
            dispatchOpen = !dispatchOpen;
            applyPanel(dispatchVisible() && dispatchOpen, true);
        });
    }
    if (nodes.emergency) {
        holdDown = createHold(nodes.emergency, handleHoldComplete, () => {
            if (currentTrain) {
                updateEmergencyButton(currentTrain);
            }
        });
        const emergency = nodes.emergency;
        emergency.addEventListener('pointerdown', event => {
            if (event.pointerType === 'mouse' && event.button !== 0) {
                return;
            }
            try {
                emergency.setPointerCapture(event.pointerId);
            } catch (error) {
                // A synthetic pointer has no capture; the gesture still works without it.
            }
            holdDown.start();
        });
        emergency.addEventListener('pointerup', () => holdDown.release());
        emergency.addEventListener('pointercancel', () => holdDown.cancel());
        emergency.addEventListener('lostpointercapture', () => holdDown.cancel());
        emergency.addEventListener('contextmenu', event => event.preventDefault());
        emergency.addEventListener('keydown', event => {
            if (event.key !== ' ' && event.key !== 'Enter') {
                return;
            }
            event.preventDefault();
            if (!event.repeat) {
                holdDown.start();
            }
        });
        emergency.addEventListener('keyup', event => {
            if (event.key === ' ' || event.key === 'Enter') {
                holdDown.release();
            }
        });
        emergency.addEventListener('blur', () => holdDown.cancel());
    }
    // Losing the window mid-hold (Alt+Tab, the Windows key) must cancel: an emergency command must never
    // fire because the pointer left the page with the button still counting down.
    window.addEventListener('blur', () => {
        if (holdDown) {
            holdDown.cancel();
        }
    });
    document.addEventListener('visibilitychange', () => {
        if (document.hidden && holdDown) {
            holdDown.cancel();
        }
    });
    document.addEventListener('keydown', event => {
        if (event.key === 'Escape' && isOpen()) {
            hide();
            if (handlers.onClose) {
                handlers.onClose();
            }
        }
    });
}

export function setCanEdit(nextCanEdit) {
    canEdit = Boolean(nextCanEdit);
    syncDispatchVisibility();
    if (currentTrain) {
        updateEmergencyButton(currentTrain);
    }
}

export function setDispatchAvailable(available) {
    dispatchAvailable = Boolean(available);
    syncDispatchVisibility();
    if (currentTrain) {
        updateEmergencyButton(currentTrain);
    }
}

export function setIndex(nextIndex) {
    index = nextIndex || index;
}

function cleanName(value) {
    return typeof value === 'string' ? value.replace(/\|/g, ' ').trim() : '';
}

function routeName(train) {
    const route = train.routeId ? index.routeById.get(train.routeId) : null;
    return route && cleanName(route.name) ? cleanName(route.name) : t('trainNoRoute');
}

function depotName(train) {
    const depot = train.depotId ? index.depotById.get(train.depotId) : null;
    return depot && cleanName(depot.name) ? cleanName(depot.name) : t('trainNoDepot');
}

function sidingName(train) {
    const siding = train.sidingId ? index.sidingById.get(train.sidingId) : null;
    const name = siding ? cleanName(siding.name) : '';
    return name || t('trainTitle');
}

function stopName(platformId) {
    const platform = platformId ? index.platformById.get(String(platformId)) : null;
    if (!platform) {
        return t('trainNoStop');
    }
    const station = platform.stationId ? index.stationById.get(platform.stationId) : null;
    return cleanName(station && station.name) || cleanName(platform.name) || t('trainNoStop');
}

function routeTermini(train) {
    const route = train.routeId ? index.routeById.get(train.routeId) : null;
    const platforms = route && Array.isArray(route.platformIds) ? route.platformIds : [];
    if (platforms.length === 0) {
        return { origin: t('trainNoStop'), destination: t('trainNoStop'), known: false };
    }
    const idOf = entry => entry && typeof entry === 'object' ? (entry.platformId ?? entry) : entry;
    const first = stopName(idOf(platforms[0]));
    const last = stopName(idOf(platforms[platforms.length - 1]));
    return train.reversed
        ? { origin: last, destination: first, known: true }
        : { origin: first, destination: last, known: true };
}

function nextStopId(train) {
	return train.nextStopId != null ? train.nextStopId : (train.nextPlatformId == null ? null : String(train.nextPlatformId));
}

function nextStopName(train) {
	const id = nextStopId(train);
	if (!id) {
		return t('trainNoStop');
	}
	if (train.nextStopKind === 'siding') {
		const siding = index.sidingById.get(String(id));
		const name = siding ? cleanName(siding.name) : '';
		return f('trainDepotStop', name || t('trainNoDepot'));
	}
	const platform = index.platformById.get(String(id));
	if (!platform) {
		return t('trainNoStop');
	}
	const station = platform.stationId ? index.stationById.get(platform.stationId) : null;
	return cleanName(station && station.name) || cleanName(platform.name) || t('trainNoStop');
}

function statusKey(train) {
    if (train.emergency === 'braking') {
        return 'emergency-braking';
    }
    if (train.emergency === 'holding') {
        return 'emergency-hold';
    }
    if (train.hold) {
        return 'held';
    }
    if (train.doors > 0.05) {
        return 'doors';
    }
    if (train.manual) {
        return 'manual';
    }
    if (train.speed > 0.001) {
        return 'running';
    }
    return train.onRoute ? 'stopped' : 'idle';
}

function statusText(train) {
    switch (statusKey(train)) {
        case 'emergency-braking':
            return t('trainStatusEmergencyBraking');
        case 'emergency-hold':
            return t('trainStatusEmergencyHold');
        case 'held':
            return t('trainStatusHeld');
        case 'doors':
            return t('trainStatusDoors');
        case 'manual':
            return t('trainStatusManual');
        case 'running':
            return t('trainStatusRunning');
        case 'idle':
            return t('trainStatusOffRoute');
        default:
            return t('trainStatusStopped');
    }
}

const SPEED_UNIT = 'km/h';

function speedValue(train) {
    return Math.round(train.speed * 20 * 3.6);
}

function speedText(train) {
    return speedValue(train) + ' ' + SPEED_UNIT;
}

function formationText(train) {
    return f('trainCarsValue', train.cars);
}

function setText(node, value) {
    if (node && node.textContent !== value) {
        node.textContent = value;
        return true;
    }
    return false;
}

/** The route colour identifies the train at a glance; no colour falls back to the accent. */
function setMark(node, color) {
    if (!node) {
        return;
    }
    const next = typeof color === 'number' && color > 0
        ? '#' + (color & 0xffffff).toString(16).padStart(6, '0')
        : '';
    if (node.style.backgroundColor !== next) {
        node.style.backgroundColor = next;
    }
}

/** Placeholders ("No stop", "No route") must not read like a real name. */
function setEmpty(node, empty) {
    if (node && node.dataset) {
        node.dataset.empty = empty ? 'true' : 'false';
    }
}

/*
 * The hero name gets two 24px lines. Past that it steps down instead of pushing everything else out of
 * the card; the name still wraps whole, it just stops shouting.
 */
function fitNext(node) {
    if (!node) {
        return;
    }
    delete node.dataset.scale;
    if (node.offsetHeight > 52) {
        node.dataset.scale = 'compact';
    }
}

function updateContents(train) {
    const nodes = el();
    if (!nodes || !train) {
        return false;
    }
    const termini = routeTermini(train);
    setText(nodes.name, sidingName(train));
    setText(nodes.status, statusText(train));
    setText(nodes.speed, String(speedValue(train)));
    const nextChanged = setText(nodes.next, nextStopName(train));
    setEmpty(nodes.next, !nextStopId(train));
    setText(nodes.origin, termini.origin);
    setText(nodes.destination, termini.destination);
    if (nodes.journey) {
        nodes.journey.hidden = !termini.known;
    }
    setText(nodes.formation, formationText(train));
    setText(nodes.route, routeName(train));
    setText(nodes.depot, depotName(train));
    setText(nodes.id, train.id);
    setMark(nodes.mark, train.color);
    nodes.toast.dataset.status = statusKey(train);
    nodes.action.textContent = tracked ? t('trainStopTracking') : t('trainTrack');
    updateDispatch(train);
    return nextChanged;
}

function isDispatchStatusKey(key) {
    return key === 'emergency-braking' || key === 'emergency-hold' || key === 'held';
}

/**
 * The HTTP response is a server-authored confirmation that lets the button flip immediately after a
 * resume, so the physical recovery period can be interrupted by another emergency. The SSE frame
 * remains the long-lived source of truth and clears this overlay as soon as it carries the revision.
 */
function effectiveDispatch(train) {
    if (dispatchOverlay && dispatchOverlay.trainId === train.id) {
        const frameRevision = Number(train.dispatchRevision) || 0;
        if (Date.now() > dispatchOverlay.expiresAt || frameRevision >= dispatchOverlay.revision) {
            dispatchOverlay = null;
        } else {
            return {
                emergency: dispatchOverlay.phase || 'none',
                hold: Boolean(dispatchOverlay.hold),
                revision: dispatchOverlay.revision
            };
        }
    }
    return {
        emergency: train.emergency || 'none',
        hold: Boolean(train.hold),
        revision: Number(train.dispatchRevision) || 0
    };
}

function updateDispatch(train) {
    const nodes = el();
    if (!nodes || !train) {
        return;
    }
    const effective = effectiveDispatch(train);
    const by = typeof train.dispatchBy === 'string' ? train.dispatchBy : '';
    const showRow = (effective.emergency !== 'none' || effective.hold) && by.length > 0;
    if (nodes.dispatchRow && nodes.dispatchRow.dataset.open !== (showRow ? 'true' : 'false')) {
        nodes.dispatchRow.dataset.open = showRow ? 'true' : 'false';
        nodes.dispatchRow.setAttribute('aria-hidden', showRow ? 'false' : 'true');
        toastSize = null;
    }
    if (showRow && nodes.dispatch) {
        setText(nodes.dispatch, f('trainDispatchBy', by));
        nodes.dispatch.dataset.tone = effective.emergency !== 'none' ? 'alert' : 'warning';
    }
    updateEmergencyButton(train);
}

function dispatchVisible() {
    return canEdit && dispatchAvailable;
}

/**
 * The section is a disclosure, not a second dialog: opening it is an animation, and while it is closed its
 * controls are removed from the tab order and from the accessibility tree.
 */
function applyPanel(open, animate) {
    const nodes = el();
    if (!nodes || !nodes.dispatchPanel) {
        return;
    }
    const panel = nodes.dispatchPanel;
    clearTimeout(dispatchSettleTimer);
    if (animate) {
        panel.classList.remove('is-instant');
    } else {
        panel.classList.add('is-instant');
    }
    panel.dataset.open = open ? 'true' : 'false';
    panel.dataset.settled = open && !animate ? 'true' : 'false';
    panel.inert = !open;
    panel.setAttribute('aria-hidden', open ? 'false' : 'true');
    if (nodes.dispatchToggle) {
        nodes.dispatchToggle.setAttribute('aria-expanded', open ? 'true' : 'false');
    }
    if (nodes.emergency) {
        nodes.emergency.tabIndex = open ? 0 : -1;
    }
    if (open && animate) {
        // Release the clip once the height has finished so the hold control can shake at the card edge.
        dispatchSettleTimer = setTimeout(() => {
            if (panel.dataset.open === 'true') {
                panel.dataset.settled = 'true';
            }
        }, 320);
    }
    measureToast();
    applyShift();
}

function syncDispatchVisibility() {
    const nodes = el();
    if (!nodes || !nodes.dispatchToggle) {
        return;
    }
    const visible = dispatchVisible();
    if (dispatchVisibleState === visible) {
        return;
    }
    dispatchVisibleState = visible;
    nodes.dispatchToggle.hidden = !visible;
    if (nodes.emergency) {
        nodes.emergency.hidden = !visible;
    }
    toastSize = null;
    applyPanel(visible && dispatchOpen, false);
}

function updateEmergencyButton(train) {
    const nodes = el();
    if (!nodes || !nodes.emergency) {
        return;
    }
    syncDispatchVisibility();
    const visible = dispatchVisible();
    if (nodes.emergency.hidden !== !visible) {
        nodes.emergency.hidden = !visible;
        toastSize = null;
    }
    if (!visible || !train) {
        return;
    }

    const effective = effectiveDispatch(train);
    const active = effective.emergency !== 'none';
    const eligible = Boolean(train.onRoute) && !train.shunting;
    const isPending = Boolean(pending && pending.trainId === train.id);
    const phase = holdDown ? holdDown.phase() : 'idle';

    const disabled = isPending || !eligible || phase === 'done';
    if (disabled !== nodes.emergency.disabled) {
        // Disabling a focused button drops focus to the body. Remember it, so a keyboard operator keeps
        // their place in the card when the confirmation beat ends.
        if (disabled && document.activeElement === nodes.emergency) {
            restoreFocus = true;
        }
        const refocus = !disabled && restoreFocus;
        if (refocus) {
            restoreFocus = false;
        }
        nodes.emergency.disabled = disabled;
        if (refocus && document.activeElement === document.body) {
            nodes.emergency.focus();
        }
    }
    const mode = active ? 'resume' : 'stop';
    if (nodes.emergency.dataset.mode !== mode) {
        nodes.emergency.dataset.mode = mode;
    }
    nodes.emergency.setAttribute('aria-busy', isPending ? 'true' : 'false');

    const label = isPending || phase === 'pending'
        ? t('trainDispatchPending')
        : active ? t('trainResumeService') : t('trainEmergencyStop');
    if (phase !== 'done') {
        setText(nodes.emergencyLabel, label);
        setText(nodes.emergencyLabelTop, label);
    }

    const holdHint = f('trainDispatchHold', holdSeconds());
    if (nodes.dispatchHint) {
        setText(nodes.dispatchHint, holdHint);
    }

    const hint = !eligible ? t(train.shunting ? 'trainDispatchShunting' : 'trainDispatchOffRoute') : '';
    if (hint) {
        nodes.emergency.title = hint;
        nodes.emergency.setAttribute('aria-description', hint + ' ' + holdHint);
        nodes.emergency.setAttribute('aria-label', label + ' — ' + hint);
    } else {
        nodes.emergency.removeAttribute('title');
        nodes.emergency.setAttribute('aria-description', holdHint);
        nodes.emergency.setAttribute('aria-label', label);
    }
}

function handleHoldComplete() {
    if (!currentTrain || pending || !handlers.onDispatch) {
        if (holdDown) {
            holdDown.fail();
        }
        return;
    }
    const train = currentTrain;
    const effective = effectiveDispatch(train);
    const action = effective.emergency !== 'none' ? 'resume' : 'emergency_stop';
    const expectedRevision = Number(effective.revision) || 0;
    pending = { trainId: train.id, action };
    updateEmergencyButton(train);

    Promise.resolve(handlers.onDispatch(train.id, action, expectedRevision)).then(result => {
        if (!currentTrain || currentTrain.id !== train.id) {
            pending = null;
            if (holdDown) {
                holdDown.abort();
            }
            return;
        }
        pending = null;
        if (result && result.ok) {
            if (result.phase) {
                dispatchOverlay = {
                    trainId: train.id,
                    phase: result.phase,
                    hold: Boolean(result.hold),
                    revision: Number(result.revision) || 0,
                    expiresAt: Date.now() + 10000
                };
            }
            if (holdDown) {
                holdDown.succeed();
            }
            updateContents(currentTrain);
        } else {
            if (holdDown) {
                holdDown.fail();
            }
            updateEmergencyButton(currentTrain);
            notify(result && result.message ? result.message : t('trainDispatchErrorFailed'), 'error');
        }
    }).catch(() => {
        if (currentTrain && currentTrain.id === train.id) {
            pending = null;
            if (holdDown) {
                holdDown.fail();
            }
            updateEmergencyButton(currentTrain);
            notify(t('trainDispatchErrorFailed'), 'error');
        }
    });
}

export function notify(message, tone) {
    const nodes = el();
    if (!nodes || !nodes.banner || !message) {
        return;
    }
    nodes.banner.textContent = message;
    nodes.banner.dataset.tone = tone || 'info';
    nodes.banner.setAttribute('aria-live', tone === 'error' ? 'assertive' : 'polite');
    nodes.banner.hidden = false;
    nodes.banner.classList.add('is-visible');
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(() => {
        nodes.banner.classList.remove('is-visible');
        setTimeout(() => {
            if (!nodes.banner.classList.contains('is-visible')) {
                nodes.banner.hidden = true;
            }
        }, 220);
    }, 5000);
}

export function show(train, anchor) {
    const nodes = el();
    if (!nodes || !train) {
        return;
    }
    currentTrain = train;
    tracked = false;
    pending = null;
    dispatchOverlay = null;
    restoreFocus = false;
    lastStatusKey = statusKey(train);
    lastNextStopId = nextStopId(train);
    toastSize = null;
    lastLeft = null;
    lastTop = null;
    updateContents(train);
    nodes.toast.hidden = false;
    nodes.toast.classList.add('is-open');
    fitNext(nodes.next);
    position(anchor);
}

export function update(train) {
    if (!currentTrain || !train || train.id !== currentTrain.id) {
        return;
    }
    currentTrain = train;
    if (dispatchOverlay && dispatchOverlay.trainId === train.id) {
        const frameRevision = Number(train.dispatchRevision) || 0;
        if (Date.now() > dispatchOverlay.expiresAt || frameRevision >= dispatchOverlay.revision) {
            dispatchOverlay = null;
        }
    }
    const nodes = el();
    if (nodes && updateContents(train)) {
        fitNext(nodes.next);
    }
    const next = statusKey(train);
    if ((tracked || isDispatchStatusKey(next) || isDispatchStatusKey(lastStatusKey))
            && (next !== lastStatusKey || nextStopId(train) !== lastNextStopId)) {
        flash(train);
    }
    lastStatusKey = next;
    lastNextStopId = nextStopId(train);
}

export function setTracked(nextTracked) {
    tracked = Boolean(nextTracked);
    const nodes = el();
    if (nodes) {
        nodes.action.textContent = tracked ? t('trainStopTracking') : t('trainTrack');
        if (currentTrain) {
            nodes.toast.dataset.status = statusKey(currentTrain);
        }
    }
}

export function hide() {
    const nodes = el();
    currentTrain = null;
    tracked = false;
    pending = null;
    dispatchOverlay = null;
    restoreFocus = false;
    if (holdDown) {
        holdDown.abort();
    }
    if (!nodes) {
        return;
    }
    nodes.toast.classList.remove('is-open');
    nodes.toast.hidden = true;
    nodes.toast.style.removeProperty('--train-toast-shift');
    clearTimeout(bannerTimer);
    nodes.banner.hidden = true;
    nodes.banner.classList.remove('is-visible');
}

export function isOpen() {
    const nodes = el();
    return Boolean(nodes && !nodes.toast.hidden);
}

export function getTrainId() {
    return currentTrain ? currentTrain.id : null;
}

export function flash(train) {
    const nodes = el();
    if (!nodes || !train) {
        return;
    }
    const next = statusKey(train);
    const message = nextStopId(train) && nextStopId(train) !== lastNextStopId
        ? f('trainBannerNext', nextStopName(train))
        : f('trainBannerStatus', statusText(train), speedText(train));
    nodes.banner.textContent = message;
    nodes.banner.dataset.tone = 'status';
    nodes.banner.setAttribute('aria-live', 'polite');
    nodes.banner.hidden = false;
    nodes.banner.classList.add('is-visible');
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(() => {
        nodes.banner.classList.remove('is-visible');
        setTimeout(() => {
            if (!nodes.banner.classList.contains('is-visible')) {
                nodes.banner.hidden = true;
            }
        }, 220);
    }, 2400);
    lastStatusKey = next;
    lastNextStopId = nextStopId(train);
}

export function moveTo(anchor) {
    if (currentTrain && isOpen()) {
        position(anchor);
    }
}

function measureToast() {
    const nodes = el();
    if (!nodes) {
        return;
    }
    toastSize = null;
    if (nodes.toast.hidden) {
        return;
    }
    const panel = nodes.dispatchPanel;
    panelHeight = panel ? panel.getBoundingClientRect().height : 0;
    toastSize = { width: nodes.toast.offsetWidth || 300, height: nodes.toast.offsetHeight || 220 };
    panelBodyHeight = nodes.dispatchBody ? nodes.dispatchBody.offsetHeight : 0;
}

/**
 * Opening the section adds height below the anchor. When that would push the card past the bottom of the
 * window, the card glides up by exactly the overflow; the anchored top never changes, so tracking keeps
 * working. Sizes come from the cache, so this runs without a layout in the per-frame tracking path.
 */
function applyShift() {
    const nodes = el();
    if (!nodes) {
        return;
    }
    const toast = nodes.toast;
    const top = parseFloat(toast.style.top);
    let shift = 0;
    if (toast.classList.contains('is-open') && Number.isFinite(top) && toastSize) {
        const open = nodes.dispatchPanel && nodes.dispatchPanel.dataset.open === 'true';
        const collapsed = Math.max(0, toastSize.height - panelHeight);
        const overflow = top + collapsed + (open ? panelBodyHeight : 0) + 12 - window.innerHeight;
        shift = overflow > 0 ? -overflow : 0;
    }
    toast.style.setProperty('--train-toast-shift', shift.toFixed(1) + 'px');
}

function position(anchor) {
    const nodes = el();
    if (!nodes) {
        return;
    }
    const toast = nodes.toast;
    if (!anchor) {
        toast.style.left = '';
        toast.style.top = '';
        lastLeft = null;
        lastTop = null;
        applyShift();
        return;
    }
    const margin = 12;
    const minTop = 72;
    // Measure once per open: reading offsetWidth/offsetHeight on every tracked frame forces a layout.
    if (!toastSize) {
        measureToast();
        if (!toastSize) {
            toastSize = { width: 300, height: 220 };
        }
    }
    const width = toastSize.width;
    const height = toastSize.height;
    let left = anchor.clientX + 18;
    let top = anchor.clientY + 16;
    if (left + width > window.innerWidth - margin) {
        left = anchor.clientX - width - 18;
    }
    if (top + height > window.innerHeight - margin) {
        top = anchor.clientY - height - 16;
    }
    const nextLeft = Math.min(Math.max(margin, left), Math.max(margin, window.innerWidth - width - margin));
    const nextTop = Math.min(Math.max(minTop, top), Math.max(minTop, window.innerHeight - height - margin));
    if (nextLeft !== lastLeft) {
        toast.style.left = nextLeft + 'px';
        lastLeft = nextLeft;
    }
    if (nextTop !== lastTop) {
        toast.style.top = nextTop + 'px';
        lastTop = nextTop;
    }
    applyShift();
}
