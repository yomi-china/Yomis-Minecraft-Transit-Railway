// Controller for the visitor welcome layer: picks the slogan once per page load, swaps the copy
// for the four non-dashboard views, and owns the small help bubble. The Canvas renderer lives in
// welcome-bg.js so this file stays about text and interaction.

import { t } from './i18n.js?v=115';
import { mount } from './welcome-bg.js?v=115';

export const SLOGAN_KEYS = [
	'welcomeSlogan1',
	'welcomeSlogan2',
	'welcomeSlogan3',
	'welcomeSlogan4',
	'welcomeSlogan5',
	'welcomeSlogan6'
];

const VIEW_STATE = {
	checking: { state: 'checking', labelKey: 'statusLoading' },
	readonly: { state: 'readonly', labelKey: 'statusReadOnly' },
	offline: { state: 'offline', labelKey: 'statusOfflineShort' },
	expired: { state: 'expired', labelKey: 'statusExpiredShort' },
	home: { state: 'ready', labelKey: 'statusReady' }
};

const el = {
	canvas: null,
	sheet: null,
	title: null,
	titleText: null,
	subtitle: null,
	helpWrap: null,
	helpButton: null,
	enterButton: null,
	bubble: null,
	bubbleClose: null,
	state: null,
	stateLabel: null,
	diagWrap: null,
	diag: null,
	diagCode: null,
	diagPanel: null,
	retry: null
};

let background = null;
let initialized = false;
let bubbleOpen = false;
let sloganKey = null;
let currentDiagnostic = null;
let diagOpen = false;

/**
 * @param {() => number} [random]
 * @returns {string} one of SLOGAN_KEYS
 */
export function pickSlogan(random = Math.random) {
	const value = Number(random());
	const index = Math.min(
		SLOGAN_KEYS.length - 1,
		Math.max(0, Math.floor((Number.isFinite(value) ? value : 0) * SLOGAN_KEYS.length))
	);
	return SLOGAN_KEYS[index];
}

function setBubble(open) {
	if (!el.bubble || !el.helpButton) {
		return;
	}
	bubbleOpen = Boolean(open);
	el.bubble.dataset.open = bubbleOpen ? 'true' : 'false';
	el.bubble.setAttribute('aria-hidden', bubbleOpen ? 'false' : 'true');
	el.helpButton.setAttribute('aria-expanded', bubbleOpen ? 'true' : 'false');
	if (el.sheet) {
		el.sheet.classList.toggle('is-help-open', bubbleOpen);
	}
}

function closeBubble() {
	setBubble(false);
}

function bindHelp() {
	if (!el.helpButton || !el.bubble) {
		return;
	}

	el.helpButton.addEventListener('click', () => setBubble(!bubbleOpen));

	if (el.bubbleClose) {
		el.bubbleClose.addEventListener('click', () => {
			closeBubble();
			el.helpButton.focus();
		});
	}

	document.addEventListener('pointerdown', event => {
		if (!bubbleOpen) {
			return;
		}
		const target = event.target;
		if (el.helpWrap && target && typeof el.helpWrap.contains === 'function' && el.helpWrap.contains(target)) {
			return;
		}
		closeBubble();
	}, true);

	document.addEventListener('keydown', event => {
		if (event.key === 'Escape' && bubbleOpen) {
			closeBubble();
			el.helpButton.focus();
		}
	});
}

/**
 * Resolves the welcome markup and starts the backdrop. Safe to call twice.
 */
export function init() {
	if (initialized) {
		return;
	}
	initialized = true;

	el.canvas = document.getElementById('welcome-canvas');
	el.sheet = document.getElementById('welcome-sheet');
	el.title = document.getElementById('welcome-title');
	el.titleText = document.getElementById('welcome-title-text');
	el.subtitle = document.getElementById('welcome-subtitle');
	el.helpWrap = document.getElementById('welcome-help-wrap');
	el.helpButton = document.getElementById('welcome-help');
	el.enterButton = document.getElementById('welcome-enter');
	el.bubble = document.getElementById('welcome-help-bubble');
	el.bubbleClose = document.getElementById('welcome-help-close');
	el.state = document.getElementById('welcome-state');
	el.stateLabel = document.getElementById('welcome-state-label');
	el.diagWrap = document.getElementById('welcome-diag-wrap');
	el.diag = document.getElementById('welcome-diag');
	el.diagCode = document.getElementById('welcome-diag-code');
	el.diagPanel = document.getElementById('welcome-diag-panel');
	el.retry = document.getElementById('welcome-retry');

	sloganKey = pickSlogan();
	background = mount(el.canvas);
	bindHelp();
	bindDiagnostics();
	bindRetry();
	setView('checking');
}

function setTitleText(value) {
	if (el.titleText) {
		el.titleText.textContent = value;
	} else if (el.title) {
		el.title.textContent = value;
	}
}

/**
 * @param {'checking'|'readonly'|'offline'|'expired'|'dashboard'} view
 */
export function setView(view) {
	if (!initialized) {
		return;
	}

	closeBubble();

	const info = VIEW_STATE[view];
	if (info) {
		if (el.state) {
			el.state.dataset.state = info.state;
		}
		if (el.stateLabel) {
			el.stateLabel.textContent = t(info.labelKey);
		}
	}

	if (el.title) {
		if (view === 'readonly' || view === 'home') {
			setTitleText(t(sloganKey));
		} else if (view === 'offline') {
			setTitleText(t('offlineHeadline'));
		} else if (view === 'expired') {
			setTitleText(t('expiredHeadline'));
		} else if (view === 'checking') {
			setTitleText('');
		}
	}

	if (el.subtitle) {
		if (view === 'readonly') {
			el.subtitle.textContent = t('welcomeSubtitle');
		} else if (view === 'home') {
			el.subtitle.textContent = t('homeSubtitle');
		} else if (view === 'offline') {
			el.subtitle.textContent = t('offlineBody');
		} else if (view === 'expired') {
			el.subtitle.textContent = t('expiredBody');
		} else if (view === 'checking') {
			el.subtitle.textContent = '';
		}
	}

	if (el.helpWrap) {
		el.helpWrap.hidden = view !== 'readonly';
	}

	if (el.enterButton) {
		el.enterButton.hidden = view !== 'home';
	}

	if (el.retry) {
		el.retry.hidden = view !== 'offline' && view !== 'expired';
	}

	// The code belongs to the two failure views only; coming back to a normal view drops it.
	if (view !== 'offline' && view !== 'expired') {
		currentDiagnostic = null;
	}
	renderDiagnostic();

	if (background) {
		background.setActive(view !== 'dashboard');
	}
}

function setDiagOpen(open) {
	diagOpen = Boolean(open) && currentDiagnostic != null;
	if (!el.diag || !el.diagPanel) {
		return;
	}
	el.diag.setAttribute('aria-expanded', diagOpen ? 'true' : 'false');
	el.diagPanel.hidden = !diagOpen;
}

function diagLabelKey(name) {
	return 'diag' + name.charAt(0).toUpperCase() + name.slice(1);
}

function renderDiagnostic() {
	const visible = currentDiagnostic != null;
	if (el.diagWrap) {
		el.diagWrap.hidden = !visible;
	}
	if (!visible || !el.diag) {
		setDiagOpen(false);
		return;
	}
	if (el.diagCode) {
		el.diagCode.textContent = String(currentDiagnostic.code);
	}
	if (el.diagPanel) {
		const nodes = [];
		for (const [label, value] of currentDiagnostic.facts) {
			const dt = document.createElement('dt');
			dt.textContent = t(diagLabelKey(label));
			const dd = document.createElement('dd');
			dd.textContent = value;
			nodes.push(dt, dd);
		}
		el.diagPanel.replaceChildren(...nodes);
	}
}

/**
 * Shows one numeric code under the headline and keeps the technical rows for the expanded panel.
 * Nothing else is rendered: no caption, no "click for details" hint.
 *
 * @param {{code: number, stage: string, facts: Array<[string, string]>}|null} diagnostic
 */
export function setDiagnostic(diagnostic) {
	currentDiagnostic = diagnostic || null;
	window.mtrDashboardLastError = currentDiagnostic;
	renderDiagnostic();
	setDiagOpen(false);
}

function bindDiagnostics() {
	if (!el.diag || !el.diagPanel) {
		return;
	}
	el.diag.addEventListener('click', () => setDiagOpen(!diagOpen));
	document.addEventListener('pointerdown', event => {
		if (!diagOpen) {
			return;
		}
		const target = event.target;
		if (el.diagWrap && target && typeof el.diagWrap.contains === 'function' && el.diagWrap.contains(target)) {
			return;
		}
		setDiagOpen(false);
	}, true);
	document.addEventListener('keydown', event => {
		if (event.key === 'Escape' && diagOpen) {
			setDiagOpen(false);
			el.diag.focus();
		}
	});
}

function bindRetry() {
	if (!el.retry) {
		return;
	}
	el.retry.addEventListener('click', () => window.location.reload());
}
