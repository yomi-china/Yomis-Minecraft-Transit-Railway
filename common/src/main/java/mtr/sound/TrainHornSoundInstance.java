package mtr.sound;

import mtr.mappings.RegistryUtilities;
import mtr.mappings.TickableSoundInstanceMapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

public class TrainHornSoundInstance extends TickableSoundInstanceMapper {

	private static final long FADE_IN_MILLIS = 50;
	private static final long FADE_OUT_MILLIS = 500;

	private final float maxVolume;
	private final long startMillis;
	private final long endMillis;

	private long stopRequestedMillis = -1;
	private boolean started;
	private boolean finished;

	public TrainHornSoundInstance(ResourceLocation soundId, float volume, float pitch, float maxSeconds) {
		super(RegistryUtilities.createSoundEvent(soundId), SoundSource.BLOCKS);
		maxVolume = Mth.clamp(volume, 0.1F, 16F);
		this.pitch = Mth.clamp(pitch, 0.5F, 2F);
		looping = true;
		this.volume = 0;
		startMillis = System.currentTimeMillis();
		endMillis = startMillis + Math.max(200L, (long) (maxSeconds * 1000));
	}

	public void setPosition(double x, double y, double z) {
		this.x = x;
		this.y = y;
		this.z = z;

		if (!started && !finished) {
			started = true;
			final SoundManager soundManager = Minecraft.getInstance().getSoundManager();
			if (soundManager != null) {
				soundManager.play(this);
			}
		}
	}

	public void requestStop() {
		if (stopRequestedMillis < 0) {
			stopRequestedMillis = System.currentTimeMillis();
		}
	}

	public boolean isFinished() {
		return finished;
	}

	@Override
	public void tick() {
		final long now = System.currentTimeMillis();
		final long stopAt = stopRequestedMillis >= 0 ? Math.min(stopRequestedMillis + FADE_OUT_MILLIS, endMillis) : endMillis;

		if (now >= stopAt) {
			finished = true;
			stop();
			return;
		}

		final float fadeIn = Mth.clamp((now - startMillis) / (float) FADE_IN_MILLIS, 0, 1);
		final float fadeOut = Mth.clamp((stopAt - now) / (float) FADE_OUT_MILLIS, 0, 1);
		volume = maxVolume * fadeIn * fadeOut * fadeOut;
	}

	@Override
	public boolean canStartSilent() {
		return true;
	}

	@Override
	public boolean canPlaySound() {
		return true;
	}
}
