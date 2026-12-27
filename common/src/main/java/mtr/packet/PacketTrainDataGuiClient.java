package mtr.packet;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import mtr.Keys;
import mtr.RegistryClient;
import mtr.block.BlockTrainAnnouncer;
import mtr.block.BlockTrainScheduleSensor;
import mtr.block.BlockTrainSensorBase;
import mtr.client.ClientData;
import mtr.client.IDrawing;
import mtr.client.NetworkAudioPlayer;
import mtr.client.ShuntClient;
import mtr.client.TrainDispatchClient;
import mtr.data.Depot;
import mtr.data.EnumHelper;
import mtr.data.LiftClient;
import mtr.data.NameColorDataBase;
import mtr.data.Rail;
import mtr.data.RailwayData;
import mtr.data.SerializedDataBase;
import mtr.data.Siding;
import mtr.data.Train;
import mtr.data.TrainDispatchState;
import mtr.data.TransportMode;
import mtr.dispatch.TrainDispatchAction;
import mtr.dispatch.TrainDispatchProtocol;
import mtr.dispatch.TrainDispatchStatus;
import mtr.mappings.RegistryUtilities;
import mtr.mappings.Text;
import mtr.mappings.UtilitiesClient;
import mtr.screen.ArrivalProjectorConfigScreen;
import mtr.screen.DashboardScreen;
import mtr.screen.LiftCustomizationScreen;
import mtr.screen.LiftTrackFloorScreen;
import mtr.screen.PIDSConfigScreen;
import mtr.screen.RailwaySignScreen;
import mtr.screen.ResourcePackCreatorScreen;
import mtr.screen.TicketMachineScreen;
import mtr.screen.TrainAnnouncerScreen;
import mtr.screen.TrainBasicSensorScreen;
import mtr.screen.TrainScheduleSensorScreen;
import mtr.screen.TrainSensorScreenBase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

public class PacketTrainDataGuiClient extends PacketTrainDataBase {

	private static final Map<Integer, ByteBuf> TEMP_PACKETS_RECEIVER = new HashMap<>();
	private static long tempPacketId = 0;
	private static int expectedSize = 0;

	public static void openVersionCheckS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final String version = packet.readUtf();
		minecraftClient.execute(() -> {
			if (!Keys.MOD_VERSION.split("-hotfix-")[0].equals(version)) {
				final ClientPacketListener connection = minecraftClient.getConnection();
				if (connection != null) {
					final int widthDifference1 = minecraftClient.font.width(Text.translatable("gui.mtr.mismatched_versions_your_version")) - minecraftClient.font.width(Text.translatable("gui.mtr.mismatched_versions_server_version"));
					final int widthDifference2 = minecraftClient.font.width(Keys.MOD_VERSION) - minecraftClient.font.width(version);
					final int spaceWidth = minecraftClient.font.width(" ");

					final StringBuilder text = new StringBuilder();
					for (int i = 0; i < -widthDifference1 / spaceWidth; i++) {
						text.append(" ");
					}
					text.append(Text.translatable("gui.mtr.mismatched_versions_your_version", Keys.MOD_VERSION).getString());
					for (int i = 0; i < -widthDifference2 / spaceWidth; i++) {
						text.append(" ");
					}
					text.append("\n");
					for (int i = 0; i < widthDifference1 / spaceWidth; i++) {
						text.append(" ");
					}
					text.append(Text.translatable("gui.mtr.mismatched_versions_server_version", version).getString());
					for (int i = 0; i < widthDifference2 / spaceWidth; i++) {
						text.append(" ");
					}
					text.append("\n\n");

					connection.getConnection().disconnect(Text.literal(text.toString()).append(Text.translatable("gui.mtr.mismatched_versions")));
				}
			}
		});
	}

	public static void openDashboardScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final TransportMode transportMode = EnumHelper.valueOf(TransportMode.TRAIN, packet.readUtf());
		final boolean useTimeAndWindSync = packet.readBoolean();
		openDashboardScreen(transportMode, useTimeAndWindSync);
	}

	public static void openDashboardScreen(TransportMode transportMode, boolean useTimeAndWindSync) {
		final Minecraft minecraft = Minecraft.getInstance();
		minecraft.execute(() -> {
			if (!(minecraft.screen instanceof DashboardScreen)) {
				UtilitiesClient.setScreen(minecraft, new DashboardScreen(transportMode, useTimeAndWindSync));
			}
		});
	}

	public static void receiveRedstoneDoorControlS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final boolean redstoneDoorControl = packet.readBoolean();
		minecraftClient.execute(() -> ClientData.REDSTONE_DOOR_CONTROL = redstoneDoorControl);
	}

	public static void openRailwaySignScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof RailwaySignScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new RailwaySignScreen(pos));
			}
		});
	}

	public static void openTrainSensorScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		minecraftClient.execute(() -> {
			if (minecraftClient.level != null && !(minecraftClient.screen instanceof TrainSensorScreenBase)) {
				final BlockEntity entity = minecraftClient.level.getBlockEntity(pos);
				if (entity instanceof BlockTrainAnnouncer.TileEntityTrainAnnouncer) {
					UtilitiesClient.setScreen(minecraftClient, new TrainAnnouncerScreen(pos));
				} else if (entity instanceof BlockTrainScheduleSensor.TileEntityTrainScheduleSensor) {
					UtilitiesClient.setScreen(minecraftClient, new TrainScheduleSensorScreen(pos));
				} else if (entity instanceof BlockTrainSensorBase.TileEntityTrainSensorBase) {
					UtilitiesClient.setScreen(minecraftClient, new TrainBasicSensorScreen(pos));
				}
			}
		});
	}

	public static void openLiftTrackFloorS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof LiftTrackFloorScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new LiftTrackFloorScreen(pos));
			}
		});
	}

	public static void openLiftCustomizationS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long id = packet.readLong();
		minecraftClient.execute(() -> {
			final LiftClient lift = ClientData.DATA_CACHE.liftsClientIdMap.get(id);
			if (!(minecraftClient.screen instanceof LiftCustomizationScreen) && lift != null) {
				UtilitiesClient.setScreen(minecraftClient, new LiftCustomizationScreen(lift));
			}
		});
	}

	public static void openTicketMachineScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final int balance = packet.readInt();
		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof TicketMachineScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new TicketMachineScreen(balance));
			}
		});
	}

	public static void openPIDSConfigScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos1 = packet.readBlockPos();
		final BlockPos pos2 = packet.readBlockPos();
		final int maxArrivals = packet.readInt();
		final int linesPerArrival = packet.readInt();
		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof PIDSConfigScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new PIDSConfigScreen(pos1, pos2, maxArrivals, linesPerArrival));
			}
		});
	}

	public static void openArrivalProjectorConfigScreenS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();

		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof ArrivalProjectorConfigScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new ArrivalProjectorConfigScreen(pos));
			}
		});
	}

	public static void openResourcePackCreatorScreen(Minecraft minecraftClient) {
		minecraftClient.execute(() -> {
			if (!(minecraftClient.screen instanceof ResourcePackCreatorScreen)) {
				UtilitiesClient.setScreen(minecraftClient, new ResourcePackCreatorScreen());
			}
		});
	}

	public static void announceS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final String message = packet.readUtf();
		final String soundIdString = packet.readUtf();
		minecraftClient.execute(() -> {
			System.out.println("[MTR-NetworkAudio] announce received: '" + soundIdString + "'");
			IDrawing.narrateOrAnnounce(message);
			final ClientLevel world = minecraftClient.level;
			final LocalPlayer player = minecraftClient.player;
			if (soundIdString.isEmpty() || world == null || player == null) {
				return;
			}

			if (isNetworkAudioUrl(soundIdString)) {
				NetworkAudioPlayer.playAsync(soundIdString, getNetworkAudioStatusCallback(minecraftClient));
			} else if (soundIdString.startsWith("mtr_server_audio:")) {
				final String serverFileName = soundIdString.substring("mtr_server_audio:".length()).trim();
				if (!serverFileName.isEmpty()) {
					NetworkAudioPlayer.playServerFile(serverFileName, getNetworkAudioStatusCallback(minecraftClient));
				}
			} else {
				world.playLocalSound(player.blockPosition(),
						RegistryUtilities.createSoundEvent(new ResourceLocation(soundIdString)),
						SoundSource.BLOCKS, 1000000, 1, false);
			}
		});
	}

	private static NetworkAudioPlayer.StatusCallback getNetworkAudioStatusCallback(Minecraft minecraftClient) {
		return (status, statusMessage) -> minecraftClient.execute(() -> {
			if (minecraftClient.player != null && statusMessage != null) {
				minecraftClient.player.displayClientMessage(statusMessage, true);
			}
		});
	}

	public static void receiveServerAudioChunkS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final String fileName = packet.readUtf(255);
		final int requestId = packet.readInt();
		final boolean success = packet.readBoolean();
		final int errorCode = packet.readInt();
		final int totalSize = packet.readInt();
		final boolean last = packet.readBoolean();
		final byte[] chunkData = new byte[packet.readableBytes()];
		packet.readBytes(chunkData);
		NetworkAudioPlayer.receiveServerAudioChunk(fileName, requestId, success, errorCode, totalSize, chunkData, last);
	}

	private static boolean isNetworkAudioUrl(String soundIdString) {
		final String lowerCaseUrl = soundIdString.trim().toLowerCase(Locale.ROOT);
		return lowerCaseUrl.startsWith("http://") || lowerCaseUrl.startsWith("https://");
	}

	public static void createRailS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final TransportMode transportMode = EnumHelper.valueOf(TransportMode.TRAIN, packet.readUtf());
		final BlockPos pos1 = packet.readBlockPos();
		final BlockPos pos2 = packet.readBlockPos();
		final Rail rail1 = new Rail(packet);
		final Rail rail2 = new Rail(packet);
		final long savedRailId = packet.readLong();
		minecraftClient.execute(() -> {
			RailwayData.addRail(ClientData.RAILS, ClientData.PLATFORMS, ClientData.SIDINGS, transportMode, pos1, pos2, rail1, 0);
			RailwayData.addRail(ClientData.RAILS, ClientData.PLATFORMS, ClientData.SIDINGS, transportMode, pos2, pos1, rail2, savedRailId);
		});
	}

	public static void createSignalS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long id = packet.readLong();
		final DyeColor dyeColor = DyeColor.values()[packet.readInt()];
		final UUID rail = packet.readUUID();
		minecraftClient.execute(() -> ClientData.SIGNAL_BLOCKS.add(id, dyeColor, rail));
	}

	public static void removeNodeS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		minecraftClient.execute(() -> RailwayData.removeNode(null, ClientData.RAILS, pos));
	}

	public static void removeLiftFloorTrackS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		minecraftClient.execute(() -> RailwayData.removeLiftFloorTrack(null, ClientData.LIFTS, pos));
	}

	public static void removeRailConnectionS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final BlockPos pos1 = packet.readBlockPos();
		final BlockPos pos2 = packet.readBlockPos();
		minecraftClient.execute(() -> RailwayData.removeRailConnection(null, ClientData.RAILS, pos1, pos2));
	}

	public static void removeSignalsS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long removeCount = packet.readInt();
		final List<Long> ids = new ArrayList<>();
		final List<DyeColor> colors = new ArrayList<>();
		final List<UUID> rails = new ArrayList<>();
		for (int i = 0; i < removeCount; i++) {
			ids.add(packet.readLong());
			colors.add(DyeColor.values()[packet.readInt()]);
			rails.add(packet.readUUID());
		}
		minecraftClient.execute(() -> {
			for (int i = 0; i < removeCount; i++) {
				ClientData.SIGNAL_BLOCKS.remove(ids.get(i), colors.get(i), rails.get(i));
			}
		});
	}

	public static void receiveChunk(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long id = packet.readLong();
		final int chunk = packet.readInt();
		final boolean complete = packet.readBoolean();

		if (tempPacketId != id) {
			TEMP_PACKETS_RECEIVER.clear();
			tempPacketId = id;
			expectedSize = Integer.MAX_VALUE;
		}

		if (complete) {
			expectedSize = chunk + 1;
		}

		TEMP_PACKETS_RECEIVER.put(chunk, packet.readBytes(packet.readableBytes()));

		if (TEMP_PACKETS_RECEIVER.size() == expectedSize) {
			final FriendlyByteBuf newPacket = new FriendlyByteBuf(Unpooled.buffer());
			for (int i = 0; i < expectedSize; i++) {
				newPacket.writeBytes(TEMP_PACKETS_RECEIVER.get(i));
			}
			TEMP_PACKETS_RECEIVER.clear();

			try {
				minecraftClient.execute(() -> ClientData.receivePacket(newPacket));
			} catch (Exception e) {
				e.printStackTrace();
			}
		}
	}

	public static <T extends NameColorDataBase> void receiveUpdateOrDeleteS2C(Minecraft minecraftClient, FriendlyByteBuf packet, Set<T> dataSet, Map<Long, T> cacheMap, BiFunction<Long, TransportMode, T> createDataWithId, boolean isDelete) {
		final PacketCallback packetCallback = (updatePacket, fullPacket) -> {
			ClientData.DATA_CACHE.sync();
			ClientData.DATA_CACHE.refreshDynamicResources();
		};
		if (isDelete) {
			deleteData(dataSet, cacheMap, minecraftClient, packet, packetCallback, null);
		} else {
			updateData(dataSet, cacheMap, minecraftClient, packet, packetCallback, createDataWithId, null);
		}
	}

	public static void sendUpdate(ResourceLocation packetId, FriendlyByteBuf packet) {
		RegistryClient.sendToServer(packetId, packet);
		ClientData.DATA_CACHE.sync();
		ClientData.DATA_CACHE.refreshDynamicResources();
	}

	public static void sendDeleteData(ResourceLocation packetId, long id) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(id);
		sendUpdate(packetId, packet);
	}

	public static void sendTrainSensorC2S(BlockPos pos, Set<Long> filterRouteIds, boolean stoppedOnly, boolean movingOnly, int number, String... strings) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		packet.writeInt(filterRouteIds.size());
		filterRouteIds.forEach(packet::writeLong);
		packet.writeBoolean(stoppedOnly);
		packet.writeBoolean(movingOnly);
		packet.writeInt(number);
		packet.writeInt(strings.length);
		for (final String string : strings) {
			packet.writeUtf(string);
		}
		RegistryClient.sendToServer(PACKET_UPDATE_TRAIN_SENSOR, packet);
	}

	public static void sendLiftTrackFloorC2S(BlockPos pos, String floorNumber, String floorDescription, boolean shouldDing) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		packet.writeUtf(floorNumber);
		packet.writeUtf(floorDescription);
		packet.writeBoolean(shouldDing);
		RegistryClient.sendToServer(PACKET_UPDATE_LIFT_TRACK_FLOOR, packet);
	}

	public static void generatePathS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long depotId = packet.readLong();
		final int reason = packet.readInt();
		final int successfulSegments = packet.readInt();
		final int totalSegments = packet.readInt();
		final String sidingName = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
		minecraftClient.execute(() -> {
			final Depot depot = ClientData.DATA_CACHE.depotIdMap.get(depotId);
			if (depot != null) {
				depot.clientPathGenerationReason = reason;
				depot.clientPathGenerationSuccessfulSegments = successfulSegments;
				depot.clientPathGenerationTotalSegments = totalSegments;
				depot.clientPathGenerationSiding = sidingName;
			}
		});
	}

	public static void generatePathC2S(long sidingId) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(sidingId);
		RegistryClient.sendToServer(PACKET_GENERATE_PATH, packet);
	}

	public static void clearTrainsC2S(long depotId, Collection<Siding> sidings) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(depotId);
		packet.writeInt(sidings.size());
		sidings.forEach(siding -> packet.writeLong(siding.id));
		RegistryClient.sendToServer(PACKET_CLEAR_TRAINS, packet);
	}

	public static void sendUpdateEntitySeatPassengerPosition(double x, double y, double z) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeDouble(x);
		packet.writeDouble(y);
		packet.writeDouble(z);
		RegistryClient.sendToServer(PACKET_UPDATE_ENTITY_SEAT_POSITION, packet);
	}

	public static void sendSignIdsC2S(BlockPos signPos, Set<Long> selectedIds, String[] signIds) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(signPos);
		packet.writeInt(selectedIds.size());
		selectedIds.forEach(packet::writeLong);
		packet.writeInt(signIds.length);
		for (final String signType : signIds) {
			packet.writeUtf(signType == null ? "" : signType);
		}
		RegistryClient.sendToServer(PACKET_SIGN_TYPES, packet);
	}

	public static void sendDriveTrainC2S(boolean pressingAccelerate, boolean pressingBrake, boolean pressingDoors) {
		if (Train.isHoldingKey(Minecraft.getInstance().player) && (pressingAccelerate || pressingBrake || pressingDoors)) {
			final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
			packet.writeBoolean(pressingAccelerate);
			packet.writeBoolean(pressingBrake);
			packet.writeBoolean(pressingDoors);
			RegistryClient.sendToServer(PACKET_DRIVE_TRAIN, packet);
		}
	}

	public static void sendHornC2S(boolean start, float maxSeconds) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBoolean(start);
		packet.writeFloat(maxSeconds);
		RegistryClient.sendToServer(PACKET_TRAIN_HORN, packet);
	}

	public static void sendShuntActionC2S(long trainId, int action) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeByte(action);
		RegistryClient.sendToServer(PACKET_SHUNT_ACTION, packet);
	}

	public static void sendShuntSelectC2S(long trainId, int requestId, int option) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeInt(requestId);
		packet.writeByte(option);
		RegistryClient.sendToServer(PACKET_SHUNT_SELECT, packet);
	}

	/**
	 * Sends a hold/release intent. The server decides whether it is allowed and returns the current
	 * revision through {@code PACKET_TRAIN_DISPATCH_RESULT}.
	 *
	 * @return the request id, useful for correlating the result in a future in-game UI
	 */
	public static long sendTrainHoldC2S(long trainId, boolean hold, long expectedRevision) {
		final long requestId = TrainDispatchClient.nextRequestId();
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeByte(TrainDispatchProtocol.VERSION);
		packet.writeLong(requestId);
		packet.writeLong(trainId);
		packet.writeBoolean(hold);
		packet.writeLong(expectedRevision);
		RegistryClient.sendToServer(PACKET_TRAIN_HOLD, packet);
		return requestId;
	}

	/**
	 * Sends an emergency-stop or resume intent.
	 *
	 * @return the request id, or 0 when the action is not a dispatch-packet action
	 */
	public static long sendTrainDispatchC2S(long trainId, TrainDispatchAction action, long expectedRevision) {
		final byte actionId = TrainDispatchProtocol.actionToByte(action);
		if (actionId == 0) {
			return 0;
		}
		final long requestId = TrainDispatchClient.nextRequestId();
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeByte(TrainDispatchProtocol.VERSION);
		packet.writeLong(requestId);
		packet.writeLong(trainId);
		packet.writeByte(actionId);
		packet.writeLong(expectedRevision);
		RegistryClient.sendToServer(PACKET_TRAIN_DISPATCH, packet);
		return requestId;
	}

	public static void receiveTrainDispatchResultS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		try {
			final byte version = packet.readByte();
			final long requestId = packet.readLong();
			final long trainId = packet.readLong();
			final int status = packet.readUnsignedByte();
			final long revision = packet.readLong();
			final int phase = packet.readUnsignedByte();
			final boolean hold = packet.readBoolean();
			final long atMillis = packet.readLong();
			if (version != TrainDispatchProtocol.VERSION) {
				return;
			}
			minecraftClient.execute(() -> TrainDispatchClient.onResult(requestId, TrainDispatchProtocol.statusFromByte(status), trainId, revision,
					TrainDispatchProtocol.phaseFromByte(phase), hold, atMillis));
		} catch (Exception e) {
			System.out.println("[MTR-Dispatch] Could not read a dispatch result: " + e);
		}
	}

	public static void receiveTrainDispatchStateS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		try {
			final byte version = packet.readByte();
			if (version != TrainDispatchProtocol.VERSION) {
				return;
			}
			final int count = packet.readInt();
			if (count < 0 || count > 4096) {
				return;
			}
			final List<TrainDispatchClient.Snapshot> snapshots = new ArrayList<>(count);
			for (int i = 0; i < count; i++) {
				snapshots.add(new TrainDispatchClient.Snapshot(
						packet.readLong(),
						packet.readLong(),
						TrainDispatchProtocol.phaseFromByte(packet.readUnsignedByte()),
						packet.readBoolean(),
						packet.readBoolean(),
						packet.readBoolean(),
						packet.readBoolean(),
						packet.readDouble(),
						packet.readInt()
				));
			}
			minecraftClient.execute(() -> TrainDispatchClient.onSnapshot(snapshots));
		} catch (Exception e) {
			System.out.println("[MTR-Dispatch] Could not read a dispatch state snapshot: " + e);
		}
	}

	public static void receiveShuntJunctionS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long trainId = packet.readLong();
		final int requestId = packet.readInt();
		final long junctionPos = packet.readLong();
		final int optionCount = packet.readInt();
		final float[] angles = new float[optionCount];
		final int[] speedLimits = new int[optionCount];
		final float[] lengths = new float[optionCount];
		for (int i = 0; i < optionCount; i++) {
			angles[i] = packet.readFloat();
			speedLimits[i] = packet.readInt();
			lengths[i] = packet.readFloat();
		}
		final float distance = packet.readFloat();
		final int defaultIndex = packet.readInt();
		minecraftClient.execute(() -> ShuntClient.onJunction(trainId, requestId, junctionPos, angles, speedLimits, lengths, distance, defaultIndex));
	}

	public static void receiveShuntClearS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long trainId = packet.readLong();
		final int requestId = packet.readInt();
		final int reason = packet.readUnsignedByte();
		final int chosenIndex = packet.readByte();
		minecraftClient.execute(() -> ShuntClient.onClear(trainId, requestId, reason, chosenIndex));
	}

	public static void receiveShuntStatusS2C(Minecraft minecraftClient, FriendlyByteBuf packet) {
		final long trainId = packet.readLong();
		final int state = packet.readUnsignedByte();
		final int reason = packet.readUnsignedByte();
		final int arg = packet.readInt();
		minecraftClient.execute(() -> ShuntClient.onStatus(trainId, state, reason, arg));
	}

	public static void sendPressLiftButtonC2S(long id, int floor) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(id);
		packet.writeInt(floor);
		RegistryClient.sendToServer(PACKET_PRESS_LIFT_BUTTON, packet);
	}

	public static void addBalanceC2S(int addAmount, int emeralds) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeInt(addAmount);
		packet.writeInt(emeralds);
		RegistryClient.sendToServer(PACKET_ADD_BALANCE, packet);
	}

	public static void sendPIDSConfigC2S(BlockPos pos1, BlockPos pos2, String[] messages, boolean[] hideArrival, Set<Long> filterPlatformIds, int displayPage) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos1);
		packet.writeBlockPos(pos2);
		packet.writeInt(messages.length);
		for (String message : messages) {
			packet.writeUtf(message);
		}
		packet.writeInt(hideArrival.length);
		for (boolean b : hideArrival) {
			packet.writeBoolean(b);
		}
		packet.writeInt(filterPlatformIds.size());
		filterPlatformIds.forEach(packet::writeLong);
		packet.writeInt(displayPage);
		RegistryClient.sendToServer(PACKET_PIDS_UPDATE, packet);
	}

	public static void sendArrivalProjectorConfigC2S(BlockPos pos, Set<Long> filterPlatformIds, int displayPage) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		packet.writeInt(filterPlatformIds.size());
		filterPlatformIds.forEach(packet::writeLong);
		packet.writeInt(displayPage);
		RegistryClient.sendToServer(PACKET_ARRIVAL_PROJECTOR_UPDATE, packet);
	}

	public static void sendUseTimeAndWindSyncC2S(boolean useTimeAndWindSync) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBoolean(useTimeAndWindSync);
		RegistryClient.sendToServer(PACKET_USE_TIME_AND_WIND_SYNC, packet);
	}

	public static void sendRedstoneDoorControlC2S(boolean redstoneDoorControl) {
		ClientData.REDSTONE_DOOR_CONTROL = redstoneDoorControl;
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBoolean(redstoneDoorControl);
		RegistryClient.sendToServer(PACKET_REDSTONE_DOOR_CONTROL, packet);
	}
}
