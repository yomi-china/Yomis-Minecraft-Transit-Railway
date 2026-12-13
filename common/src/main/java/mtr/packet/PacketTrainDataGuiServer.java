package mtr.packet;

import io.netty.buffer.Unpooled;
import mtr.Keys;
import mtr.Registry;
import mtr.block.BlockArrivalProjectorBase;
import mtr.block.BlockLiftTrackFloor;
import mtr.block.BlockRailwaySign;
import mtr.block.BlockRouteSignBase;
import mtr.block.BlockTrainSensorBase;
import mtr.data.Depot;
import mtr.data.IPIDS;
import mtr.data.Lift;
import mtr.data.LiftServer;
import mtr.data.NameColorDataBase;
import mtr.data.Platform;
import mtr.data.Rail;
import mtr.data.RailwayData;
import mtr.data.RailwayDataLoggingModule;
import mtr.data.Route;
import mtr.data.SerializedDataBase;
import mtr.data.Siding;
import mtr.data.SignalBlocks;
import mtr.data.Station;
import mtr.data.TicketSystem;
import mtr.data.TrainDispatchState;
import mtr.data.TransportMode;
import mtr.dispatch.TrainDispatchAction;
import mtr.dispatch.TrainDispatchProtocol;
import mtr.dispatch.TrainDispatchResult;
import mtr.dispatch.TrainDispatchService;
import mtr.dispatch.TrainDispatchStatus;
import mtr.mappings.BlockEntityMapper;
import mtr.mappings.Utilities;
import mtr.shunt.ShuntJunction;
import mtr.shunt.ShuntOption;
import mtr.webdashboard.WebDashboardPermissions;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.scores.Score;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

public class PacketTrainDataGuiServer extends PacketTrainDataBase {

	private static final int PACKET_CHUNK_SIZE = (int) Math.pow(2, 14); // 16384

	private static final ExecutorService AUDIO_IO_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
		final Thread thread = new Thread(r, "MTR-ServerAudio");
		thread.setDaemon(true);
		return thread;
	});
	private static final Map<UUID, Long> LAST_SERVER_AUDIO_REQUEST_MILLIS = new ConcurrentHashMap<>();
	private static final long SERVER_AUDIO_REQUEST_COOLDOWN_MS = 5000;
	private static final int SERVER_AUDIO_MAX_FILE_SIZE = 16 * 1024 * 1024;
	private static final int SERVER_AUDIO_CHUNK_SIZE = 16384;
	private static final String SERVER_AUDIO_DIRECTORY_NAME = "mtr_server_audio";

	public static void versionCheckS2C(ServerPlayer player) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeUtf(Keys.MOD_VERSION.split("-hotfix-")[0]);
		Registry.sendToPlayer(player, PACKET_VERSION_CHECK, packet);
	}

	public static void openDashboardScreenS2C(ServerPlayer player, TransportMode transportMode, boolean useTimeAndWindSync) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeUtf(transportMode.toString());
		packet.writeBoolean(useTimeAndWindSync);
		Registry.sendToPlayer(player, PACKET_OPEN_DASHBOARD_SCREEN, packet);
	}

	public static void updateRedstoneDoorControlS2C(ServerPlayer player, boolean redstoneDoorControl) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBoolean(redstoneDoorControl);
		Registry.sendToPlayer(player, PACKET_REDSTONE_DOOR_CONTROL_SYNC, packet);
	}

	public static void openRailwaySignScreenS2C(ServerPlayer player, BlockPos signPos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(signPos);
		Registry.sendToPlayer(player, PACKET_OPEN_RAILWAY_SIGN_SCREEN, packet);
	}

	public static void openTicketMachineScreenS2C(Level world, ServerPlayer player) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeInt(TicketSystem.getPlayerScore(world, player, TicketSystem.BALANCE_OBJECTIVE).getScore());
		Registry.sendToPlayer(player, PACKET_OPEN_TICKET_MACHINE_SCREEN, packet);
	}

	public static void openTrainSensorScreenS2C(ServerPlayer player, BlockPos blockPos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(blockPos);
		Registry.sendToPlayer(player, PACKET_OPEN_TRAIN_SENSOR_SCREEN, packet);
	}

	public static void openLiftTrackFloorScreenS2C(ServerPlayer player, BlockPos blockPos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(blockPos);
		Registry.sendToPlayer(player, PACKET_OPEN_LIFT_TRACK_FLOOR_SCREEN, packet);
	}

	public static void openLiftCustomizationScreenS2C(ServerPlayer player, long id) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(id);
		Registry.sendToPlayer(player, PACKET_OPEN_LIFT_CUSTOMIZATION_SCREEN, packet);
	}

	public static void openPIDSConfigScreenS2C(ServerPlayer player, BlockPos pos1, BlockPos pos2, int maxArrivals, int linesPerArrival) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos1);
		packet.writeBlockPos(pos2);
		packet.writeInt(maxArrivals);
		packet.writeInt(linesPerArrival);
		Registry.sendToPlayer(player, PACKET_OPEN_PIDS_CONFIG_SCREEN, packet);
	}

	public static void openArrivalProjectorConfigScreenS2C(ServerPlayer player, BlockPos pos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		Registry.sendToPlayer(player, PACKET_OPEN_ARRIVAL_PROJECTOR_CONFIG_SCREEN, packet);
	}

	public static void openResourcePackCreatorScreenS2C(ServerPlayer player) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		Registry.sendToPlayer(player, PACKET_OPEN_RESOURCE_PACK_CREATOR_SCREEN, packet);
	}

	public static void announceS2C(ServerPlayer player, String message, String soundIdString) {
		System.out.println("[MTR-ServerAudio] announce sent to " + player.getName().getString() + ": '" + soundIdString + "'");
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeUtf(message);
		packet.writeUtf(soundIdString == null ? "" : soundIdString);
		Registry.sendToPlayer(player, PACKET_ANNOUNCE, packet);
	}

	public static void receiveServerAudioRequestC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final String fileName = packet.readUtf(255);
		final int requestId = packet.readInt();
		final long currentMillis = System.currentTimeMillis();
		final Long lastRequestMillis = LAST_SERVER_AUDIO_REQUEST_MILLIS.get(player.getUUID());
		if (lastRequestMillis != null && currentMillis - lastRequestMillis < SERVER_AUDIO_REQUEST_COOLDOWN_MS) {
			return;
		}
		LAST_SERVER_AUDIO_REQUEST_MILLIS.put(player.getUUID(), currentMillis);
		if (LAST_SERVER_AUDIO_REQUEST_MILLIS.size() > 100) {
			LAST_SERVER_AUDIO_REQUEST_MILLIS.entrySet().removeIf(entry -> currentMillis - entry.getValue() > 60000);
		}

		System.out.println("[MTR-ServerAudio] request from " + player.getName().getString() + ": " + fileName + " (request " + requestId + ")");

		if (!isValidServerAudioFileName(fileName)) {
			sendServerAudioError(player, fileName, requestId, 2);
			return;
		}

		AUDIO_IO_EXECUTOR.submit(() -> {
			try {
				final Path audioDirectory = minecraftServer.getServerDirectory().toPath().resolve(SERVER_AUDIO_DIRECTORY_NAME);
				if (!Files.isDirectory(audioDirectory)) {
					try {
						Files.createDirectories(audioDirectory);
						System.out.println("[MTR-ServerAudio] created directory: " + audioDirectory);
					} catch (IOException e) {
						System.out.println("[MTR-ServerAudio] failed to create directory " + audioDirectory + ": " + e.getMessage());
						sendServerAudioError(player, fileName, requestId, 3);
						return;
					}
				}
				final Path filePath = audioDirectory.resolve(fileName).normalize();
				if (!filePath.startsWith(audioDirectory) || !Files.isRegularFile(filePath)) {
					sendServerAudioError(player, fileName, requestId, 0);
					return;
				}
				final Path realAudioDirectory = audioDirectory.toRealPath();
				final Path realFilePath = filePath.toRealPath();
				if (!realFilePath.startsWith(realAudioDirectory)) {
					sendServerAudioError(player, fileName, requestId, 2);
					return;
				}
				final long fileSize = Files.size(realFilePath);
				if (fileSize <= 0 || fileSize > SERVER_AUDIO_MAX_FILE_SIZE) {
					sendServerAudioError(player, fileName, requestId, 1);
					return;
				}
				System.out.println("[MTR-ServerAudio] serving " + fileName + " (" + fileSize + " bytes) to " + player.getName().getString());
				final byte[] data = Files.readAllBytes(realFilePath);
				sendServerAudioChunks(player, fileName, requestId, data);
			} catch (Exception e) {
				System.out.println("[MTR-ServerAudio] failed to serve " + fileName + " to " + player.getName().getString() + ": " + e.getMessage());
				sendServerAudioError(player, fileName, requestId, 3);
			}
		});
	}

	private static void sendServerAudioChunks(ServerPlayer player, String fileName, int requestId, byte[] data) {
		int index = 0;
		int offset = 0;
		while (offset < data.length) {
			final int length = Math.min(SERVER_AUDIO_CHUNK_SIZE, data.length - offset);
			final boolean last = offset + length >= data.length;
			final FriendlyByteBuf chunkPacket = new FriendlyByteBuf(Unpooled.buffer());
			chunkPacket.writeUtf(fileName);
			chunkPacket.writeInt(requestId);
			chunkPacket.writeBoolean(true);
			chunkPacket.writeInt(0);
			chunkPacket.writeInt(data.length);
			chunkPacket.writeBoolean(last);
			chunkPacket.writeBytes(data, offset, length);
			try {
				Registry.sendToPlayer(player, PACKET_SERVER_AUDIO_CHUNK, chunkPacket);
			} catch (Exception e) {
				System.out.println("[MTR-ServerAudio] failed to send chunk to " + player.getName().getString() + ": " + e.getMessage());
				return;
			}
			offset += length;
			index++;
			if (!last && (index % 8 == 0)) {
				try {
					Thread.sleep(1);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
		System.out.println("[MTR-ServerAudio] sent " + fileName + " (" + data.length + " bytes, " + (index + 1) + " chunks) to " + player.getName().getString());
	}

	private static void sendServerAudioError(ServerPlayer player, String fileName, int requestId, int errorCode) {
		final FriendlyByteBuf errorPacket = new FriendlyByteBuf(Unpooled.buffer());
		errorPacket.writeUtf(fileName);
		errorPacket.writeInt(requestId);
		errorPacket.writeBoolean(false);
		errorPacket.writeInt(errorCode);
		errorPacket.writeInt(0);
		errorPacket.writeBoolean(true);
		try {
			Registry.sendToPlayer(player, PACKET_SERVER_AUDIO_CHUNK, errorPacket);
		} catch (Exception ignored) {
		}
	}

	private static boolean isValidServerAudioFileName(String fileName) {
		return !fileName.isEmpty() && fileName.length() <= 255 && fileName.matches("[A-Za-z0-9._-]+") && !fileName.startsWith(".") && !fileName.contains("..");
	}

	public static void createRailS2C(Level world, TransportMode transportMode, BlockPos pos1, BlockPos pos2, Rail rail1, Rail rail2, long savedRailId) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeUtf(transportMode.toString());
		packet.writeBlockPos(pos1);
		packet.writeBlockPos(pos2);
		rail1.writePacket(packet);
		rail2.writePacket(packet);
		packet.writeLong(savedRailId);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_CREATE_RAIL, packet));
	}

	public static void createSignalS2C(Level world, long id, DyeColor dyeColor, UUID rail) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(id);
		packet.writeInt(dyeColor.ordinal());
		packet.writeUUID(rail);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_CREATE_SIGNAL, packet));
	}

	public static void updateRailActionsS2C(Level world, List<Rail.RailActions> railActions) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeInt(railActions.size());
		railActions.forEach(railAction -> railAction.writePacket(packet));
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_UPDATE_RAIL_ACTIONS, packet));
	}

	public static void removeNodeS2C(Level world, BlockPos pos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_REMOVE_NODE, packet));
	}

	public static void removeLiftFloorTrackS2C(Level world, BlockPos pos) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_REMOVE_LIFT_FLOOR_TRACK, packet));
	}

	public static void removeRailConnectionS2C(Level world, BlockPos pos1, BlockPos pos2) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeBlockPos(pos1);
		packet.writeBlockPos(pos2);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_REMOVE_RAIL, packet));
	}

	public static void removeSignalS2C(Level world, long id, DyeColor dyeColor, UUID rail) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeInt(1);
		packet.writeLong(id);
		packet.writeInt(dyeColor.ordinal());
		packet.writeUUID(rail);
		world.players().forEach(worldPlayer -> Registry.sendToPlayer((ServerPlayer) worldPlayer, PACKET_REMOVE_SIGNALS, packet));
	}

	public static void sendAllInChunks(ServerPlayer player, Set<Station> stations, Set<Platform> platforms, Set<Siding> sidings, Set<Route> routes, Set<Depot> depots, Set<LiftServer> lifts, SignalBlocks signalBlocks) {
		final long tempPacketId = new Random().nextLong();
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());

		serializeData(packet, stations);
		serializeData(packet, platforms);
		serializeData(packet, sidings);
		serializeData(packet, routes);
		serializeData(packet, depots);
		serializeData(packet, lifts);
		serializeData(packet, signalBlocks.signalBlocks);

		int i = 0;
		while (!sendChunk(player, packet, tempPacketId, i)) {
			i++;
		}
	}

	public static <T extends NameColorDataBase> void receiveUpdateOrDeleteC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet, ResourceLocation packetId, Function<RailwayData, Set<T>> dataSet, Function<RailwayData, Map<Long, T>> cacheMap, BiFunction<Long, TransportMode, T> createDataWithId, boolean isDelete) {
		if (RailwayData.hasNoPermission(player)) {
			return;
		}

		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData == null) {
			return;
		}

		// The broadcast, cache refresh and external-map refresh live in DataUpdateBroadcast because the web
		// dashboard's edit path needs precisely the same three things. Two copies would drift, and the
		// symptom would be an edit that looks applied to its author and invisible to everyone else.
		final PacketCallback packetCallback = createUpdatePacketCallback(world, player, packetId, railwayData);

		if (isDelete) {
			deleteData(dataSet.apply(railwayData), cacheMap.apply(railwayData), minecraftServer, packet, packetCallback, createDeletionLogger(railwayData, player));
		} else {
			updateData(dataSet.apply(railwayData), cacheMap.apply(railwayData), minecraftServer, packet, packetCallback, createDataWithId, createUpdateLogger(railwayData, player));
		}
	}

	private static PacketCallback createUpdatePacketCallback(Level world, ServerPlayer player, ResourceLocation packetId, RailwayData railwayData) {
		return (updatePacket, fullPacket) -> lambda$receiveUpdateOrDeleteC2S$9(world, player, packetId, railwayData, updatePacket, fullPacket);
	}

	private static <T extends NameColorDataBase> Consumer<T> createDeletionLogger(RailwayData railwayData, ServerPlayer player) {
		return data -> railwayData.railwayDataLoggingModule.addEvent(player, data.getClass(), data.id, data.name, RailwayDataLoggingModule.getData(data), new ArrayList<>());
	}

	private static <T extends NameColorDataBase> BiConsumer<T, List<String>> createUpdateLogger(RailwayData railwayData, ServerPlayer player) {
		return (data, oldData) -> railwayData.railwayDataLoggingModule.addEvent(player, data.getClass(), data.id, data.name, oldData, RailwayDataLoggingModule.getData(data));
	}

	private static void lambda$receiveUpdateOrDeleteC2S$9(Level world, ServerPlayer player, ResourceLocation packetId, RailwayData railwayData, FriendlyByteBuf updatePacket, FriendlyByteBuf fullPacket) {
		DataUpdateBroadcast.broadcastDataUpdate(world, packetId, fullPacket, player.getUUID());
	}

	/**
	 * Ships a path generation result to every client.
	 *
	 * @param reason             one of {@link mtr.data.Depot#PATH_REASON_SEGMENTS}, {@link mtr.data.Depot#PATH_REASON_NO_SIDING},
	 *                           {@link mtr.data.Depot#PATH_REASON_NOT_GENERATED} or {@link mtr.data.Depot#PATH_REASON_LEGACY}
	 * @param successfulSegments how many platform-to-platform segments the generation reached
	 * @param totalSegments      how many platforms the server used, so the client never has to recompute it
	 * @param sidingName         the siding that produced this result, or "" when it is not a siding-specific failure
	 */
	public static void generatePathS2C(Level world, long depotId, int reason, int successfulSegments, int totalSegments, String sidingName) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(depotId);
		packet.writeInt(reason);
		packet.writeInt(successfulSegments);
		packet.writeInt(totalSegments);
		packet.writeUtf(sidingName == null ? "" : sidingName);
		world.players().forEach(player -> Registry.sendToPlayer((ServerPlayer) player, PACKET_GENERATE_PATH, packet));
	}

	/**
	 * Kept so addons compiled against the previous build still resolve this method instead of failing with
	 * {@code NoSuchMethodError}. It can only supply the segment count, so the result is tagged as legacy and
	 * the client decides it the way it always did, from its own platform count.
	 */
	@Deprecated
	public static void generatePathS2C(Level world, long depotId, int successfulSegments) {
		generatePathS2C(world, depotId, mtr.data.Depot.PATH_REASON_LEGACY, successfulSegments, 0, "");
	}

	public static void generatePathC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			final long depotId = packet.readLong();
			minecraftServer.execute(() -> railwayData.railwayDataPathGenerationModule.generatePath(minecraftServer, depotId));
		}
	}

	public static void clearTrainsC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		if (RailwayData.hasNoPermission(player)) {
			return;
		}

		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			final long depotId = packet.readLong();
			final int sidingCount = packet.readInt();
			final Set<Long> sidingIds = new HashSet<>();
			for (int i = 0; i < sidingCount; i++) {
				sidingIds.add(packet.readLong());
			}
			minecraftServer.execute(() -> {
				final Depot depot = railwayData.dataCache.depotIdMap.get(depotId);
				if (depot != null) {
					railwayData.resetTrainDelays(depot);
				}
				sidingIds.forEach(sidingId -> {
					final Siding siding = railwayData.dataCache.sidingIdMap.get(sidingId);
					if (siding != null) {
						siding.clearTrains();
					}
				});
			});
		}
	}

	public static void receiveTrainSensorC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		final Set<Long> filterIds = new HashSet<>();
		final int filterLength = packet.readInt();
		for (int i = 0; i < filterLength; i++) {
			filterIds.add(packet.readLong());
		}
		final boolean stoppedOnly = packet.readBoolean();
		final boolean movingOnly = packet.readBoolean();
		final int number = packet.readInt();
		final int stringCount = packet.readInt();
		final String[] strings = new String[stringCount];
		for (int i = 0; i < stringCount; i++) {
			strings[i] = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
		}
		minecraftServer.execute(() -> {
			final BlockEntity entity = player.level().getBlockEntity(pos);
			if (entity instanceof BlockTrainSensorBase.TileEntityTrainSensorBase) {
				setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setData(filterIds, stoppedOnly, movingOnly, number, strings), (BlockTrainSensorBase.TileEntityTrainSensorBase) entity);
			}
		});
	}

	public static void receiveLiftTrackFloorC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		final String floorNumber = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
		final String floorDescription = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
		final boolean shouldDing = packet.readBoolean();
		minecraftServer.execute(() -> {
			final BlockEntity entity = player.level().getBlockEntity(pos);
			if (entity instanceof BlockLiftTrackFloor.TileEntityLiftTrackFloor) {
				setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setData(floorNumber, floorDescription, shouldDing), (BlockLiftTrackFloor.TileEntityLiftTrackFloor) entity);
			}
		});
	}

	public static void receiveSignIdsC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final BlockPos signPos = packet.readBlockPos();
		final int selectedIdsLength = packet.readInt();
		final Set<Long> selectedIds = new HashSet<>();
		for (int i = 0; i < selectedIdsLength; i++) {
			selectedIds.add(packet.readLong());
		}
		final int signLength = packet.readInt();
		final String[] signIds = new String[signLength];
		for (int i = 0; i < signLength; i++) {
			final String signId = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
			signIds[i] = signId.isEmpty() ? null : signId;
		}

		minecraftServer.execute(() -> {
			final BlockEntity entity = player.level().getBlockEntity(signPos);
			if (entity instanceof BlockRailwaySign.TileEntityRailwaySign) {
				setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setData(selectedIds, signIds), (BlockRailwaySign.TileEntityRailwaySign) entity);
			} else if (entity instanceof BlockRouteSignBase.TileEntityRouteSignBase) {
				final long platformId = selectedIds.isEmpty() ? 0 : (long) selectedIds.toArray()[0];
				final BlockEntity entityAbove = player.level().getBlockEntity(signPos.above());
				if (entityAbove instanceof BlockRouteSignBase.TileEntityRouteSignBase) {
					setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setPlatformId(platformId), ((BlockRouteSignBase.TileEntityRouteSignBase) entityAbove), (BlockRouteSignBase.TileEntityRouteSignBase) entity);
				} else {
					setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setPlatformId(platformId), (BlockRouteSignBase.TileEntityRouteSignBase) entity);
				}
			}
		});
	}

	public static void receiveDriveTrainC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			final boolean pressingAccelerate = packet.readBoolean();
			final boolean pressingBrake = packet.readBoolean();
			final boolean pressingDoors = packet.readBoolean();
			minecraftServer.execute(() -> railwayData.railwayDataDriveTrainModule.drive(player, pressingAccelerate, pressingBrake, pressingDoors));
		}
	}

	public static void receiveTrainHornC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final boolean start = packet.readBoolean();
		final float maxSeconds = packet.readFloat();
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			minecraftServer.execute(() -> railwayData.railwayDataDriveTrainModule.setHorn(player, start, maxSeconds));
		}
	}

	public static void hornS2C(Level world, long trainId, boolean start) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeBoolean(start);
		world.players().forEach(player -> Registry.sendToPlayer((ServerPlayer) player, PACKET_TRAIN_HORN, packet));
	}

	public static void receiveTrainHoldC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		try {
			final byte version = packet.readByte();
			final long requestId = packet.readLong();
			final long trainId = packet.readLong();
			final boolean hold = packet.readBoolean();
			final long expectedRevision = packet.readLong();

			if (version != TrainDispatchProtocol.VERSION) {
				sendDispatchResult(player, requestId, new TrainDispatchResult(TrainDispatchStatus.PROTOCOL_MISMATCH, trainId, 0,
						TrainDispatchState.Phase.NONE, false, false, "", 0, "Unsupported dispatch protocol"));
				return;
			}

			minecraftServer.execute(() -> {
				final ServerLevel level = (ServerLevel) player.level();
				if (!WebDashboardPermissions.canEdit(player)) {
					sendDispatchResult(player, requestId, new TrainDispatchResult(TrainDispatchStatus.NOT_PERMITTED, trainId, 0,
							TrainDispatchState.Phase.NONE, false, false, "", 0, "No dispatch permission"));
					return;
				}
				final TrainDispatchAction action = hold ? TrainDispatchAction.HOLD : TrainDispatchAction.RELEASE_HOLD;
				final TrainDispatchResult result = TrainDispatchService.execute(player, level, trainId, action, expectedRevision, Long.toString(requestId), false);
				sendDispatchResult(player, requestId, result);
			});
		} catch (Exception e) {
			System.out.println("[MTR-Dispatch] Could not read a train-hold request: " + e);
		}
	}

	public static void receiveTrainDispatchC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		try {
			final byte version = packet.readByte();
			final long requestId = packet.readLong();
			final long trainId = packet.readLong();
			final int actionId = packet.readUnsignedByte();
			final long expectedRevision = packet.readLong();

			if (version != TrainDispatchProtocol.VERSION) {
				sendDispatchResult(player, requestId, new TrainDispatchResult(TrainDispatchStatus.PROTOCOL_MISMATCH, trainId, 0,
						TrainDispatchState.Phase.NONE, false, false, "", 0, "Unsupported dispatch protocol"));
				return;
			}
			final TrainDispatchAction action = TrainDispatchProtocol.actionFromByte(actionId);
			if (action == null) {
				sendDispatchResult(player, requestId, new TrainDispatchResult(TrainDispatchStatus.INVALID_ACTION, trainId, 0,
						TrainDispatchState.Phase.NONE, false, false, "", 0, "Unknown dispatch action"));
				return;
			}

			minecraftServer.execute(() -> {
				final ServerLevel level = (ServerLevel) player.level();
				if (!WebDashboardPermissions.canEdit(player)) {
					sendDispatchResult(player, requestId, new TrainDispatchResult(TrainDispatchStatus.NOT_PERMITTED, trainId, 0,
							TrainDispatchState.Phase.NONE, false, false, "", 0, "No dispatch permission"));
					return;
				}
				final TrainDispatchResult result = TrainDispatchService.execute(player, level, trainId, action, expectedRevision, Long.toString(requestId), false);
				sendDispatchResult(player, requestId, result);
			});
		} catch (Exception e) {
			System.out.println("[MTR-Dispatch] Could not read a dispatch request: " + e);
		}
	}

	private static void sendDispatchResult(ServerPlayer player, long requestId, TrainDispatchResult result) {
		try {
			final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
			packet.writeByte(TrainDispatchProtocol.VERSION);
			packet.writeLong(requestId);
			packet.writeLong(result.trainId());
			packet.writeByte(TrainDispatchProtocol.statusToByte(result.status()));
			packet.writeLong(result.revision());
			packet.writeByte(TrainDispatchProtocol.phaseToByte(result.phase()));
			packet.writeBoolean(result.hold());
			packet.writeLong(result.atMillis());
			Registry.sendToPlayer(player, PACKET_TRAIN_DISPATCH_RESULT, packet);
		} catch (Exception e) {
			System.out.println("[MTR-Dispatch] Could not send a dispatch result: " + e);
		}
	}

	public static void receiveShuntActionC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			final long trainId = packet.readLong();
			final int action = packet.readUnsignedByte();
			minecraftServer.execute(() -> railwayData.shuntManager.handleAction(player, trainId, action));
		}
	}

	public static void receiveShuntSelectC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			final long trainId = packet.readLong();
			final int requestId = packet.readInt();
			final int option = packet.readUnsignedByte();
			minecraftServer.execute(() -> railwayData.shuntManager.handleSelect(player, trainId, requestId, option));
		}
	}

	public static void sendShuntJunctionS2C(ServerPlayer player, long trainId, int requestId, ShuntJunction junction, float junctionDistance) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeInt(requestId);
		packet.writeLong(junction.node.asLong());
		packet.writeInt(junction.options.size());
		for (final ShuntOption option : junction.options) {
			packet.writeFloat(option.relativeAngleDeg);
			packet.writeInt(option.speedLimit);
			packet.writeFloat(option.firstRailLength);
		}
		packet.writeFloat(junctionDistance);
		packet.writeInt(junction.defaultIndex);
		Registry.sendToPlayer(player, PACKET_SHUNT_JUNCTION, packet);
	}

	public static void sendShuntClearS2C(ServerPlayer player, long trainId, int requestId, int reason, int chosenIndex) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeInt(requestId);
		packet.writeByte(reason);
		packet.writeByte(chosenIndex);
		Registry.sendToPlayer(player, PACKET_SHUNT_CLEAR, packet);
	}

	public static void sendShuntStatusS2C(ServerPlayer player, long trainId, int state, int reason, int arg) {
		final FriendlyByteBuf packet = new FriendlyByteBuf(Unpooled.buffer());
		packet.writeLong(trainId);
		packet.writeByte(state);
		packet.writeByte(reason);
		packet.writeInt(arg);
		Registry.sendToPlayer(player, PACKET_SHUNT_STATUS, packet);
	}

	public static void receivePressLiftButtonC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			final long id = packet.readLong();
			final int floor = packet.readInt();

			minecraftServer.execute(() -> {
				final Lift lift = railwayData.dataCache.liftsServerIdMap.get(id);
				if (lift != null) {
					lift.pressButton(floor);
				}
			});
		}
	}

	public static void receiveAddBalanceC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final int addAmount = packet.readInt();
		final int emeralds = packet.readInt();

		minecraftServer.execute(() -> {
			final Level world = player.level();

			TicketSystem.addObjectivesIfMissing(world);
			Score balanceScore = TicketSystem.getPlayerScore(world, player, TicketSystem.BALANCE_OBJECTIVE);
			balanceScore.setScore(balanceScore.getScore() + addAmount);

			ContainerHelper.clearOrCountMatchingItems(Utilities.getInventory(player), itemStack -> itemStack.getItem() == Items.EMERALD, emeralds, false);
			world.playSound(null, player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 1, 1);
		});
	}

	public static void receivePIDSMessageC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final BlockPos pos1 = packet.readBlockPos();
		final BlockPos pos2 = packet.readBlockPos();
		final int maxMessages = packet.readInt();
		final String[] messages = new String[maxMessages];
		for (int i = 0; i < maxMessages; i++) {
			messages[i] = packet.readUtf(SerializedDataBase.PACKET_STRING_READ_LENGTH);
		}
		final int maxArrivals = packet.readInt();
		final boolean[] hideArrivals = new boolean[maxArrivals];
		for (int i = 0; i < maxArrivals; i++) {
			hideArrivals[i] = packet.readBoolean();
		}
		final int platformIdCount = packet.readInt();
		final Set<Long> platformIds = new HashSet<>();
		for (int i = 0; i < platformIdCount; i++) {
			platformIds.add(packet.readLong());
		}
		final int arrivalPage = packet.readInt();
		minecraftServer.execute(() -> {
			final List<IPIDS.TileEntityPIDS> entities = new ArrayList<>();

			final BlockEntity entity1 = player.level().getBlockEntity(pos1);
			if (entity1 instanceof IPIDS.TileEntityPIDS) {
				entities.add((IPIDS.TileEntityPIDS) entity1);
			}

			final BlockEntity entity2 = player.level().getBlockEntity(pos2);
			if (entity2 instanceof IPIDS.TileEntityPIDS) {
				entities.add((IPIDS.TileEntityPIDS) entity2);
			}

			setTileEntityDataAndWriteUpdate(player, entity -> entity.setData(messages, hideArrivals, platformIds, arrivalPage), entities.toArray(new IPIDS.TileEntityPIDS[0]));
		});
	}

	public static void receiveArrivalProjectorMessageC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		final BlockPos pos = packet.readBlockPos();
		final int platformIdCount = packet.readInt();
		final Set<Long> platformIds = new HashSet<>();
		for (int i = 0; i < platformIdCount; i++) {
			platformIds.add(packet.readLong());
		}
		final int displayPage = packet.readInt();
		minecraftServer.execute(() -> {
			final BlockEntity entity = player.level().getBlockEntity(pos);
			if (entity instanceof BlockArrivalProjectorBase.TileEntityArrivalProjectorBase) {
				setTileEntityDataAndWriteUpdate(player, entity2 -> entity2.setData(platformIds, displayPage), ((BlockArrivalProjectorBase.TileEntityArrivalProjectorBase) entity));
			}
		});
	}

	public static void receiveUseTimeAndWindSyncC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		if (RailwayData.hasNoPermission(player) || !player.hasPermissions(1)) {
			return;
		}

		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			final boolean useTimeAndWindSync = packet.readBoolean();
			minecraftServer.execute(() -> {
				final boolean useTimeAndWindSyncOld = railwayData.getUseTimeAndWindSync();
				railwayData.setUseTimeAndWindSync(useTimeAndWindSync);
				final String key = "\"use_time_and_wind_sync\":";
				railwayData.railwayDataLoggingModule.addEvent(player, RailwayData.class, Collections.singletonList(key + useTimeAndWindSyncOld), Collections.singletonList(key + useTimeAndWindSync));
			});
		}
	}

	public static void receiveRedstoneDoorControlC2S(MinecraftServer minecraftServer, ServerPlayer player, FriendlyByteBuf packet) {
		if (RailwayData.hasNoPermission(player) || !player.hasPermissions(1)) {
			return;
		}

		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			final boolean redstoneDoorControl = packet.readBoolean();
			minecraftServer.execute(() -> {
				final boolean redstoneDoorControlOld = railwayData.getRedstoneDoorControl();
				railwayData.setRedstoneDoorControl(redstoneDoorControl);
				final String key = "\"redstone_door_control\":";
				railwayData.railwayDataLoggingModule.addEvent(player, RailwayData.class, Collections.singletonList(key + redstoneDoorControlOld), Collections.singletonList(key + redstoneDoorControl));
			});
		}
	}

	public static void receiveRemoveRailAction(MinecraftServer minecraftServer, Player player, FriendlyByteBuf packet) {
		final Level world = player.level();
		final RailwayData railwayData = RailwayData.getInstance(world);
		if (railwayData != null) {
			final long id = packet.readLong();
			minecraftServer.execute(() -> railwayData.railwayDataRailActionsModule.removeRailAction(id));
		}
	}

	public static void receiveUpdateTrainPassengerPosition(MinecraftServer minecraftServer, Player player, FriendlyByteBuf packet) {
		final FriendlyByteBuf packetFullCopy = new FriendlyByteBuf(packet.copy());
		minecraftServer.execute(() -> player.level().players().forEach(sendPlayer -> {
			if (sendPlayer != player) {
				Registry.sendToPlayer((ServerPlayer) sendPlayer, PACKET_UPDATE_TRAIN_PASSENGER_POSITION, packetFullCopy);
			}
		}));
	}

	public static void receiveUpdateLiftPassengerPosition(MinecraftServer minecraftServer, Player player, FriendlyByteBuf packet) {
		final FriendlyByteBuf packetFullCopy = new FriendlyByteBuf(packet.copy());
		minecraftServer.execute(() -> player.level().players().forEach(sendPlayer -> {
			if (sendPlayer != player) {
				Registry.sendToPlayer((ServerPlayer) sendPlayer, PACKET_UPDATE_LIFT_PASSENGER_POSITION, packetFullCopy);
			}
		}));
	}

	public static void receiveUpdateEntitySeatPassengerPosition(MinecraftServer minecraftServer, Player player, FriendlyByteBuf packet) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());
		if (railwayData != null) {
			final double x = packet.readDouble();
			final double y = packet.readDouble();
			final double z = packet.readDouble();
			minecraftServer.execute(() -> railwayData.railwayDataCoolDownModule.moveSeat(player, x, y, z));
		}
	}

	private static <T extends SerializedDataBase> void serializeData(FriendlyByteBuf packet, Collection<T> objects) {
		packet.writeInt(objects.size());
		objects.forEach(object -> object.writePacket(packet));
	}

	private static boolean sendChunk(ServerPlayer player, FriendlyByteBuf packet, long tempPacketId, int chunk) {
		final FriendlyByteBuf packetChunk = new FriendlyByteBuf(Unpooled.buffer());
		packetChunk.writeLong(tempPacketId);
		packetChunk.writeInt(chunk);

		final boolean success = chunk * PACKET_CHUNK_SIZE > packet.readableBytes();
		packetChunk.writeBoolean(success);
		if (!success) {
			packetChunk.writeBytes(packet.copy(chunk * PACKET_CHUNK_SIZE, Math.min(PACKET_CHUNK_SIZE, packet.readableBytes() - chunk * PACKET_CHUNK_SIZE)));
		}

		try {
			Registry.sendToPlayer(player, PACKET_CHUNK_S2C, packetChunk);
		} catch (Exception e) {
			e.printStackTrace();
		}

		return success;
	}

	@SafeVarargs
	private static <T extends BlockEntityMapper> void setTileEntityDataAndWriteUpdate(ServerPlayer player, Consumer<T> setData, T... entities) {
		final RailwayData railwayData = RailwayData.getInstance(player.level());

		if (railwayData != null && entities.length > 0) {
			final CompoundTag compoundTagOld = new CompoundTag();
			entities[0].writeCompoundTag(compoundTagOld);

			BlockPos blockPos = null;
			long posLong = 0;
			for (final T entity : entities) {
				setData.accept(entity);
				final BlockPos entityPos = entity.getBlockPos();
				if (blockPos == null || entityPos.asLong() > posLong) {
					blockPos = entityPos;
					posLong = entityPos.asLong();
				}
			}

			final CompoundTag compoundTagNew = new CompoundTag();
			entities[0].writeCompoundTag(compoundTagNew);

			railwayData.railwayDataLoggingModule.addEvent(player, entities[0].getClass(), RailwayDataLoggingModule.getData(compoundTagOld), RailwayDataLoggingModule.getData(compoundTagNew), blockPos);
		}
	}
}
