package dev.mugshot.net;

import dev.mugshot.Mugshot;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server -> client: "player {@code player} currently looks like this".
 * An empty {@code jpeg} means "remove this player's face, show the normal skin again".
 */
public record FaceBroadcastPayload(UUID player, byte[] jpeg) implements CustomPacketPayload {
	public static final Type<FaceBroadcastPayload> TYPE = new Type<>(Mugshot.id("face_broadcast"));

	public static final StreamCodec<ByteBuf, FaceBroadcastPayload> CODEC = StreamCodec.composite(
		UUIDUtil.STREAM_CODEC, FaceBroadcastPayload::player,
		ByteBufCodecs.byteArray(Mugshot.MAX_JPEG_BYTES), FaceBroadcastPayload::jpeg,
		FaceBroadcastPayload::new
	);

	@Override
	public Type<FaceBroadcastPayload> type() {
		return TYPE;
	}
}
