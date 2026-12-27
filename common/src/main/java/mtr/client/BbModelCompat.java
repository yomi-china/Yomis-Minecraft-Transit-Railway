package mtr.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class BbModelCompat {

	private static final String KEY_ELEMENTS = "elements";
	private static final String KEY_OUTLINER = "outliner";
	private static final String KEY_GROUPS = "groups";
	private static final String KEY_NAME = "name";
	private static final String KEY_UUID = "uuid";
	private static final String KEY_CHILDREN = "children";
	private static final String KEY_ORIGIN = "origin";
	private static final String KEY_ROTATION = "rotation";
	private static final String KEY_FROM = "from";
	private static final String KEY_TO = "to";
	private static final String KEY_RESOLUTION = "resolution";
	private static final String KEY_WIDTH = "width";
	private static final String KEY_HEIGHT = "height";
	private static final String KEY_SHADE = "shade";
	private static final String KEY_SHADING = "shading";

	private static final String KEY_PROPERTIES_PARTS = IResourcePackCreatorProperties.KEY_PROPERTIES_PARTS;
	private static final String KEY_PROPERTIES_NAME = IResourcePackCreatorProperties.KEY_PROPERTIES_NAME;
	private static final String KEY_PROPERTIES_POSITIONS = IResourcePackCreatorProperties.KEY_PROPERTIES_POSITIONS;

	private static final int MAX_DEPTH = 512;
	private static final int FALLBACK_RESOLUTION = 16;

	private BbModelCompat() {
	}

	public static JsonObject normalize(JsonObject model, JsonObject properties) {
		try {
			final JsonArray elements = array(model, KEY_ELEMENTS);
			final JsonArray outliner = array(model, KEY_OUTLINER);
			if (elements == null) {
				return model;
			}
			if (isLegacyShape(model, elements, outliner)) {
				return model;
			}
			return rebuild(model, elements, outliner, properties);
		} catch (Exception ignored) {
			return model;
		}
	}

	public static boolean isMirrored(JsonObject element) {
		if (element.has(KEY_SHADE) && element.get(KEY_SHADE).isJsonPrimitive()) {
			return !element.get(KEY_SHADE).getAsBoolean();
		}
		if (element.has(KEY_SHADING) && element.get(KEY_SHADING).isJsonPrimitive()) {
			return !element.get(KEY_SHADING).getAsBoolean();
		}
		return false;
	}

	public static JsonArray getModelPartList(JsonObject model) {
		final JsonArray outliner = array(normalize(model, null), KEY_OUTLINER);
		return outliner == null ? new JsonArray() : outliner;
	}

	private static boolean isLegacyShape(JsonObject model, JsonArray elements, JsonArray outliner) {
		if (!model.has(KEY_RESOLUTION) || !model.get(KEY_RESOLUTION).isJsonObject()) {
			return false;
		}
		if (outliner == null) {
			return false;
		}

		final Map<String, JsonElement> cubes = new HashMap<>();
		for (JsonElement element : elements) {
			if (!element.isJsonObject()) {
				return false;
			}
			final String uuid = string(element.getAsJsonObject(), KEY_UUID);
			if (uuid.isEmpty()) {
				return false;
			}
			cubes.put(uuid, element);
		}

		for (JsonElement root : outliner) {
			if (!isLegacyGroup(root, cubes, 0)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isLegacyGroup(JsonElement element, Map<String, JsonElement> cubes, int depth) {
		if (!element.isJsonObject() || depth > MAX_DEPTH) {
			return false;
		}
		final JsonObject group = element.getAsJsonObject();
		if (string(group, KEY_NAME).isEmpty()) {
			return false;
		}
		final JsonArray children = array(group, KEY_CHILDREN);
		if (children == null) {
			return false;
		}
		for (JsonElement child : children) {
			if (child.isJsonObject()) {
				if (!isLegacyGroup(child, cubes, depth + 1)) {
					return false;
				}
			} else if (isString(child)) {
				if (!cubes.containsKey(child.getAsString())) {
					return false;
				}
			} else {
				return false;
			}
		}
		return true;
	}

	private static JsonObject rebuild(JsonObject model, JsonArray elements, JsonArray outliner, JsonObject properties) {
		final State state = new State(elements);

		for (JsonElement element : elements) {
			if (!element.isJsonObject()) {
				continue;
			}
			final JsonObject cube = element.getAsJsonObject();
			String uuid = string(cube, KEY_UUID);
			if (uuid.isEmpty()) {
				uuid = nextUuid(state);
				cube.addProperty(KEY_UUID, uuid);
			}
			state.cubes.put(uuid, cube);
		}

		final JsonArray groups = array(model, KEY_GROUPS);
		if (groups != null) {
			for (JsonElement element : groups) {
				if (!element.isJsonObject()) {
					continue;
				}
				final String uuid = string(element.getAsJsonObject(), KEY_UUID);
				if (!uuid.isEmpty()) {
					state.groups.put(uuid, element);
				}
			}
		}

		if (outliner != null) {
			for (JsonElement root : outliner) {
				final String name = partName(state, root);
				if (!name.isEmpty()) {
					state.usedNames.add(name);
				}
			}
		}

		final JsonArray rebuiltOutliner = new JsonArray();
		if (outliner != null) {
			for (JsonElement root : outliner) {
				final JsonObject part = resolveRoot(root, state, 0);
				if (part != null) {
					rebuiltOutliner.add(part);
				}
			}
		}

		final JsonObject result = new JsonObject();
		for (Map.Entry<String, JsonElement> entry : model.entrySet()) {
			result.add(entry.getKey(), entry.getValue());
		}
		result.add(KEY_OUTLINER, rebuiltOutliner);

		if (!result.has(KEY_RESOLUTION) || !result.get(KEY_RESOLUTION).isJsonObject()) {
			final JsonObject resolution = new JsonObject();
			resolution.addProperty(KEY_WIDTH, FALLBACK_RESOLUTION);
			resolution.addProperty(KEY_HEIGHT, FALLBACK_RESOLUTION);
			result.add(KEY_RESOLUTION, resolution);
		}

		if (properties != null) {
			appendAutoParts(properties, state.autoPartNames);
		}

		return result;
	}

	private static String partName(State state, JsonElement element) {
		if (element == null || !element.isJsonObject()) {
			return "";
		}
		final JsonObject node = element.getAsJsonObject();
		final JsonObject definition = definitionOf(state, node);
		final String name = string(definition, KEY_NAME);
		return name.isEmpty() ? string(node, KEY_NAME) : name;
	}

	private static JsonObject definitionOf(State state, JsonObject node) {
		final String uuid = string(node, KEY_UUID);
		if (!uuid.isEmpty() && state.groups.containsKey(uuid)) {
			final JsonElement definition = state.groups.get(uuid);
			if (definition.isJsonObject()) {
				return definition.getAsJsonObject();
			}
		}
		return node;
	}

	private static JsonObject resolveRoot(JsonElement element, State state, int depth) {
		if (element == null || depth > MAX_DEPTH) {
			return null;
		}

		if (isString(element)) {
			final String uuid = element.getAsString();
			if (state.cubes.containsKey(uuid)) {
				return wrapCube(state, uuid, state.cubes.get(uuid).getAsJsonObject());
			}
			if (state.groups.containsKey(uuid)) {
				final JsonElement definition = state.groups.get(uuid);
				if (definition.isJsonObject()) {
					return resolveGroup(definition.getAsJsonObject(), state, depth + 1);
				}
			}
			return null;
		}

		if (!element.isJsonObject()) {
			return null;
		}

		final JsonObject object = element.getAsJsonObject();
		final String uuid = string(object, KEY_UUID);
		if (!uuid.isEmpty() && state.cubes.containsKey(uuid)) {
			return wrapCube(state, uuid, state.cubes.get(uuid).getAsJsonObject());
		}
		if (array(object, KEY_CHILDREN) != null) {
			return resolveGroup(object, state, depth);
		}
		if (object.has(KEY_FROM) && object.has(KEY_TO)) {
			return wrapCube(state, ensureCube(object, state), object);
		}
		if (!uuid.isEmpty() && state.groups.containsKey(uuid)) {
			final JsonElement definition = state.groups.get(uuid);
			if (definition.isJsonObject()) {
				return resolveGroup(definition.getAsJsonObject(), state, depth + 1);
			}
		}

		return null;
	}

	private static JsonObject resolveGroup(JsonObject source, State state, int depth) {
		final JsonObject definition = definitionOf(state, source);
		final JsonObject group = new JsonObject();
		String name = string(definition, KEY_NAME);
		if (name.isEmpty()) {
			name = string(source, KEY_NAME);
		}
		if (name.isEmpty()) {
			name = uniqueName(state, "group_" + state.usedNames.size());
		}
		group.addProperty(KEY_NAME, name);
		group.add(KEY_ORIGIN, definition.has(KEY_ORIGIN) ? definition.get(KEY_ORIGIN) : vector(0));
		group.add(KEY_ROTATION, definition.has(KEY_ROTATION) ? definition.get(KEY_ROTATION) : vector(0));
		final String sourceUuid = string(source, KEY_UUID);
		final String groupUuid = sourceUuid.isEmpty() ? string(definition, KEY_UUID) : sourceUuid;
		if (!groupUuid.isEmpty()) {
			group.addProperty(KEY_UUID, groupUuid);
		}

		JsonArray sourceChildren = array(source, KEY_CHILDREN);
		if (sourceChildren == null) {
			sourceChildren = array(definition, KEY_CHILDREN);
		}

		final JsonArray children = new JsonArray();
		if (sourceChildren != null && depth <= MAX_DEPTH) {
			for (JsonElement child : sourceChildren) {
				resolveChild(child, state, children, depth);
			}
		}
		group.add(KEY_CHILDREN, children);
		return group;
	}

	private static void resolveChild(JsonElement child, State state, JsonArray children, int depth) {
		if (isString(child)) {
			final String uuid = child.getAsString();
			if (state.cubes.containsKey(uuid)) {
				children.add(uuid);
			} else if (state.groups.containsKey(uuid)) {
				final JsonElement definition = state.groups.get(uuid);
				if (definition.isJsonObject()) {
					children.add(resolveGroup(definition.getAsJsonObject(), state, depth + 1));
				}
			}
			return;
		}
		if (!child.isJsonObject()) {
			return;
		}

		final JsonObject childObject = child.getAsJsonObject();
		final String uuid = string(childObject, KEY_UUID);
		if (!uuid.isEmpty() && state.cubes.containsKey(uuid)) {
			children.add(uuid);
		} else if (array(childObject, KEY_CHILDREN) != null) {
			children.add(resolveGroup(childObject, state, depth + 1));
		} else if (childObject.has(KEY_FROM) && childObject.has(KEY_TO)) {
			children.add(ensureCube(childObject, state));
		} else if (!uuid.isEmpty() && state.groups.containsKey(uuid)) {
			final JsonElement definition = state.groups.get(uuid);
			if (definition.isJsonObject()) {
				children.add(resolveGroup(definition.getAsJsonObject(), state, depth + 1));
			}
		}
	}

	private static JsonObject wrapCube(State state, String uuid, JsonObject cube) {
		String name = string(cube, KEY_NAME);
		if (name.isEmpty()) {
			name = "part_" + uuid;
		}
		name = uniqueName(state, name);

		final JsonObject group = new JsonObject();
		group.addProperty(KEY_NAME, name);
		group.add(KEY_ORIGIN, vector(0));
		group.add(KEY_ROTATION, vector(0));
		final JsonArray children = new JsonArray();
		children.add(uuid);
		group.add(KEY_CHILDREN, children);

		state.autoPartNames.add(name);
		return group;
	}

	private static String ensureCube(JsonObject cube, State state) {
		String uuid = string(cube, KEY_UUID);
		if (!uuid.isEmpty() && state.cubes.containsKey(uuid)) {
			return uuid;
		}
		if (uuid.isEmpty()) {
			uuid = nextUuid(state);
		}
		cube.addProperty(KEY_UUID, uuid);
		state.elements.add(cube);
		state.cubes.put(uuid, cube);
		return uuid;
	}

	private static String nextUuid(State state) {
		return "mtr_auto_" + (state.generatedUuids++);
	}

	private static String uniqueName(State state, String name) {
		String candidate = name;
		int index = 2;
		while (!state.usedNames.add(candidate)) {
			candidate = name + "#" + index;
			index++;
		}
		return candidate;
	}

	private static void appendAutoParts(JsonObject properties, Set<String> names) {
		if (names.isEmpty()) {
			return;
		}

		JsonArray parts = array(properties, KEY_PROPERTIES_PARTS);
		if (parts == null) {
			if (properties.has(KEY_PROPERTIES_PARTS)) {
				return;
			}
			parts = new JsonArray();
			properties.add(KEY_PROPERTIES_PARTS, parts);
		}

		final Set<String> existing = new LinkedHashSet<>();
		for (JsonElement element : parts) {
			if (element.isJsonObject()) {
				existing.add(string(element.getAsJsonObject(), KEY_PROPERTIES_NAME));
			}
		}

		for (String name : names) {
			if (existing.contains(name)) {
				continue;
			}
			final JsonObject part = new JsonObject();
			part.addProperty(KEY_PROPERTIES_NAME, name);
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_STAGE, "EXTERIOR");
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_MIRROR, false);
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_SKIP_RENDERING_IF_TOO_FAR, false);
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_DOOR_OFFSET, "NONE");
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_RENDER_CONDITION, "ALL");
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_WHITELISTED_CARS, "");
			part.addProperty(IResourcePackCreatorProperties.KEY_PROPERTIES_BLACKLISTED_CARS, "");
			final JsonArray positions = new JsonArray();
			positions.add(new JsonParser().parse("[0,0]"));
			part.add(KEY_PROPERTIES_POSITIONS, positions);
			parts.add(part);
		}
	}

	private static JsonArray array(JsonObject object, String key) {
		if (object == null || !object.has(key)) {
			return null;
		}
		final JsonElement element = object.get(key);
		return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
	}

	private static String string(JsonObject object, String key) {
		if (object == null || !object.has(key)) {
			return "";
		}
		final JsonElement element = object.get(key);
		if (element == null || !element.isJsonPrimitive()) {
			return "";
		}
		final JsonPrimitive primitive = element.getAsJsonPrimitive();
		return primitive.isString() ? primitive.getAsString() : "";
	}

	private static boolean isString(JsonElement element) {
		return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
	}

	private static JsonArray vector(double value) {
		final JsonArray array = new JsonArray();
		array.add(value);
		array.add(value);
		array.add(value);
		return array;
	}

	private static final class State {

		private final JsonArray elements;
		private final Map<String, JsonElement> cubes = new HashMap<>();
		private final Map<String, JsonElement> groups = new HashMap<>();
		private final Set<String> usedNames = new LinkedHashSet<>();
		private final Set<String> autoPartNames = new LinkedHashSet<>();
		private int generatedUuids;

		private State(JsonArray elements) {
			this.elements = elements;
		}
	}
}
