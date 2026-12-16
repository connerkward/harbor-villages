package io.github.connerkward.ports.fisherman.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import io.github.connerkward.ports.fisherman.VillagerFishingHook;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.npc.Villager;

/**
 * Renders the ambient villager bobber using vanilla's fishing_hook texture and draws a curved
 * fishing line from the villager's held rod to the bobber.
 */
public class VillagerFishingHookRenderer extends EntityRenderer<VillagerFishingHook> {

    private static final ResourceLocation TEXTURE_LOCATION =
            ResourceLocation.withDefaultNamespace("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderType.entityCutout(TEXTURE_LOCATION);
    private static final int LINE_SEGMENTS = 16;

    public VillagerFishingHookRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
    }

    @Override
    public void render(VillagerFishingHook hook, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        Villager owner = hook.getVillagerOwner();
        if (owner == null) return;

        poseStack.pushPose();
        poseStack.pushPose();
        poseStack.scale(0.5F, 0.5F, 0.5F);
        poseStack.mulPose(this.entityRenderDispatcher.cameraOrientation());
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        PoseStack.Pose bobberPose = poseStack.last();
        VertexConsumer bobberVerts = buffer.getBuffer(RENDER_TYPE);
        vertex(bobberVerts, bobberPose, packedLight, 0.0F, 0, 0, 1);
        vertex(bobberVerts, bobberPose, packedLight, 1.0F, 0, 1, 1);
        vertex(bobberVerts, bobberPose, packedLight, 1.0F, 1, 1, 0);
        vertex(bobberVerts, bobberPose, packedLight, 0.0F, 1, 0, 0);
        poseStack.popPose();

        float bodyYawRad = Mth.lerp(partialTick, owner.yBodyRotO, owner.yBodyRot) * ((float) Math.PI / 180.0F);
        double sinYaw = Mth.sin(bodyYawRad);
        double cosYaw = Mth.cos(bodyYawRad);
        double handRightOffset = 0.28D;
        double handForwardOffset = 0.65D;

        double handX = Mth.lerp(partialTick, owner.xo, owner.getX()) - cosYaw * handRightOffset - sinYaw * handForwardOffset;
        double handY = owner.yo + owner.getEyeHeight() + (owner.getY() - owner.yo) * partialTick - 0.55D;
        double handZ = Mth.lerp(partialTick, owner.zo, owner.getZ()) - sinYaw * handRightOffset + cosYaw * handForwardOffset;

        double hookX = Mth.lerp(partialTick, hook.xo, hook.getX());
        double hookY = Mth.lerp(partialTick, hook.yo, hook.getY()) + 0.25D;
        double hookZ = Mth.lerp(partialTick, hook.zo, hook.getZ());

        float dx = (float) (handX - hookX);
        float dy = (float) (handY - hookY);
        float dz = (float) (handZ - hookZ);

        VertexConsumer lineVerts = buffer.getBuffer(RenderType.lineStrip());
        PoseStack.Pose linePose = poseStack.last();
        for (int i = 0; i <= LINE_SEGMENTS; i++) {
            stringVertex(dx, dy, dz, lineVerts, linePose, fraction(i, LINE_SEGMENTS), fraction(i + 1, LINE_SEGMENTS));
        }

        poseStack.popPose();
        super.render(hook, entityYaw, partialTick, poseStack, buffer, packedLight);
    }

    private static float fraction(int step, int total) {
        return (float) step / (float) total;
    }

    private static void vertex(VertexConsumer consumer, PoseStack.Pose pose,
                               int lightmap, float x, int y, int u, int v) {
        consumer.addVertex(pose, x - 0.5F, (float) y - 0.5F, 0.0F)
                .setColor(-1)
                .setUv((float) u, (float) v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(lightmap)
                .setNormal(pose, 0.0F, 1.0F, 0.0F);
    }

    private static void stringVertex(float dx, float dy, float dz, VertexConsumer consumer,
                                     PoseStack.Pose pose, float t, float nextT) {
        float x = dx * t;
        float y = dy * (t * t + t) * 0.5F + 0.25F;
        float z = dz * t;
        float nx = dx * nextT - x;
        float ny = dy * (nextT * nextT + nextT) * 0.5F + 0.25F - y;
        float nz = dz * nextT - z;
        float len = Mth.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0E-5F) {
            nx /= len;
            ny /= len;
            nz /= len;
        }
        consumer.addVertex(pose, x, y, z)
                .setColor(0, 0, 0, 255)
                .setNormal(pose, nx, ny, nz);
    }

    @Override
    public ResourceLocation getTextureLocation(VillagerFishingHook entity) {
        return TEXTURE_LOCATION;
    }
}
