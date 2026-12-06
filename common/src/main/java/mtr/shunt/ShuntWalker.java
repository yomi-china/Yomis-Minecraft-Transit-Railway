package mtr.shunt;

import mtr.data.Rail;
import mtr.data.RailAngle;
import mtr.data.RailType;
import mtr.data.TransportMode;
import mtr.path.PathData;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class ShuntWalker {

	private static final float MAX_TURN_DEGREES = 90;

	public enum WalkResult {
		RUNNING,
		DEAD_END,
		LIMIT
	}

	public interface WalkSink {
		void onJunction(ShuntJunction junction);

		void onDeadEnd(double distance);
	}

	public static List<ShuntOption> enumerate(Map<BlockPos, Map<BlockPos, Rail>> rails, BlockPos node, PathData incoming, TransportMode transportMode) {
		return enumerate(rails, node, incoming, transportMode, false);
	}

	/**
	 * Lists the rails a train may continue onto from {@code node}.
	 * <p>
	 * A one-way track is stored as a second {@link Rail} whose type is {@link RailType#NONE}, so the travel
	 * direction it does not allow is exactly a NONE rail. Those are skipped unless {@code ignoreOneWay} is
	 * set, which is what a siding's "ignore one-way tracks" option asks for. The angle test below still
	 * applies, so the rail that leads back the way the train came is never offered as a branch either way.
	 */
	public static List<ShuntOption> enumerate(Map<BlockPos, Map<BlockPos, Rail>> rails, BlockPos node, PathData incoming, TransportMode transportMode, boolean ignoreOneWay) {
		final Map<BlockPos, Rail> connections = rails.get(node);
		if (connections == null || connections.isEmpty() || incoming == null || incoming.rail == null) {
			return Collections.emptyList();
		}

		final RailAngle forward = incoming.rail.facingEnd.getOpposite();
		final BlockPos previousNode = incoming.startingPos;
		final List<ShuntOption> options = new ArrayList<>();

		for (final Map.Entry<BlockPos, Rail> entry : connections.entrySet()) {
			final Rail rail = entry.getValue();
			final BlockPos endNode = entry.getKey();

			if (rail == null || !ignoreOneWay && rail.railType == RailType.NONE || rail.transportMode != transportMode) {
				continue;
			}
			if (endNode.equals(previousNode)) {
				continue;
			}

			final float relativeAngle = (float) normalizeDegrees(rail.facingStart.angleDegrees - forward.angleDegrees);
			if (Math.abs(relativeAngle) > MAX_TURN_DEGREES) {
				// A rail that leaves the node heading back is the reverse of a track behind the train, never a branch.
				continue;
			}
			options.add(new ShuntOption(endNode, rail, relativeAngle, rail.railType.speedLimit, (float) rail.getLength()));
		}

		options.sort((option1, option2) -> Float.compare(option1.relativeAngleDeg, option2.relativeAngleDeg));
		return options;
	}

	public static int defaultIndex(List<ShuntOption> options) {
		int best = 0;
		for (int i = 1; i < options.size(); i++) {
			final ShuntOption current = options.get(i);
			final ShuntOption bestOption = options.get(best);
			final float currentAngle = Math.abs(current.relativeAngleDeg);
			final float bestAngle = Math.abs(bestOption.relativeAngleDeg);
			if (currentAngle < bestAngle - ShuntConstants.EPSILON
					|| Math.abs(currentAngle - bestAngle) <= ShuntConstants.EPSILON && current.speedLimit > bestOption.speedLimit
					|| Math.abs(currentAngle - bestAngle) <= ShuntConstants.EPSILON && current.speedLimit == bestOption.speedLimit && current.endNode.asLong() < bestOption.endNode.asLong()) {
				best = i;
			}
		}
		return best;
	}

	public static WalkResult walk(Map<BlockPos, Map<BlockPos, Rail>> rails, ShuntPath path, TransportMode transportMode, double headDistance, double requiredAhead, WalkSink sink) {
		return walk(rails, path, transportMode, headDistance, requiredAhead, sink, false);
	}

	public static WalkResult walk(Map<BlockPos, Map<BlockPos, Rail>> rails, ShuntPath path, TransportMode transportMode, double headDistance, double requiredAhead, WalkSink sink, boolean ignoreOneWay) {
		int guard = 0;
		while (guard++ < ShuntConstants.MAX_RAILS_AHEAD && path.tailDistance() - headDistance < requiredAhead) {
			if (path.isEmpty()) {
				sink.onDeadEnd(0);
				return WalkResult.DEAD_END;
			}

			final PathData last = path.last();
			final List<ShuntOption> options = enumerate(rails, last.getEndingPos(), last, transportMode, ignoreOneWay);

			if (options.isEmpty()) {
				sink.onDeadEnd(path.tailDistance());
				return WalkResult.DEAD_END;
			}
			if (options.size() == 1) {
				path.append(entry(options.get(0), last.getEndingPos()));
				continue;
			}

			final int defaultIndex = defaultIndex(options);
			final ShuntJunction junction = new ShuntJunction(last.getEndingPos(), path.size() - 1, path.tailDistance(), forwardAngleDeg(last), options, defaultIndex);
			path.append(entry(options.get(defaultIndex), last.getEndingPos()));
			sink.onJunction(junction);
		}

		return WalkResult.LIMIT;
	}

	public static PathData entry(ShuntOption option, BlockPos startingPos) {
		return ShuntPath.entry(option.rail, startingPos, option.endNode);
	}

	public static Rail reverseRail(Map<BlockPos, Map<BlockPos, Rail>> rails, PathData pathData) {
		return reverseRail(rails, pathData, false);
	}

	/**
	 * Looks up the rail that runs from a path entry's end node back to its start node, i.e. the rail a train
	 * would travel if it reversed.
	 * <p>
	 * A one-way track is stored as a second {@link Rail} whose type is {@link RailType#NONE}, so this is the
	 * one place that decides whether a train may travel a track against its built direction. With
	 * {@code ignoreOneWay} set the rail is returned whatever its type, which is what a siding's "ignore
	 * one-way tracks" option asks for; the rail keeps its own type, so its speed limit and braking still apply.
	 */
	public static Rail reverseRail(Map<BlockPos, Map<BlockPos, Rail>> rails, PathData pathData, boolean ignoreOneWay) {
		if (pathData == null) {
			return null;
		}
		final Map<BlockPos, Rail> connections = rails.get(pathData.getEndingPos());
		if (connections == null) {
			return null;
		}
		final Rail rail = connections.get(pathData.startingPos);
		return rail == null || !ignoreOneWay && rail.railType == RailType.NONE ? null : rail;
	}

	public static double forwardAngleDeg(PathData pathData) {
		return pathData.rail == null ? 0 : pathData.rail.facingEnd.getOpposite().angleDegrees;
	}

	public static double normalizeDegrees(double degrees) {
		double result = degrees % 360;
		if (result > 180) {
			result -= 360;
		}
		if (result <= -180) {
			result += 360;
		}
		return result;
	}
}
