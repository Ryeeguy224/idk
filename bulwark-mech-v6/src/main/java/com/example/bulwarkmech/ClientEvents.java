package com.example.bulwarkmech;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

public class ClientEvents {
    @Mod.EventBusSubscriber(modid = BulwarkMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class Setup {
        public static final KeyMapping DASH = new KeyMapping("key.bulwarkmech.dash",
                InputConstants.Type.KEYSYM, InputConstants.KEY_V, "key.categories.bulwarkmech");
        public static final KeyMapping SLAM = new KeyMapping("key.bulwarkmech.slam",
                InputConstants.Type.KEYSYM, InputConstants.KEY_B, "key.categories.bulwarkmech");

        public static final KeyMapping PUNCH = new KeyMapping("key.bulwarkmech.punch",
                InputConstants.Type.KEYSYM, InputConstants.KEY_C, "key.categories.bulwarkmech");

        @SubscribeEvent
        public static void keys(RegisterKeyMappingsEvent event) {
            event.register(DASH);
            event.register(SLAM);
            event.register(PUNCH);
        }

        @SubscribeEvent
        public static void overlays(RegisterGuiOverlaysEvent event) {
            event.registerAboveAll("cockpit", Cockpit::render);
        }

        @SubscribeEvent
        public static void renderers(EntityRenderersEvent.RegisterRenderers event) {
            event.registerEntityRenderer(BulwarkMod.BULWARK.get(), BulwarkRenderer::new);
        }
    }

    @Mod.EventBusSubscriber(modid = BulwarkMod.MODID, value = Dist.CLIENT)
    public static class Game {
        @SubscribeEvent
        public static void controls(TickEvent.ClientTickEvent event) {
            Minecraft mc = Minecraft.getInstance();
            if (event.phase != TickEvent.Phase.END || mc.player == null || mc.isPaused()) return;
            if (!(mc.player.getVehicle() instanceof BulwarkEntity mech)) return;
            boolean free = mc.screen == null;
            mech.boosting = free && mc.options.keySprint.isDown();
            boolean dash = false, slam = false;
            while (Setup.DASH.consumeClick()) dash = true;
            while (Setup.SLAM.consumeClick()) slam = true;
            boolean punch = false;
            while (Setup.PUNCH.consumeClick()) punch = true;
            punch &= free;
            dash &= free;
            slam &= free;
            // The pilot's client moves the mech, so the dash impulse is applied here.
            if (dash && mech.dashWait() <= 0 && mech.isReady()) mech.applyDash(mc.player);
            Network.CHANNEL.sendToServer(new Network.Input(
                    free && mc.options.keyAttack.isDown(),
                    free && mc.options.keyUse.isDown(),
                    mech.boosting, dash, slam, punch));
        }

        // Mouse buttons drive the mech's weapons instead of the pilot's hands.
        @SubscribeEvent
        public static void noPunching(InputEvent.InteractionKeyMappingTriggered event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && mc.player.getVehicle() instanceof BulwarkEntity
                    && (event.isAttack() || event.isUseItem())) {
                event.setSwingHand(false);
                event.setCanceled(true);
            }
        }

        // Footfalls shake the cockpit.
        @SubscribeEvent
        public static void shake(ViewportEvent.ComputeCameraAngles event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || !(mc.player.getVehicle() instanceof BulwarkEntity mech)) return;
            float pt = (float) event.getPartialTick();
            float step = mech.walkAnimation.position(pt) * 0.6F;
            float power = Math.min(1.0F, mech.walkAnimation.speed(pt)) * (mech.boosting ? 1.6F : 1.0F);
            event.setRoll(event.getRoll() + Mth.sin(step) * 1.2F * power);
            event.setPitch(event.getPitch() + Math.abs(Mth.cos(step)) * 1.1F * power);
        }

        // The pilot is sealed inside the cab, so don't draw them.
        @SubscribeEvent
        public static void hidePilot(RenderPlayerEvent.Pre event) {
            if (event.getEntity().getVehicle() instanceof BulwarkEntity) {
                event.setCanceled(true);
            }
        }
    }
}
