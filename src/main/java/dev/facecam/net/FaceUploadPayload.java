package dev.facecam.net;

import dev.facecam.FaceCam;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client -> server: "this is my face right now".
 * {@code jpeg} is a {@value FaceCam#FACE_SIZE}x{@value FaceCam#FACE_SIZE} JPEG, or an empty array meaning "my camera stopped".
 */
public record FaceUploadPayload(byte[] jpeg) implements CustomPacketPayload {
	public static final Type<FaceUploadPayload> TYPE = new Type<>(FaceCam.id("face_upload"));

	public static final StreamCodec<ByteBuf, FaceUploadPayload> CODEC =
		ByteBufCodecs.byteArray(FaceCam.MAX_JPEG_BYTES).map(FaceUploadPayload::new, FaceUploadPayload::jpeg);

	@Override
	public Type<FaceUploadPayload> type() {
		return TYPE;
	}
}
