package mtr.packet;

import mtr.Registry;
import mtr.data.RailwayData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.UUID;

public final class DataUpdateBroadcast {

	private DataUpdateBroadcast() {
	}

	public static void broadcastDataUpdate(Level world, ResourceLocation packetId, FriendlyByteBuf payload, UUID exceptUuid) {
		if (world == null || packetId == null || payload == null) {
			return;
		}

		for (final Player worldPlayer : world.players()) {
			if (exceptUuid != null && worldPlayer.getUUID().equals(exceptUuid)) {
				continue;
			}
			Registry.sendToPlayer((ServerPlayer) worldPlayer, packetId, payload);
		}

		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			railwayData.dataCache.sync();
			updateExternalMaps(world, railwayData, packetId);
		}
	}

	public static void updateExternalMaps(Level world, RailwayData railwayData, ResourceLocation packetId) {
		if (world == null || railwayData == null || !affectsMapPlugins(packetId)) {
			return;
		}

		try {
			UpdateDynmap.updateDynmap(world, railwayData);
		} catch (NoClassDefFoundError | Exception ignored) {
		}
		try {
			UpdateBlueMap.updateBlueMap(world, railwayData);
		} catch (NoClassDefFoundError | Exception ignored) {
		}
		try {
			UpdateSquaremap.updateSquaremap(world, railwayData);
		} catch (NoClassDefFoundError | Exception ignored) {
		}
	}

	public static boolean affectsMapPlugins(ResourceLocation packetId) {
		return packetId != null && (packetId.equals(IPacket.PACKET_UPDATE_STATION) || packetId.equals(IPacket.PACKET_DELETE_STATION)
				|| packetId.equals(IPacket.PACKET_UPDATE_DEPOT) || packetId.equals(IPacket.PACKET_DELETE_DEPOT));
	}
}
