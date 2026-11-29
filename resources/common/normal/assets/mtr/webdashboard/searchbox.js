/**
 * The sidebar search as a quiet command button.
 *
 * At rest it is a compact pill that carries its own shortcut. Clicking it — or pressing Ctrl/Cmd+K — stretches
 * it into the field; Esc, a click away, or leaving it empty folds it back. The keys light up while they are
 * held. Ported from DesignBookmark's CommandButton (MIT) to plain DOM and the dashboard's tokens: there is no
 * spring library and no per-frame work, the width transition is the spring, the swap is a blur cross-fade, and
 * the press is a scale.
 *
 * @returns {{open: Function, close: Function, isOpen: Function, destroy: Function}}
 */
export function createSearchBox(options) {
	const wrap = options.wrap;
	const root = options.root;
	const trigger = options.trigger;
	const field = options.field;
	const input = options.input;
	const modifierKey = options.modifier;
	const keyCap = options.key;

	if (!wrap || !root || !trigger || !field || !input) {
		return { open() {}, close() {}, isOpen: () => false, destroy() {} };
	}

	const SHORTCUT = 'k';
	const mac = /mac|iphone|ipad|ipod/i.test(
		(navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || ''
	);
	if (modifierKey) {
		modifierKey.textContent = mac ? '⌘' : 'Ctrl';
	}
	if (keyCap) {
		keyCap.textContent = SHORTCUT.toUpperCase();
	}

	let open = false;
	let closedWidth = 150;
	let openWidth = 260;
	let blurTimer = 0;
	let resizeObserver = null;

	const reduced = () => typeof window.matchMedia === 'function'
		&& window.matchMedia('(prefers-reduced-motion: reduce)').matches;

	function measure() {
		const stage = wrap.parentElement;
		openWidth = stage ? Math.max(120, stage.clientWidth - 32) : openWidth;
		// The trigger is sized by its own content, so its width is the closed pill's width.
		const width = trigger.getBoundingClientRect().width;
		if (width > 0) {
			closedWidth = Math.ceil(width);
		}
		wrap.style.width = (open ? openWidth : closedWidth) + 'px';
	}

	function setOpen(next, focus) {
		if (open === next) {
			if (next && focus) {
				input.focus({ preventScroll: true });
			}
			return;
		}
		open = next;
		root.dataset.open = String(open);
		trigger.setAttribute('aria-expanded', String(open));
		trigger.inert = open;
		field.inert = !open;
		field.setAttribute('aria-hidden', String(!open));
		const applied = open ? openWidth : closedWidth;
		wrap.style.width = applied + 'px';
		if (open && focus) {
			requestAnimationFrame(() => input.focus({ preventScroll: true }));
		}
	}

	function openBox() {
		measure();
		setOpen(true, true);
	}

	function closeBox(opts) {
		const settings = opts || {};
		if (!open) {
			return;
		}
		if (settings.clear !== false && input.value) {
			input.value = '';
			input.dispatchEvent(new Event('input', { bubbles: true }));
		}
		setOpen(false, false);
		if (settings.returnFocus) {
			trigger.focus({ preventScroll: true });
		}
	}

	function toggleKey(element, on) {
		if (!element) {
			return;
		}
		if (on) {
			element.dataset.on = 'true';
		} else {
			delete element.dataset.on;
		}
	}

	function resetHeld() {
		toggleKey(modifierKey, false);
		toggleKey(keyCap, false);
		delete root.dataset.pressed;
	}

	function isTypingTarget(target) {
		return target instanceof HTMLElement
			&& (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName));
	}

	function onDocumentKeyDown(event) {
		if (event.key === 'Control' || event.key === 'Meta') {
			toggleKey(modifierKey, true);
		}
		if (event.key.toLowerCase() === SHORTCUT) {
			toggleKey(keyCap, true);
		}
		const modifier = mac ? event.metaKey : event.ctrlKey;
		if (event.key.toLowerCase() !== SHORTCUT || event.altKey || event.repeat || !modifier) {
			return;
		}
		if (!open && isTypingTarget(event.target)) {
			return;
		}
		event.preventDefault();
		openBox();
	}

	function onDocumentKeyUp(event) {
		if (event.key === 'Control' || event.key === 'Meta') {
			toggleKey(modifierKey, false);
		}
		if (event.key.toLowerCase() === SHORTCUT) {
			toggleKey(keyCap, false);
		}
	}

	function onDocumentPointerDown(event) {
		if (!open || root.contains(event.target)) {
			return;
		}
		// A click away leaves a useful filter running; only an empty box folds back.
		if (!input.value) {
			closeBox({ clear: false });
		}
	}

	function onInputKeyDown(event) {
		if (event.key !== 'Escape') {
			return;
		}
		event.preventDefault();
		event.stopPropagation();
		closeBox({ clear: true, returnFocus: true });
	}

	function onInputBlur() {
		window.clearTimeout(blurTimer);
		blurTimer = window.setTimeout(() => {
			if (open && !input.value && !root.contains(document.activeElement)) {
				closeBox({ clear: false });
			}
		}, 0);
	}

	function press(on) {
		if (reduced()) {
			return;
		}
		if (on) {
			root.dataset.pressed = 'true';
		} else {
			delete root.dataset.pressed;
		}
	}

	trigger.addEventListener('click', openBox);
	trigger.addEventListener('pointerdown', () => press(true));
	trigger.addEventListener('pointerup', () => press(false));
	trigger.addEventListener('pointerleave', () => press(false));
	trigger.addEventListener('pointercancel', () => press(false));
	input.addEventListener('keydown', onInputKeyDown);
	input.addEventListener('blur', onInputBlur);
	document.addEventListener('keydown', onDocumentKeyDown);
	document.addEventListener('keyup', onDocumentKeyUp);
	document.addEventListener('pointerdown', onDocumentPointerDown);
	window.addEventListener('blur', resetHeld);

	if (typeof ResizeObserver === 'function' && wrap.parentElement) {
		resizeObserver = new ResizeObserver(() => measure());
		resizeObserver.observe(wrap.parentElement);
	} else {
		window.addEventListener('resize', measure);
	}

	measure();
	root.dataset.ready = 'true';

	return {
		open: openBox,
		close() {
			closeBox({ clear: true });
		},
		isOpen() {
			return open;
		},
		destroy() {
			window.clearTimeout(blurTimer);
			if (resizeObserver) {
				resizeObserver.disconnect();
			}
			window.removeEventListener('blur', resetHeld);
			window.removeEventListener('resize', measure);
			document.removeEventListener('keydown', onDocumentKeyDown);
			document.removeEventListener('keyup', onDocumentKeyUp);
			document.removeEventListener('pointerdown', onDocumentPointerDown);
		}
	};
}
