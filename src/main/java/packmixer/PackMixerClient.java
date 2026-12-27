package packmixer;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.nio.file.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

public class PackMixerClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        copyBundledPacks();
        KeyMapping open = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "Открыть Pack Mixer", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_RIGHT_SHIFT, KeyMapping.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (open.consumeClick()) {
                if (client.screen == null) client.setScreen(new PackScreen());
            }
        });
    }

    /** Packs stored in the jar under packs/ are copied to resourcepacks once. */
    private void copyBundledPacks() {
        FabricLoader.getInstance().getModContainer("packmixer")
            .flatMap(mod -> mod.findPath("packs"))
            .ifPresent(source -> {
                Path target = FabricLoader.getInstance().getGameDir().resolve("resourcepacks");
                try (DirectoryStream<Path> packs = Files.newDirectoryStream(source)) {
                    Files.createDirectories(target);
                    for (Path pack : packs) {
                        Path copy = target.resolve(pack.getFileName().toString());
                        if (!Files.exists(copy)) Files.copy(pack, copy);
                    }
                } catch (IOException e) {
                    e.printStackTrace();
                }
            });
    }
}
