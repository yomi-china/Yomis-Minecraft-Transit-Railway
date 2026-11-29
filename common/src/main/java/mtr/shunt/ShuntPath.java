package mtr.shunt;

import mtr.data.Rail;
import mtr.path.PathData;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;

public class ShuntPath {

	public final List<PathData> rails;
	public final List<Double> distances;

	public ShuntPath() {
		rails = new ArrayList<>();
		distances = new ArrayList<>();
	}

	public boolean isEmpty() {
		return rails.isEmpty();
	}

	public int size() {
		return rails.size();
	}

	public PathData last() {
		return rails.get(rails.size() - 1);
	}

	public double tailDistance() {
		return distances.isEmpty() ? 0 : distances.get(distances.size() - 1);
	}

	public double startOf(int index) {
		return index <= 0 ? 0 : distances.get(index - 1);
	}

	public void append(PathData pathData) {
		final double length = pathData.rail == null ? 0 : pathData.rail.getLength();
		// A malformed rail (possible around one-way/legacy data) must not poison the cumulative distances.
		rails.add(pathData);
		distances.add(tailDistance() + (Double.isFinite(length) && length > 0 ? length : 0));
	}

	public void truncateAfter(int keepCount) {
		if (keepCount >= 0 && keepCount < rails.size()) {
			rails.subList(keepCount, rails.size()).clear();
			distances.subList(keepCount, distances.size()).clear();
		}
	}

	public double rebase(int removeCount) {
		if (removeCount <= 0 || removeCount >= rails.size()) {
			return 0;
		}
		final double removed = distances.get(removeCount - 1);
		rails.subList(0, removeCount).clear();
		distances.subList(0, removeCount).clear();
		for (int i = 0; i < distances.size(); i++) {
			distances.set(i, distances.get(i) - removed);
		}
		return removed;
	}

	public static PathData entry(PathData source) {
		return entry(source.rail, source.startingPos, source.getEndingPos());
	}

	public static PathData entry(Rail rail, BlockPos startingPos, BlockPos endingPos) {
		return new PathData(rail, 0, 0, 0, startingPos, endingPos, 0);
	}
}
