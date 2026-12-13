package mtr.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import mtr.MTR;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class YmtrCustomResources implements ICustomResources {

	public static final float MIN_HORN_SECONDS = 0.5F;
	public static final float MAX_HORN_SECONDS = 60F;
	public static final float DEFAULT_HORN_SECONDS = 10F;

	private static final Map<String, Horn> HORNS = new HashMap<>();

	public static void reload(ResourceManager manager) {
		HORNS.clear();

		CustomResources.readResource(manager, MTR.MOD_ID + ":" + YMTR_CUSTOM_RESOURCES_ID + ".json", jsonConfig -> {
			try {
				jsonConfig.get(CUSTOM_TRAINS_KEY).getAsJsonObject().entrySet().forEach(entry -> {
					try {
						final JsonObject jsonObject = entry.getValue().getAsJsonObject();
						final String hornSound = getString(jsonObject, CUSTOM_TRAINS_HORN_SOUND, "");
						if (StringUtils.isBlank(hornSound)) {
							return;
						}

						final ResourceLocation soundId = resolveSoundId(hornSound);
						if (soundId == null) {
							return;
						}

						final float maxSeconds = Math.max(MIN_HORN_SECONDS, Math.min(MAX_HORN_SECONDS, getFloat(jsonObject, CUSTOM_TRAINS_HORN_TIME, DEFAULT_HORN_SECONDS)));
						final float volume = Math.max(0.1F, Math.min(16F, getFloat(jsonObject, CUSTOM_TRAINS_HORN_VOLUME, 4F)));
						final float pitch = Math.max(0.5F, Math.min(2F, getFloat(jsonObject, CUSTOM_TRAINS_HORN_PITCH, 1F)));

						HORNS.put(keyOf(entry.getKey()), new Horn(soundId, maxSeconds, volume, pitch));
					} catch (Exception e) {
						e.printStackTrace();
					}
				});
			} catch (Exception ignored) {
			}
		});
	}

	public static Horn getHorn(String trainId) {
		if (trainId == null) {
			return null;
		}

		final String key = keyOf(trainId);
		final Horn exactHorn = HORNS.get(key);
		if (exactHorn != null) {
			return exactHorn;
		}

		String bestKey = null;
		for (final String candidate : HORNS.keySet()) {
			if (key.startsWith(candidate) && (bestKey == null || candidate.length() > bestKey.length())) {
				bestKey = candidate;
			}
		}
		return bestKey == null ? null : HORNS.get(bestKey);
	}

	private static String keyOf(String key) {
		String normalized = key.toLowerCase(Locale.ENGLISH);
		if (normalized.startsWith(CUSTOM_TRAIN_ID_PREFIX)) {
			normalized = normalized.substring(CUSTOM_TRAIN_ID_PREFIX.length());
		}
		return normalized;
	}

	private static ResourceLocation resolveSoundId(String string) {
		String soundId = string.trim().toLowerCase(Locale.ENGLISH);
		if (soundId.endsWith(".ogg") || soundId.endsWith(".wav") || soundId.endsWith(".mp3")) {
			soundId = soundId.substring(0, soundId.lastIndexOf('.'));
		}

		try {
			return new ResourceLocation(soundId.contains(":") ? soundId : MTR.MOD_ID + ":" + soundId);
		} catch (Exception e) {
			return null;
		}
	}

	private static String getString(JsonObject jsonObject, String key, String defaultValue) {
		final JsonElement jsonElement = jsonObject.get(key);
		return jsonElement == null ? defaultValue : jsonElement.getAsString();
	}

	private static float getFloat(JsonObject jsonObject, String key, float defaultValue) {
		final JsonElement jsonElement = jsonObject.get(key);
		if (jsonElement == null) {
			return defaultValue;
		}
		try {
			return jsonElement.getAsFloat();
		} catch (Exception e) {
			return defaultValue;
		}
	}

	public static class Horn {

		public final ResourceLocation soundId;
		public final float maxSeconds;
		public final float volume;
		public final float pitch;

		public Horn(ResourceLocation soundId, float maxSeconds, float volume, float pitch) {
			this.soundId = soundId;
			this.maxSeconds = maxSeconds;
			this.volume = volume;
			this.pitch = pitch;
		}
	}
}
