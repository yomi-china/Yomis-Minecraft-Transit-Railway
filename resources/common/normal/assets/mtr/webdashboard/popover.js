import { buildPayload, createForm, getDescriptor } from './editor.js?v=111';
import { describeFailure, mountFields } from './formview.js?v=111';
import { mount as mountChildren } from './children.js?v=111';
import { placePopover } from './focus.js?v=111';
import { t } from './i18n.js?v=111';

const BODY_PADDING = 20;
const ARROW_SIZE = 20;
const LAYOUT_FOLLOW_MS = 380;

const el = {
	card: null,
	title: null,
	body: null,
	fields: null,
	children: null,
	status: null,
	save: null,
	cancel: null,
	confirm: null,
	confirmText: null,
	confirmDiscard: null,
	confirmKeep: null,
	confirmSave: null
};

let session = null;
let formView = null;
let childrenView = null;
let stopsView = null;
let saving = false;
let layoutFrame = 0;
let layoutUntil = 0;
/** @type {{then: Function|null, save: Function|null}|null} pending close while the discard bar is on screen */
let confirmState = null;

export function open(options) {
	close({ silent: true, force: true });

	const form = createForm(options.kind, options.object, options.context);
	if (form.fields.length === 0) {
		return;
	}

	session = {
		form,
		anchor: options.anchor,
		container: options.container,
		meta: options.meta || null,
		childKind: options.childKind || null,
		childObjects: Array.isArray(options.childObjects) ? options.childObjects : [],
		onSubmit: options.onSubmit,
		onSubmitChild: options.onSubmitChild,
		onSave: options.onSave,
		onRedrawArea: options.onRedrawArea,
		onClose: options.onClose,
		onChildFocus: options.onChildFocus,
		onLayoutChange: options.onLayoutChange,
		canEdit: options.canEdit !== false,
		onPickModeChange: options.onPickModeChange,
		onStopFocus: options.onStopFocus,
		onStopFlash: options.onStopFlash,
		onStopsChange: options.onStopsChange,
		// Where the keyboard was before the card took focus; closing puts it back.
		returnFocus: document.activeElement && document.activeElement !== document.body
			? document.activeElement
			: null
	};

	build();
	render();
	position();
	followLayout(LAYOUT_FOLLOW_MS);
	focusFirstField();
}

/** @returns {boolean} whether the card is open. */
export function isOpen() {
	return session != null;
}

/**
 * @returns {boolean} whether closing the card would drop edits. Child rows count: their drafts live in the
 *          same card and leave with it.
 */
export function isDirty() {
	if (session == null) {
		return false;
	}
	const { fields } = buildPayload(session.form);
	return Object.keys(fields).length > 0 || Boolean(childrenView && childrenView.isDirty());
}

/** @returns {boolean} whether the discard confirmation is on screen. */
export function isConfirming() {
	return confirmState != null;
}

/**
 * Runs `action` once the card may be left. When there are unsaved edits the discard bar appears first, so no
 * close path (tab, filter, another row, the map, Esc, redraw, home) can drop a draft silently.
 */
export function guard(action, options) {
	const opts = options || {};
	const dirty = opts.dirty != null ? opts.dirty : isDirty();
	if (!dirty) {
		action();
		return;
	}
	showConfirm({ then: action, save: opts.save || null });
}

/** Dismisses the confirmation and keeps the edits. */
export function cancelConfirm() {
	if (confirmState == null) {
		return;
	}
	confirmState = null;
	hideConfirm();
	if (el.confirmKeep && el.confirmKeep.isConnected) {
		el.confirmKeep.blur();
	}
}

/**
 * Closes the card. A card with unsaved edits shows the inline confirmation instead and returns false; pass
 * `then` to continue the caller's work after either path, and `force` only when the object itself is gone.
 */
export function close(options) {
	const opts = options || {};
	if (session == null) {
		if (opts.then) {
			opts.then();
		}
		return true;
	}
	if (!opts.force && isDirty()) {
		showConfirm({ then: opts.then || null });
		return false;
	}

	stopFollowingLayout();
	if (stopsView) {
		// Leaving a pick mode armed across a closed card would leave the map adding stops to nothing.
		if (stopsView.isPicking()) {
			stopsView.setPicking(false);
		}
		stopsView.destroy();
		stopsView = null;
	}
	if (childrenView) {
		childrenView.destroy();
		childrenView = null;
	}
	if (formView) {
		formView.destroy();
		formView = null;
	}
	if (el.card && el.card.parentNode) {
		el.card.parentNode.removeChild(el.card);
	}
	const onClose = session.onClose;
	const returnFocus = session.returnFocus;
	session = null;
	saving = false;
	confirmState = null;
	if (returnFocus && returnFocus.isConnected && typeof returnFocus.focus === 'function') {
		returnFocus.focus({ preventScroll: true });
	}
	if (onClose && !opts.silent) {
		onClose();
	}
	if (opts.then) {
		opts.then();
	}
	return true;
}

function build() {
	const card = document.createElement('div');
	card.className = 'edit-card';
	card.setAttribute('role', 'dialog');
	card.setAttribute('aria-modal', 'false');

	const glass = document.createElement('div');
	glass.className = 'edit-card__glass';
	glass.setAttribute('aria-hidden', 'true');
	const blur = document.createElement('div');
	blur.className = 'edit-card__blur';
	glass.appendChild(blur);
	card.appendChild(glass);

	const arrow = document.createElement('div');
	arrow.className = 'edit-card__arrow';
	card.appendChild(arrow);

	const header = document.createElement('div');
	header.className = 'edit-card__header';

	const title = document.createElement('h2');
	title.className = 'edit-card__title';
	header.appendChild(title);

	const closeButton = document.createElement('button');
	closeButton.type = 'button';
	closeButton.className = 'icon-button icon-button--small';
	closeButton.setAttribute('aria-label', t('editClose'));
	closeButton.title = t('editClose');
	closeButton.textContent = '\u00D7';
	closeButton.addEventListener('click', () => close());
	header.appendChild(closeButton);

	card.appendChild(header);

	const body = document.createElement('div');
	body.className = 'edit-card__body';
	card.appendChild(body);

	const fields = document.createElement('div');
	fields.className = 'edit-card__fields';
	body.appendChild(fields);

	const children = document.createElement('div');
	children.className = 'edit-card__children';
	children.hidden = true;
	body.appendChild(children);

	const status = document.createElement('p');
	status.className = 'edit-card__status';
	status.hidden = true;
	status.setAttribute('role', 'status');
	status.setAttribute('aria-live', 'polite');
	card.appendChild(status);

	/*
	 * The discard bar replaces a native confirm(): it sits inside the card, keeps the map visible, and never
	 * animates the card itself (see the backdrop-root note in index.css).
	 */
	const confirm = document.createElement('div');
	confirm.className = 'edit-card__confirm';
	confirm.hidden = true;

	const confirmText = document.createElement('p');
	confirmText.className = 'edit-card__confirm-text';
	confirmText.setAttribute('role', 'status');

	const confirmActions = document.createElement('div');
	confirmActions.className = 'edit-card__confirm-actions';

	const discard = document.createElement('button');
	discard.type = 'button';
	discard.className = 'button button--text button--small';
	discard.addEventListener('click', () => discardConfirm());

	const keep = document.createElement('button');
	keep.type = 'button';
	keep.className = 'button button--text button--small';
	keep.addEventListener('click', () => cancelConfirm());

	const saveAndClose = document.createElement('button');
	saveAndClose.type = 'button';
	saveAndClose.className = 'button button--filled button--small';
	saveAndClose.addEventListener('click', () => runConfirmSave());

	confirmActions.append(discard, keep, saveAndClose);
	confirm.append(confirmText, confirmActions);
	card.appendChild(confirm);

	const actions = document.createElement('div');
	actions.className = 'edit-card__actions';

	const cancel = document.createElement('button');
	cancel.type = 'button';
	cancel.className = 'button button--text';
	cancel.addEventListener('click', () => close());
	actions.appendChild(cancel);

	const save = document.createElement('button');
	save.type = 'button';
	save.className = 'button button--filled';
	save.addEventListener('click', () => submit());
	actions.appendChild(save);

	card.appendChild(actions);
	card.addEventListener('pointerdown', event => event.stopPropagation());
	card.addEventListener('wheel', event => event.stopPropagation());
	// Enter in any text field is the save action; the custom select handles its own Enter and stops here.
	card.addEventListener('keydown', event => {
		if (event.key !== 'Enter' || event.isComposing || event.defaultPrevented) {
			return;
		}
		const target = event.target;
		if (!target || target.tagName !== 'INPUT') {
			return;
		}
		event.preventDefault();
		if (!el.save.disabled) {
			submit();
		}
	});

	session.container.appendChild(card);

	el.card = card;
	el.arrow = arrow;
	el.title = title;
	el.body = body;
	el.fields = fields;
	el.children = children;
	el.status = status;
	el.save = save;
	el.cancel = cancel;
	el.confirm = confirm;
	el.confirmText = confirmText;
	el.confirmDiscard = discard;
	el.confirmKeep = keep;
	el.confirmSave = saveAndClose;
}

function render() {
	const form = session.form;
	const descriptor = getDescriptor(form.kind);
	el.title.textContent = t(descriptor ? descriptor.titleKey : 'editStationTitle');
	el.cancel.textContent = t('editCancel');
	el.save.textContent = t(descriptor && descriptor.saveKey ? descriptor.saveKey : 'editSave');
	el.confirmText.textContent = t('editUnsavedChanges');
	el.confirmDiscard.textContent = t('editDiscardChanges');
	el.confirmKeep.textContent = t('editKeepEditing');
	el.confirmSave.textContent = t('editSaveAndClose');

	formView = mountFields(el.fields, form, {
		onChange: updateSaveState,
		onRedrawArea: () => {
			if (session && session.onRedrawArea) {
				session.onRedrawArea();
			}
		},
		canEdit: session.canEdit,
		onLayoutChange: () => {
			followLayout(LAYOUT_FOLLOW_MS);
		},
		onPickModeChange: picking => {
			if (session && session.onPickModeChange) {
				session.onPickModeChange(picking);
			}
		},
		onStopFocus: id => {
			if (session && session.onStopFocus) {
				session.onStopFocus(id);
			}
		},
		onStopFlash: id => {
			if (session && session.onStopFlash) {
				session.onStopFlash(id);
			}
		},
		onStopsChange: list => {
			if (session && session.onStopsChange) {
				session.onStopsChange(list);
			}
		}
	});
	stopsView = formView.stops || null;

	if (session.childKind) {
		el.children.hidden = false;
		childrenView = mountChildren(el.children, {
			kind: session.childKind,
			objects: session.childObjects,
			meta: session.meta,
			onSubmit: (kind, id, fields) => session.onSubmitChild(kind, id, fields),
			onFocus: id => {
				if (session && session.onChildFocus) {
					session.onChildFocus(id);
				}
			},
			onLayoutChange: () => {
				if (session) {
					followLayout(LAYOUT_FOLLOW_MS);
				}
			},
			onGuard: (action, options) => {
				showConfirm({ then: action, save: options && options.save ? options.save : null });
			}
		});
	}

	updateSaveState();
}

/** Focus lands on the first field, so opening a card from the keyboard continues in the card. */
function focusFirstField() {
	const input = el.fields && el.fields.querySelector('.edit-field__input');
	if (input && typeof input.focus === 'function') {
		input.focus({ preventScroll: true });
	}
}

function updateSaveState() {
	if (!session) {
		return;
	}
	const { fields } = buildPayload(session.form);
	el.save.disabled = saving || Object.keys(fields).length === 0;
	if (confirmState && !isDirty()) {
		confirmState = null;
		hideConfirm();
	}
}

async function submit() {
	if (session == null || saving) {
		return false;
	}

	const { fields, errors } = buildPayload(session.form);
	// An open child row is part of the same unsaved work: save it before the card closes on top of it.
	const childDraft = Boolean(childrenView && childrenView.isDirty());
	if (formView) {
		formView.clearErrors();
	}
	if (errors.length > 0) {
		if (formView) {
			formView.showErrors(errors);
		}
		setStatus(t('editFixFields'), 'error');
		return false;
	}
	if (Object.keys(fields).length === 0 && !childDraft) {
		return false;
	}

	saving = true;
	el.save.disabled = true;
	el.save.textContent = t('editSaving');
	setStatus(t('editSaving'), 'info');

	try {
		if (childDraft) {
			const childSaved = await childrenView.saveOpen();
			if (!childSaved) {
				saving = false;
				el.save.textContent = t('editSave');
				setStatus('', null);
				updateSaveState();
				return false;
			}
		}
		if (Object.keys(fields).length > 0) {
			await session.onSubmit(session.form.kind, session.form.id, fields);
		}
	} catch (error) {
		saving = false;
		el.save.textContent = t('editSave');
		handleSaveFailure(error);
		updateSaveState();
		return false;
	}

	saving = false;
	const onSave = session.onSave;
	// Saving can itself be the answer to the discard bar: the pending action then runs after the close.
	const pending = confirmState;
	const saved = {
		kind: session.form.kind,
		id: session.form.id,
		fields,
		undo: undoFields(session.form)
	};
	close({ silent: true, force: true });
	if (onSave) {
		onSave(saved);
	}
	if (pending && pending.then) {
		pending.then();
	}
	return true;
}

/**
 * @returns {object} the PATCH body that restores the values the card opened with, built through the same
 *          codec as the forward edit so units and derived fields reverse correctly.
 */
function undoFields(form) {
	const values = { ...form.values };
	const initial = { ...form.initial };
	form.values = initial;
	form.initial = values;
	const { fields } = buildPayload(form);
	form.values = values;
	form.initial = initial;
	return fields;
}

function showConfirm(options) {
	const opts = options || {};
	if (!el.confirm) {
		return;
	}
	confirmState = { then: opts.then || null, save: opts.save || null };
	el.confirmText.textContent = t('editUnsavedChanges');
	el.confirmDiscard.textContent = t('editDiscardChanges');
	el.confirmKeep.textContent = t('editKeepEditing');
	el.confirmSave.textContent = opts.save ? t('editSaveChanges') : t('editSaveAndClose');
	el.confirm.hidden = false;
	if (el.confirmKeep) {
		el.confirmKeep.focus({ preventScroll: true });
	}
	followLayout(LAYOUT_FOLLOW_MS);
}

function hideConfirm() {
	if (el.confirm) {
		el.confirm.hidden = true;
	}
}

function discardConfirm() {
	const pending = confirmState;
	confirmState = null;
	hideConfirm();
	close({ force: true, then: pending ? pending.then : null });
}

/**
 * The discard bar's primary action. With a child-row `save` it saves the open row and then continues (the
 * card stays open); without one it submits the card, which closes it and runs the pending action.
 */
async function runConfirmSave() {
	if (confirmState == null) {
		return;
	}
	const pending = confirmState;
	if (pending.save) {
		const ok = await pending.save();
		if (!ok) {
			return;
		}
		confirmState = null;
		hideConfirm();
		followLayout(LAYOUT_FOLLOW_MS);
		if (pending.then) {
			pending.then();
		}
		return;
	}
	await submit();
}

function handleSaveFailure(error) {
	const failure = describeFailure(error);
	if (failure.field && formView) {
		formView.showErrors([{ key: failure.field, message: failure.message }]);
	}
	setStatus(failure.status, 'error');
	if (failure.log) {
		console.error('[MTR-WebDashboard] save failed', error);
	}
}

/**
 * Adds a stop to the open card's table. Used by the map: clicking a platform while the card's pick mode is
 * armed must append to the draft, not save immediately.
 *
 * @returns {boolean} whether the platform was accepted.
 */
export function addStop(platformId) {
	return stopsView ? stopsView.addStop(platformId) : false;
}

/** @returns {boolean} whether the card is waiting for a platform to be clicked on the map. */
export function isPicking() {
	return Boolean(stopsView && stopsView.isPicking());
}

/** Leaves pick mode without closing the card, for Esc. */
export function endPickMode() {
	if (stopsView) {
		stopsView.setPicking(false);
	}
}

/** Tells the open card that the clicked platform belongs to a different transport mode. */
export function warnPick() {
	if (stopsView) {
		stopsView.warnWrongMode();
	}
}

export function setStatus(text, level) {
	if (!el.status) {
		return;
	}
	if (!text) {
		el.status.hidden = true;
		el.status.textContent = '';
		return;
	}
	el.status.textContent = text;
	el.status.dataset.level = level || 'info';
	el.status.hidden = false;
}

function now() {
	return typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
}

/**
 * Re-places the card on every frame while a child row animates. The card is clipped by the map area, and its
 * height changes over ~260ms, so a single re-place at the end would let it hang off the bottom edge first.
 */
function followLayout(durationMs) {
	layoutUntil = Math.max(layoutUntil, now() + durationMs);
	if (typeof requestAnimationFrame !== 'function') {
		position();
		return;
	}
	if (layoutFrame) {
		return;
	}
	const tick = () => {
		layoutFrame = 0;
		if (!session) {
			return;
		}
		position();
		if (now() < layoutUntil) {
			layoutFrame = requestAnimationFrame(tick);
		}
	};
	layoutFrame = requestAnimationFrame(tick);
}

function stopFollowingLayout() {
	if (layoutFrame && typeof cancelAnimationFrame === 'function') {
		cancelAnimationFrame(layoutFrame);
	}
	layoutFrame = 0;
	layoutUntil = 0;
}

function position() {
	if (session == null || !el.card) {
		return;
	}
	const area = session.container.getBoundingClientRect();
	const card = el.card.getBoundingClientRect();

	const placement = placePopover(session.anchor, { width: card.width, height: card.height }, { width: area.width, height: area.height });

	el.card.style.left = placement.left + 'px';
	el.card.style.top = placement.top + 'px';
	if (placement.docked) {
		el.card.style.width = placement.width + 'px';
		el.card.style.maxHeight = Math.max(120, area.height - placement.top - 8) + 'px';
	}

	el.arrow.hidden = !placement.arrowVisible;
	el.arrow.dataset.side = placement.arrowSide;
	if (placement.arrowVisible) {
		el.arrow.style.top = (placement.arrowY - ARROW_SIZE / 2) + 'px';
		el.arrow.style.left = placement.arrowSide === 'left' ? (-ARROW_SIZE / 2 + 2) + 'px' : (card.width - ARROW_SIZE / 2 - 2) + 'px';
	}

	if (el.body) {
		el.body.style.paddingBottom = BODY_PADDING + 'px';
	}
}
