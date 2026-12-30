package icey.laneassist;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LaneAssistForIcys implements ModInitializer {

    public static final String MOD_ID = "lane-assist-for-icys-better-horses";
    public static final Logger LOGGER = LoggerFactory.getLogger("LaneAssistForIcys");

    @Override
    public void onInitialize() {
        LaneAssistConfig.load();
    }
}
