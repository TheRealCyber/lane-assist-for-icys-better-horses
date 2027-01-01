package icey.laneassist;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public final class LaneAssistForIcysClient implements ClientModInitializer {

    public static KeyMapping LANE_KEY;
    public static KeyMapping MEMORY_KEY;
    public static KeyMapping AUTOWALK_KEY;
    public static KeyMapping OPEN_CONFIG_KEY;

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(LaneAssistForIcys.MOD_ID, "general"));

        LANE_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.lane-assist-for-icys-better-horses.toggle",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_K,
                category));

        MEMORY_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.lane-assist-for-icys-better-horses.remember_junction",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_J,
                category));

        AUTOWALK_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.lane-assist-for-icys-better-horses.auto_walk",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_Y,
                category));

        OPEN_CONFIG_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.lane-assist-for-icys-better-horses.open_config",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_O,
                category));

        LaneAssistHud.register();
        ClientTickEvents.END_CLIENT_TICK.register(LaneAssistController.INSTANCE::tick);
    }
}
