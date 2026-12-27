package mtr.render;

public final class ShuntAnimation {

	public enum Easing {
		LINEAR,
		IN_CUBIC,
		OUT_CUBIC,
		IN_OUT_CUBIC,
		OUT_QUINT,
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

	public void snap(float newValue) {
		from = newValue;
		to = newValue;
		value = newValue;
	}

	public static float clamp01(float value) {
		return value < 0 ? 0 : value > 1 ? 1 : value;
	}
}
