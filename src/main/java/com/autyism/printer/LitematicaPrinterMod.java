package com.autyism.printer;

import fi.dy.masa.malilib.event.InitializationHandler;
import com.autyism.printer.utils.RemoteContainerUtils;
import net.fabricmc.api.ClientModInitializer;
import com.autyism.printer.handler.ModuleManager;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.ActionConfirm;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

public class LitematicaPrinterMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        RemoteContainerUtils.init();
        InitializationHandler.getInstance().registerInitializationHandler(new InitHandler());
        com.autyism.printer.printer.PlacementMoveGuard.register();
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ActionManager.INSTANCE.releaseWorld();
            ActionConfirm.releaseWorld();
            ModuleManager.PRINT.releaseWorld();
            ModuleManager.GUI.releaseWorld();
        });
    }
}
