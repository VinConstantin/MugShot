package dev.mugshot.net;

import dev.mugshot.Mugshot;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client -> server: "this is my face right now".
 * {@code jpeg} is a {@value Mugshot#FACE_SIZE}x{@value Mugshot#FACE_SIZE} JPEG, or an empty array meaning "my camera stopped".
 */
public record FaceUploadPayload(byte[] jpeg) implements CustomPacketPayload {
	public static final Type<FaceUploadPayload> TYPE = new Type<>(Mugshot.id("face_upload"));

	public static final StreamCodec<ByteBuf, FaceUploadPayload> CODEC =
		ByteBufCodecs.byteArray(Mugshot.MAX_JPEG_BYTES).map(FaceUploadPayload::new, FaceUploadPayload::jpeg);

	@Override
	public Type<FaceUploadPayload> type() {
		return TYPE;
	}
}
