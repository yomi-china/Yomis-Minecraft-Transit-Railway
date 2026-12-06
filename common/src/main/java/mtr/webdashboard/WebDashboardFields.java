package mtr.webdashboard;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import mtr.data.AreaBase;
import mtr.data.NameColorDataBase;
import mtr.data.Platform;
import mtr.data.RailType;
import mtr.data.RailwayData;
import mtr.data.Route;
import mtr.data.RouteType;
import mtr.data.SavedRailBase;
import mtr.data.Siding;
import mtr.data.Station;
import mtr.data.Train;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Tuple;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

final class WebDashboardFields {

	private WebDashboardFields() {
	}

	private static final List<String> NAME_COLOR_FIELDS = List.of("name", "color");
	private static final List<String> AREA_FIELDS = List.of("name", "color", "corners");
	private static final List<String> STATION_FIELDS = List.of("name", "color", "corners", "zone");
	private static final List<String> ROUTE_FIELDS = List.of("name", "color", "routeType", "isLightRailRoute",
			"lightRailRouteNumber", "isHidden", "disableNextStationAnnouncements", "circularState", "stops");
	private static final List<String> PLATFORM_FIELDS = List.of("name", "dwellTimeSeconds", "adcTimeSeconds", "psdDisplayMode");
	private static final List<String> SIDING_FIELDS = List.of("name", "dwellTimeSeconds", "unlimitedTrains", "maxTrains", "isManual",
			"maxManualSpeed", "enablePredictiveBraking", "enableDelayedAcceleration", "accelerationMetersPerSecondSquared",
			"decelerationMetersPerSecondSquared", "shuntMode", "shuntIgnoreOneWay");

	/**
	 * The in-game saved rail editor only accepts a number this long, and a longer one cannot be read back
	 * there, so the web editor keeps the same limit rather than writing a value the game would not produce.
	 */
	private static final int MAX_SAVED_RAIL_NAME_LENGTH = 10;
	private static final int MAX_PSD_DISPLAY_MODE = 2;
	/** The game's max-vehicles field is three digits, and its value already means "stored value plus one". */
	private static final int MAX_TRAINS = 998;
	private static final int MAX_MANUAL_SPEED = RailType.DIAMOND.ordinal();
	/** Only guards the int conversion; the setter resets anything outside its own range anyway. */
	private static final double MAX_SECONDS_INPUT = 1_000_000;
	/** A route this long is already far beyond anything the in-game editor can produce. */
	private static final int MAX_STOPS = 1000;
	/** The in-game route number and custom destination fields are 128 characters wide. */
	private static final int MAX_ROUTE_NUMBER_LENGTH = 128;
	private static final int MAX_STOP_DESTINATION_LENGTH = 128;

	static boolean has(JsonObject body, String key) {
		final JsonElement element = body.get(key);
		return element != null && !element.isJsonNull();
	}

	static String readString(JsonObject body, String key) throws FieldException {
		final JsonElement element = body.get(key);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
			throw new FieldException(key, "expected a string");
		}
		final String value = element.getAsString();
		if (value.length() > 32767) {
			throw new FieldException(key, "longer than 32767 characters");
		}
		return value;
	}

	static int readInt(JsonObject body, String key) throws FieldException {
		final JsonElement element = body.get(key);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			throw new FieldException(key, "expected a number");
		}
		final double raw = element.getAsDouble();
		if (raw != Math.floor(raw) || Double.isNaN(raw) || Double.isInfinite(raw)) {
			throw new FieldException(key, "expected a whole number");
		}
		return (int) raw;
	}

	static double readDouble(JsonObject body, String key) throws FieldException {
		final JsonElement element = body.get(key);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			throw new FieldException(key, "expected a number");
		}
		final double value = element.getAsDouble();
		if (Double.isNaN(value) || Double.isInfinite(value)) {
			throw new FieldException(key, "expected a finite number");
		}
		return value;
	}

	static boolean readBoolean(JsonObject body, String key) throws FieldException {
		final JsonElement element = body.get(key);
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
			throw new FieldException(key, "expected true or false");
		}
		return element.getAsBoolean();
	}

	static NameColorDataBase resolve(String kind, RailwayData railwayData, long id) {
		switch (kind) {
			case "station":
				return railwayData.dataCache.stationIdMap.get(id);
			case "route":
				return railwayData.dataCache.routeIdMap.get(id);
			case "depot":
				return railwayData.dataCache.depotIdMap.get(id);
			case "platform":
				return railwayData.dataCache.platformIdMap.get(id);
			case "siding":
				return railwayData.dataCache.sidingIdMap.get(id);
			default:
				return null;
		}
	}

	static List<String> acceptedFields(String kind) {
		switch (kind) {
			case "station":
				return STATION_FIELDS;
			case "route":
				return ROUTE_FIELDS;
			case "depot":
				return AREA_FIELDS;
			case "platform":
				return PLATFORM_FIELDS;
			case "siding":
				return SIDING_FIELDS;
			default:
				return NAME_COLOR_FIELDS;
		}
	}

	static Set<String> knownKinds() {
		return Set.of("station", "route", "depot", "platform", "siding");
	}

	static final class Applied {

		final List<String> changed;
		final JsonObject effects;

		Applied(List<String> changed, JsonObject effects) {
			this.changed = changed;
			this.effects = effects;
		}
	}

	static Applied apply(String kind, RailwayData railwayData, NameColorDataBase object, JsonObject body, Consumer<FriendlyByteBuf> sendPacket, List<String> warnings) throws FieldException {
		for (final String key : body.keySet()) {
			if (acceptedFields(kind).stream().noneMatch(key::equals)) {
				throw new FieldException(key, "not a field of " + kind + "; this build accepts " + String.join(", ", acceptedFields(kind)));
			}
		}

		final List<String> changed = new ArrayList<>();

		if (object instanceof Platform platform) {
			applyPlatform(platform, body, sendPacket, warnings, changed);
			return new Applied(changed, null);
		}
		if (object instanceof Siding siding) {
			applySiding(siding, body, sendPacket, warnings, changed);
			return new Applied(changed, null);
		}
		if (object instanceof Route route) {
			applyRoute(route, railwayData, body, sendPacket, warnings, changed);
			return new Applied(changed, null);
		}

		applyNameColor(object, body, sendPacket, warnings, changed);

		if (object instanceof Station station && has(body, "zone")) {
			station.zone = readInt(body, "zone");
			station.setZone(sendPacket);
			changed.add("zone");
		}

		JsonObject effects = null;
		if (has(body, "corners")) {
			final JsonElement cornersElement = body.get("corners");
			if (!cornersElement.isJsonObject()) {
				throw new FieldException("corners", "expected an object with corner1 and corner2");
			}
			final JsonObject corners = cornersElement.getAsJsonObject();

			final AreaBase area = (AreaBase) object;
			final Tuple<Integer, Integer> corner1 = readCorner(corners, "corner1");
			final Tuple<Integer, Integer> corner2 = readCorner(corners, "corner2");

			final Set<Long> before = savedRailsInArea(railwayData, area, area.corner1, area.corner2);

			area.corner1 = corner1;
			area.corner2 = corner2;
			area.setCorners(sendPacket);
			changed.add("corners");
			effects = calculateAreaEffects(railwayData, kind, area, before);
		}

		return new Applied(changed, effects);
	}

	private static void applyNameColor(NameColorDataBase object, JsonObject body, Consumer<FriendlyByteBuf> sendPacket, List<String> warnings, List<String> changed) throws FieldException {
		final boolean setName = has(body, "name");
		final boolean setColor = has(body, "color");
		if (!setName && !setColor) {
			return;
		}

		final String name = setName ? readString(body, "name") : object.name;
		final int color = setColor ? readColorValue(body, warnings) : object.color;
		object.name = name;
		object.color = color;
		object.setNameColor(sendPacket);
		if (setName) {
			changed.add("name");
		}
		if (setColor) {
			changed.add("color");
		}
	}

	/** @returns the colour in {@code body}, clamped into 24-bit RGB with a warning when it was out of range. */
	private static int readColorValue(JsonObject body, List<String> warnings) throws FieldException {
		final int raw = readInt(body, "color");
		if (raw < 0 || raw > 0xFFFFFF) {
			final int clamped = Math.max(0, Math.min(0xFFFFFF, raw));
			warnings.add("color was outside 0..16777215 and was clamped to " + clamped);
			return clamped;
		}
		return raw;
	}

	private static void applyPlatform(Platform platform, JsonObject body, Consumer<FriendlyByteBuf> sendPacket, List<String> warnings, List<String> changed) throws FieldException {
		final boolean setName = has(body, "name");
		final boolean setDwell = has(body, "dwellTimeSeconds");

		if (setName) {
			platform.name = readSavedRailName(body, "name");
		}

		if (setName || setDwell) {
			final int dwellTime = setDwell ? readHalfSeconds(body, "dwellTimeSeconds") : platform.getDwellTime();
			platform.setDwellTime(dwellTime, sendPacket);
			if (setName) {
				changed.add("name");
			}
			if (setDwell) {
				changed.add("dwellTimeSeconds");
				warnAboutDwellTime(warnings, dwellTime);
			}
		}

		if (has(body, "adcTimeSeconds")) {
			final int adcTime = readHalfSeconds(body, "adcTimeSeconds");
			platform.setAdcTime(adcTime, sendPacket);
			changed.add("adcTimeSeconds");
			if (adcTime < 0 || adcTime > SavedRailBase.MAX_ADC_TIME) {
				warnings.add("wait-after-doors time was outside 0..600 seconds and the game reset it to 0 seconds");
			}
		}

		if (has(body, "psdDisplayMode")) {
			platform.setPsdDisplayMode(readPsdDisplayMode(body), sendPacket);
			changed.add("psdDisplayMode");
		}
	}

	private static void applySiding(Siding siding, JsonObject body, Consumer<FriendlyByteBuf> sendPacket, List<String> warnings, List<String> changed) throws FieldException {
		final boolean setName = has(body, "name");
		final boolean setDwell = has(body, "dwellTimeSeconds");
		final float oldAcceleration = siding.getAccelerationConstant();
		final float oldDeceleration = siding.getDecelerationConstant();
		final boolean oldManual = siding.getIsManual();
		final int oldMaxManualSpeed = siding.getMaxManualSpeed();
		final int oldDwellTime = siding.getDwellTime();

		if (setName) {
			siding.name = readSavedRailName(body, "name");
		}

		final boolean unlimitedTrains = has(body, "unlimitedTrains") ? readBoolean(body, "unlimitedTrains") : siding.getUnlimitedTrains();
		final int maxTrains = has(body, "maxTrains") ? readMaxTrains(body) : siding.getMaxTrains();
		final boolean manual = has(body, "isManual") ? readBoolean(body, "isManual") : oldManual;
		final int maxManualSpeed = has(body, "maxManualSpeed") ? readMaxManualSpeed(body) : oldMaxManualSpeed;
		final boolean predictiveBraking = has(body, "enablePredictiveBraking") ? readBoolean(body, "enablePredictiveBraking") : siding.getEnablePredictiveBraking();
		final boolean delayedAcceleration = has(body, "enableDelayedAcceleration") ? readBoolean(body, "enableDelayedAcceleration") : siding.getEnableDelayedAcceleration();
		final float acceleration = has(body, "accelerationMetersPerSecondSquared")
				? toMetersPerTickSquared(readDouble(body, "accelerationMetersPerSecondSquared"), "acceleration", warnings)
				: oldAcceleration;
		// A request without a deceleration is a page written before the split, or the same page changing only
		// one of the two fields. If the siding never had two different rates, that page expects the single
		// value to move both of them; if it already had two, its deceleration is the user's setting and is
		// left alone.
		final float deceleration;
		if (has(body, "decelerationMetersPerSecondSquared")) {
			deceleration = toMetersPerTickSquared(readDouble(body, "decelerationMetersPerSecondSquared"), "deceleration", warnings);
		} else if (has(body, "accelerationMetersPerSecondSquared") && oldDeceleration == oldAcceleration) {
			deceleration = acceleration;
		} else {
			deceleration = oldDeceleration;
		}
		final int dwellTime = setDwell ? readHalfSeconds(body, "dwellTimeSeconds") : oldDwellTime;

		// Shunting only exists for a siding whose vehicles are manually driven, which is the pair the in-game
		// siding screen writes: it stores the switch as "manual AND shunt". A request that asks for shunting on
		// an automatic siding is honoured as "off" rather than stored in a state the game never produces.
		final boolean requestedShuntMode = has(body, "shuntMode") ? readBoolean(body, "shuntMode") : siding.getShuntMode();
		final boolean shuntMode = requestedShuntMode && manual;
		if (requestedShuntMode && !manual) {
			warnings.add("shunting is only available on a drivable siding, so it was turned off");
		}
		// The one-way override is a sub-option of shunting. It is stored on its own so that turning shunting
		// off and on again does not silently drop it, exactly like the in-game screen.
		final boolean shuntIgnoreOneWay = has(body, "shuntIgnoreOneWay") ? readBoolean(body, "shuntIgnoreOneWay") : siding.getShuntIgnoreOneWay();

		siding.setEnablePredictiveBraking(predictiveBraking);
		siding.setEnableDelayedAcceleration(delayedAcceleration);

		// Matches what SidingScreen does on close: any change to the driving parameters has to discard the
		// trains already sitting on the siding, or they keep running with the old values forever.
		final boolean clearTrains = acceleration != oldAcceleration || deceleration != oldDeceleration || manual != oldManual
				|| maxManualSpeed != oldMaxManualSpeed || dwellTime != oldDwellTime;
		siding.setUnlimitedTrains(unlimitedTrains, maxTrains, manual, maxManualSpeed, predictiveBraking, acceleration, deceleration, dwellTime, clearTrains, sendPacket);

		// Their own update keys, so the setUnlimitedTrains payloads above are untouched and a page that only
		// writes the driving parameters can never clear the shunting settings. Only a real change is
		// broadcast, so a save that leaves them alone sends no extra packet.
		if (shuntMode != siding.getShuntMode()) {
			siding.setShuntMode(shuntMode, sendPacket);
		}
		if (shuntIgnoreOneWay != siding.getShuntIgnoreOneWay()) {
			siding.setShuntIgnoreOneWay(shuntIgnoreOneWay, sendPacket);
		}

		if (setName) {
			changed.add("name");
		}
		if (setDwell) {
			changed.add("dwellTimeSeconds");
			warnAboutDwellTime(warnings, dwellTime);
		}
		if (has(body, "unlimitedTrains")) {
			changed.add("unlimitedTrains");
		}
		if (has(body, "maxTrains")) {
			changed.add("maxTrains");
		}
		if (has(body, "isManual")) {
			changed.add("isManual");
		}
		if (has(body, "maxManualSpeed")) {
			changed.add("maxManualSpeed");
		}
		if (has(body, "enablePredictiveBraking")) {
			changed.add("enablePredictiveBraking");
		}
		if (has(body, "enableDelayedAcceleration")) {
			changed.add("enableDelayedAcceleration");
		}
		if (has(body, "accelerationMetersPerSecondSquared")) {
			changed.add("accelerationMetersPerSecondSquared");
		}
		if (has(body, "decelerationMetersPerSecondSquared")) {
			changed.add("decelerationMetersPerSecondSquared");
		}
		if (has(body, "shuntMode")) {
			changed.add("shuntMode");
		}
		if (has(body, "shuntIgnoreOneWay")) {
			changed.add("shuntIgnoreOneWay");
		}
	}

	/**
	 * Applies a route edit. A route is the only object whose fields are spread over three setters, because the
	 * model groups them that way: name and colour, the "extra" route data, and the stop table. Only the packets
	 * that a request actually needs are sent; {@code setExtraData} already carries the name and colour, so a
	 * request that changes both still broadcasts once.
	 */
	private static void applyRoute(Route route, RailwayData railwayData, JsonObject body, Consumer<FriendlyByteBuf> sendPacket, List<String> warnings, List<String> changed) throws FieldException {
		// Everything is read before the model is touched: a bad stop late in the array must not leave the name
		// or colour half-applied in memory while the request itself is rejected.
		final boolean setName = has(body, "name");
		final boolean setColor = has(body, "color");
		final String name = setName ? readString(body, "name") : route.name;
		final int color = setColor ? readColorValue(body, warnings) : route.color;

		final boolean setRouteType = has(body, "routeType");
		RouteType routeType = setRouteType ? readEnum(body, "routeType", RouteType.class) : route.routeType;
		// Only rail and ferry routes carry a type. Anything else is stored as NORMAL - what the in-game editor
		// would have written - and the request is told instead of the value being kept silently.
		if (setRouteType && !route.transportMode.hasRouteTypeVariation && routeType != RouteType.NORMAL) {
			routeType = RouteType.NORMAL;
			warnings.add("this transport mode has no route types, so the type was reset to NORMAL");
		}

		final boolean setLightRail = has(body, "isLightRailRoute");
		final boolean lightRail = setLightRail ? readBoolean(body, "isLightRailRoute") : route.isLightRailRoute;

		final boolean setRouteNumber = has(body, "lightRailRouteNumber");
		final String currentRouteNumber = route.lightRailRouteNumber == null ? "" : route.lightRailRouteNumber;
		final String routeNumber = setRouteNumber ? readString(body, "lightRailRouteNumber") : currentRouteNumber;
		if (setRouteNumber && routeNumber.length() > MAX_ROUTE_NUMBER_LENGTH) {
			throw new FieldException("lightRailRouteNumber", "longer than " + MAX_ROUTE_NUMBER_LENGTH + " characters");
		}

		final boolean setHidden = has(body, "isHidden");
		final boolean hidden = setHidden ? readBoolean(body, "isHidden") : route.isHidden;
		final boolean setAnnouncements = has(body, "disableNextStationAnnouncements");
		final boolean disableAnnouncements = setAnnouncements ? readBoolean(body, "disableNextStationAnnouncements") : route.disableNextStationAnnouncements;
		final boolean setCircular = has(body, "circularState");
		Route.CircularState circularState = setCircular ? readEnum(body, "circularState", Route.CircularState.class) : route.circularState;

		final boolean stopsPresent = has(body, "stops");
		final List<Route.RoutePlatform> stops = stopsPresent ? readStops(body, route, railwayData, warnings) : null;

		route.name = name;
		route.color = color;
		route.routeType = routeType;
		route.isLightRailRoute = lightRail;
		route.lightRailRouteNumber = routeNumber;
		route.isHidden = hidden;
		route.disableNextStationAnnouncements = disableAnnouncements;

		if (stopsPresent) {
			route.platformIds.clear();
			route.platformIds.addAll(stops);
			changed.add("stops");
		}

		// A circular direction only means something for a route that returns to where it started. The in-game
		// route editor clears it in exactly this situation, so a stop edit must not leave a stale direction
		// behind - that is why the rule also runs when only the stop table changed.
		boolean clearedCircular = false;
		if (circularState != Route.CircularState.NONE && !isCircular(route, railwayData)) {
			circularState = Route.CircularState.NONE;
			clearedCircular = true;
			warnings.add("a route whose first and last stops are not in the same station cannot be circular, so its direction was cleared");
		}
		route.circularState = circularState;

		boolean extraChanged = setRouteType || setLightRail || setRouteNumber || setHidden || setAnnouncements || setCircular || clearedCircular;
		if (extraChanged) {
			route.setExtraData(sendPacket);
		} else if (setName || setColor) {
			route.setNameColor(sendPacket);
		}
		if (stopsPresent) {
			route.setPlatformIds(sendPacket);
		}

		if (setName) {
			changed.add("name");
		}
		if (setColor) {
			changed.add("color");
		}
		if (setRouteType) {
			changed.add("routeType");
		}
		if (setLightRail) {
			changed.add("isLightRailRoute");
		}
		if (setRouteNumber) {
			changed.add("lightRailRouteNumber");
		}
		if (setHidden) {
			changed.add("isHidden");
		}
		if (setAnnouncements) {
			changed.add("disableNextStationAnnouncements");
		}
		if (setCircular || clearedCircular) {
			changed.add("circularState");
		}
	}

	/**
	 * Reads the whole stop table. The order of the array is the stop order, so it is kept as sent rather than
	 * sorted; a route may legitimately visit the same platform more than once.
	 */
	private static List<Route.RoutePlatform> readStops(JsonObject body, Route route, RailwayData railwayData, List<String> warnings) throws FieldException {
		final JsonElement element = body.get("stops");
		if (!element.isJsonArray()) {
			throw new FieldException("stops", "expected an array of stops");
		}

		final JsonArray array = element.getAsJsonArray();
		if (array.size() > MAX_STOPS) {
			throw new FieldException("stops", "at most " + MAX_STOPS + " stops are accepted");
		}

		final List<Route.RoutePlatform> stops = new ArrayList<>(array.size());
		for (int i = 0; i < array.size(); i++) {
			final String field = "stops[" + i + "]";
			final JsonElement entry = array.get(i);
			if (!entry.isJsonObject()) {
				throw new FieldException(field, "expected an object with a platformId");
			}

			final JsonObject stopJson = entry.getAsJsonObject();
			final long platformId = readPlatformId(stopJson, field);
			final Platform platform = railwayData.dataCache.platformIdMap.get(platformId);
			if (platform == null) {
				throw new FieldException(field + ".platformId", "no platform with that id exists in this world");
			}
			if (platform.transportMode != route.transportMode) {
				throw new FieldException(field + ".platformId", "that platform belongs to " + platform.transportMode + ", not " + route.transportMode);
			}

			final Route.RoutePlatform stop = new Route.RoutePlatform(platformId);
			if (has(stopJson, "customDestination")) {
				stop.customDestination = readString(stopJson, "customDestination");
				if (stop.customDestination.length() > MAX_STOP_DESTINATION_LENGTH) {
					throw new FieldException(field + ".customDestination", "longer than " + MAX_STOP_DESTINATION_LENGTH + " characters");
				}
			}
			if (has(stopJson, "stopWithoutOpeningDoors")) {
				stop.stopWithoutOpeningDoors = readBoolean(stopJson, "stopWithoutOpeningDoors");
			}
			if (has(stopJson, "customDwellTime")) {
				stop.customDwellTime = readBoolean(stopJson, "customDwellTime");
			}
			if (has(stopJson, "dwellTimeSeconds")) {
				stop.dwellTime = readStopTime(stopJson, "dwellTimeSeconds", 1, SavedRailBase.MAX_DWELL_TIME, SavedRailBase.DEFAULT_DWELL_TIME, field, warnings);
			}
			if (has(stopJson, "customAdcTime")) {
				stop.customAdcTime = readBoolean(stopJson, "customAdcTime");
			}
			if (has(stopJson, "adcTimeSeconds")) {
				stop.adcTime = readStopTime(stopJson, "adcTimeSeconds", 0, SavedRailBase.MAX_ADC_TIME, 0, field, warnings);
			}
			stops.add(stop);
		}
		return stops;
	}

	/** @returns the stop time in half-seconds, or the game default when it is outside the model's range. */
	private static int readStopTime(JsonObject stop, String key, int min, int max, int fallback, String field, List<String> warnings) throws FieldException {
		final int halfSeconds = readHalfSeconds(stop, key);
		if (halfSeconds < min || halfSeconds > max) {
			warnings.add(field + " " + key + " was outside " + min / 2D + ".." + max / 2D + " seconds and was reset to " + fallback / 2D + " seconds");
			return fallback;
		}
		return halfSeconds;
	}

	private static long readPlatformId(JsonObject stop, String field) throws FieldException {
		final JsonElement element = stop.get("platformId");
		if (element == null || element.isJsonNull()) {
			throw new FieldException(field, "expected a platformId");
		}
		try {
			if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
				return element.getAsLong();
			}
			if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
				return Long.parseLong(element.getAsString());
			}
		} catch (NumberFormatException e) {
			throw new FieldException(field + ".platformId", "expected a whole number as a string or a number");
		}
		throw new FieldException(field + ".platformId", "expected a whole number as a string or a number");
	}

	/** @returns whether the route starts and ends at platforms of the same station, the game's own test. */
	private static boolean isCircular(Route route, RailwayData railwayData) {
		if (route.platformIds.isEmpty()) {
			return false;
		}
		final Station first = railwayData.dataCache.platformIdToStation.get(route.platformIds.get(0).platformId);
		final Station last = railwayData.dataCache.platformIdToStation.get(route.platformIds.get(route.platformIds.size() - 1).platformId);
		return first != null && last != null && first.id == last.id;
	}

	private static <T extends Enum<T>> T readEnum(JsonObject body, String key, Class<T> type) throws FieldException {
		final String raw = readString(body, key);
		final List<String> names = new ArrayList<>();
		for (final T value : type.getEnumConstants()) {
			if (value.name().equals(raw)) {
				return value;
			}
			names.add(value.name());
		}
		throw new FieldException(key, "expected one of " + String.join(", ", names));
	}

	private static String readSavedRailName(JsonObject body, String key) throws FieldException {
		final String name = readString(body, key);
		if (name.length() > MAX_SAVED_RAIL_NAME_LENGTH) {
			throw new FieldException(key, "longer than " + MAX_SAVED_RAIL_NAME_LENGTH + " characters");
		}
		return name;
	}

	private static int readHalfSeconds(JsonObject body, String key) throws FieldException {
		final double seconds = readDouble(body, key);
		if (Math.abs(seconds) > MAX_SECONDS_INPUT) {
			throw new FieldException(key, "out of range");
		}
		return (int) Math.round(seconds * 2);
	}

	private static void warnAboutDwellTime(List<String> warnings, int halfSeconds) {
		if (halfSeconds <= 0 || halfSeconds > SavedRailBase.MAX_DWELL_TIME) {
			warnings.add("dwell time was outside 0.5..600 seconds and the game reset it to " + WebDashboardDataService.seconds(SavedRailBase.DEFAULT_DWELL_TIME) + " seconds");
		}
	}

	private static int readMaxTrains(JsonObject body) throws FieldException {
		final int maxTrains = readInt(body, "maxTrains");
		if (maxTrains < 0 || maxTrains > MAX_TRAINS) {
			throw new FieldException("maxTrains", "expected 0.." + MAX_TRAINS);
		}
		return maxTrains;
	}

	private static int readMaxManualSpeed(JsonObject body) throws FieldException {
		final int maxManualSpeed = readInt(body, "maxManualSpeed");
		if (maxManualSpeed < 0 || maxManualSpeed > MAX_MANUAL_SPEED) {
			throw new FieldException("maxManualSpeed", "expected 0.." + MAX_MANUAL_SPEED);
		}
		return maxManualSpeed;
	}

	private static int readPsdDisplayMode(JsonObject body) throws FieldException {
		final int mode = readInt(body, "psdDisplayMode");
		if (mode < 0 || mode > MAX_PSD_DISPLAY_MODE) {
			throw new FieldException("psdDisplayMode", "expected 0.." + MAX_PSD_DISPLAY_MODE);
		}
		return mode;
	}

	private static float toMetersPerTickSquared(double metersPerSecondSquared, String fieldName, List<String> warnings) {
		final double raw = metersPerSecondSquared / WebDashboardDataService.ACCELERATION_UNIT_CONVERSION;
		final double clamped = Math.max(Train.MIN_ACCELERATION, Math.min(Train.MAX_ACCELERATION, raw));
		final double factor = Math.pow(10, Train.ACCELERATION_DECIMAL_PLACES);
		final double rounded = Math.round(clamped * factor) / factor;
		if (clamped != raw) {
			warnings.add(fieldName + " was outside "
					+ Train.MIN_ACCELERATION * WebDashboardDataService.ACCELERATION_UNIT_CONVERSION + ".."
					+ Train.MAX_ACCELERATION * WebDashboardDataService.ACCELERATION_UNIT_CONVERSION
					+ " m/s² and was limited to " + rounded * WebDashboardDataService.ACCELERATION_UNIT_CONVERSION + " m/s²");
		}
		return (float) rounded;
	}

	private static Tuple<Integer, Integer> readCorner(JsonObject body, String key) throws FieldException {
		final JsonElement element = body.get(key);
		if (element == null || !element.isJsonObject()) {
			throw new FieldException(key, "expected an object with x and z");
		}

		final JsonObject corner = element.getAsJsonObject();
		if (!corner.has("x") || !corner.has("z")) {
			throw new FieldException(key, "expected both x and z");
		}

		final int x = readInt(corner, "x");
		final int z = readInt(corner, "z");
		if (x == 0 && z == 0) {
			throw new FieldException(key, "a corner at 0, 0 cannot be stored");
		}
		return new Tuple<>(x, z);
	}

	private static Set<Long> savedRailsInArea(RailwayData railwayData, AreaBase area, Tuple<Integer, Integer> corner1, Tuple<Integer, Integer> corner2) {
		final Set<Long> ids = new LinkedHashSet<>();
		if (corner1 == null || corner2 == null) {
			return ids;
		}

		for (final Platform platform : railwayData.platforms) {
			if (area.isTransportMode(platform.transportMode) && inArea(corner1, corner2, platform.getMidPos().getX(), platform.getMidPos().getZ())) {
				ids.add(platform.id);
			}
		}
		for (final Siding siding : railwayData.sidings) {
			if (area.isTransportMode(siding.transportMode) && inArea(corner1, corner2, siding.getMidPos().getX(), siding.getMidPos().getZ())) {
				ids.add(siding.id);
			}
		}
		return ids;
	}

	private static boolean inArea(Tuple<Integer, Integer> corner1, Tuple<Integer, Integer> corner2, int x, int z) {
		return RailwayData.isBetween(x, corner1.getA(), corner2.getA()) && RailwayData.isBetween(z, corner1.getB(), corner2.getB());
	}

	private static JsonObject calculateAreaEffects(RailwayData railwayData, String kind, AreaBase area, Set<Long> before) {
		final Set<Long> after = savedRailsInArea(railwayData, area, area.corner1, area.corner2);

		final Set<Long> added = new LinkedHashSet<>(after);
		added.removeAll(before);
		final Set<Long> removed = new LinkedHashSet<>(before);
		removed.removeAll(after);

		if (added.isEmpty() && removed.isEmpty()) {
			return null;
		}

		final boolean depot = "depot".equals(kind);
		final JsonObject effects = new JsonObject();
		final JsonArray savedRails = new JsonArray();
		removed.forEach(id -> savedRails.add(describeSavedRail(railwayData, depot, id, "removed")));
		added.forEach(id -> savedRails.add(describeSavedRail(railwayData, depot, id, "added")));
		effects.add("savedRails", savedRails);
		effects.addProperty("addedCount", added.size());
		effects.addProperty("removedCount", removed.size());

		int routeStopsRemoved = 0;
		if (!removed.isEmpty()) {
			for (final Route route : railwayData.routes) {
				for (final long platformId : removed) {
					if (route.containsPlatformId(platformId)) {
						routeStopsRemoved++;
						break;
					}
				}
			}
		}
		effects.addProperty("routeStopsRemoved", routeStopsRemoved);

		effects.addProperty("savedRailKind", depot ? "siding" : "platform");
		return effects;
	}

	private static JsonObject describeSavedRail(RailwayData railwayData, boolean depot, long id, String change) {
		final JsonObject json = new JsonObject();
		json.addProperty("id", String.valueOf(id));
		json.addProperty("kind", depot ? "siding" : "platform");

		String name = "";
		if (depot) {
			for (final Siding siding : railwayData.sidings) {
				if (siding.id == id) {
					name = siding.name;
					break;
				}
			}
		} else {
			for (final Platform platform : railwayData.platforms) {
				if (platform.id == id) {
					name = platform.name;
					break;
				}
			}
		}

		json.addProperty("name", name);
		json.addProperty("change", change);
		return json;
	}

	static final class FieldException extends Exception {

		private final String field;

		FieldException(String field, String reason) {
			super(reason);
			this.field = field;
		}

		String getField() {
			return field;
		}
	}
}
