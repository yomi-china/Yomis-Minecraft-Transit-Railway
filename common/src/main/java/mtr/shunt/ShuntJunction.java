package mtr.shunt;

import net.minecraft.core.BlockPos;

import java.util.List;

public class ShuntJunction {

	public final BlockPos node;
	public final int pathIndex;
	public final double distance;
	public final double incomingAngleDeg;
	public final List<ShuntOption> options;
	public final int defaultIndex;
	public int requestId = -1;

	public ShuntJunction(BlockPos node, int pathIndex, double distance, double incomingAngleDeg, List<ShuntOption> options, int defaultIndex) {
		this.node = node;
		this.pathIndex = pathIndex;
		this.distance = distance;
		this.incomingAngleDeg = incomingAngleDeg;
		this.options = options;
		this.defaultIndex = defaultIndex;
	}
}
