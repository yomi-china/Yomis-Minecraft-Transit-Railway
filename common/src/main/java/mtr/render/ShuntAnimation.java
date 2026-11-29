package mtr.render;

/**
 * A single value that eases towards a target over wall clock time.
 *
 * <p>Every HUD animation in this package is driven from {@link System#nanoTime()} rather than game ticks: a tick is
 * 50 ms, so anything eased per tick can only ever move in 20 visible steps per second no matter how fast the game
 * renders, and the whole overlay looks like it is stuttering. Sampling the same curve once per frame keeps the
 * motion smooth at any frame rate and still finishes in the same real duration when the game runs slowly.
 *
 * <p>Duration and easing are passed per transition instead of being fixed at construction, because the same value
 * travels different paths in each direction (a bar that unrolls with a decelerating curve should snap shut with an
 * accelerating one).
 */
public final class ShuntAnimation {

	public enum Easing {
		/** Constant speed. Reserved for progress-style motion; everything else here is deliberately non-linear. */
		LINEAR,
		/** Slow start, fast finish. Reads as "being pulled away", used for closing motions. */
		IN_CUBIC,
		/** Fast start, slow finish. Reads as "settling", used for most opening motions. */
		OUT_CUBIC,
		/** Symmetric: slow, fast, slow. Reads as one motion replacing another. */
		IN_OUT_CUBIC,
		/** Very fast start with a long tail. Used for the scroll unrolling so it looks flung open. */
		OUT_QUINT,
		/** Overshoots the target and springs back. Used for selection feedback. */
		OUT_BACK;

		float apply(float t) {
			switch (this) {
				case IN_CUBIC:
					return t * t * t;
				case OUT_CUBIC: {
					final float u = 1 - t;
					return 1 - u * u * u;
				}
				case IN_OUT_CUBIC:
					return t < 0.5F ? 4 * t * t * t : 1 - 4 * (1 - t) * (1 - t) * (1 - t);
				case OUT_QUINT: {
					final float u = 1 - t;
					return 1 - u * u * u * u * u;
				}
				case OUT_BACK: {
					final float s = 1.70158F;
					final float u = t - 1;
					return 1 + (s + 1) * u * u * u + s * u * u;
				}
				default:
					return t;
			}
		}
	}

	private float from;
	private float to;
	private float value;
	private float duration = 0.3F;
	private Easing easing = Easing.OUT_CUBIC;
	private long startNanos;

	public void setTarget(float target, long nowNanos, float newDuration, Easing newEasing) {
		if (target == to) {
			return;
		}
		from = value;
		to = target;
		duration = newDuration;
		easing = newEasing;
		startNanos = nowNanos;
	}

	public float update(long nowNanos) {
		final float delta = to - from;
		if (delta == 0) {
			value = to;
			return value;
		}

		final float span = duration * 1.0E9F;
		final float t = span <= 0 ? 1 : clamp01((nowNanos - startNanos) / span);
		value = t >= 1 ? to : from + delta * easing.apply(t);
		return value;
	}

	public float get() {
		return value;
	}

	/** Jumps straight to a value without animating, for the first frame a value is ever needed. */
	public void snap(float newValue) {
		from = newValue;
		to = newValue;
		value = newValue;
	}

	public static float clamp01(float value) {
		return value < 0 ? 0 : value > 1 ? 1 : value;
	}
}
