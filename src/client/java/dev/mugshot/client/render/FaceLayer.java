package dev.mugshot.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.mugshot.client.MugshotClient;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * Draws the live face image as a square on the front of the player's head.
 * It follows the head exactly (look up/down, turn, sneak, swim...), sits just in front of the
 * hat layer and behind helmets.
 */
public class FaceLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
	private static final float PX = 1.0F / 16.0F;
	/** The head cube front is at z = -4 px and the hat layer at -4.5 px; draw slightly in front of both. */
	private static final float FACE_Z = -4.6F * PX;
	private static final float HALF = 4.0F * PX;
	private static final float TOP = -8.0F * PX;
	private static final float BOTTOM = 0.0F;

	public FaceLayer(RenderLayerParent<AvatarRenderState, PlayerModel> renderer) {
		super(renderer);
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords, AvatarRenderState state, float yRot, float xRot) {
		if (state.isInvisible || !MugshotClient.config().showFaces) {
			return;
		}
		Identifier texture = FaceTextures.faceTextureForEntity(state.id);
		if (texture == null) {
			return;
		}

		poseStack.pushPose();
		PlayerModel model = this.getParentModel();
		model.root().translateAndRotate(poseStack);
		model.head.translateAndRotate(poseStack);
		// Same corner order and UV orientation as the front ("north") face of the vanilla head cube:
		// texture left = model -x, texture top = model -y (model y points down).
		submitNodeCollector.submitCustomGeometry(poseStack, RenderTypes.text(texture), (pose, buffer) -> {
			vertex(buffer, pose, HALF, TOP, 1.0F, 0.0F, lightCoords);
			vertex(buffer, pose, -HALF, TOP, 0.0F, 0.0F, lightCoords);
			vertex(buffer, pose, -HALF, BOTTOM, 0.0F, 1.0F, lightCoords);
			vertex(buffer, pose, HALF, BOTTOM, 1.0F, 1.0F, lightCoords);
		});
		poseStack.popPose();
	}

	private static void vertex(VertexConsumer buffer, PoseStack.Pose pose, float x, float y, float u, float v, int light) {
		buffer.addVertex(pose, x, y, FACE_Z).setColor(-1).setUv(u, v).setLight(light);
	}
}
