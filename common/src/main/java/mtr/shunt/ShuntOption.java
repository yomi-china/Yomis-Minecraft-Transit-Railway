package mtr.shunt;

import mtr.data.Rail;
import net.minecraft.core.BlockPos;

public class ShuntOption {

	public final BlockPos endNode;
	public final Rail rail;
	public final float relativeAngleDeg;
	public final int speedLimit;
	public final float firstRailLength;

	public ShuntOption(BlockPos endNode, Rail rail, float relativeAngleDeg, int speedLimit, float firstRailLength) {
		this.endNode = endNode;
		this.rail = rail;
		this.relativeAngleDeg = relativeAngleDeg;
		this.speedLimit = speedLimit;
		this.firstRailLength = firstRailLength;
	}
}
