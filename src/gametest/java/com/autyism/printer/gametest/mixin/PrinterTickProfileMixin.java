package com.autyism.printer.gametest.mixin;

import com.autyism.printer.gametest.PrinterBenchmark;
import com.autyism.printer.handler.ModuleManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ModuleManager.class, remap = false)
abstract class PrinterTickProfileMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private static void beforeTick(CallbackInfo ci) { PrinterBenchmark.begin(); }
    @Inject(method = "tick", at = @At("RETURN"))
    private static void afterTick(CallbackInfo ci) { PrinterBenchmark.end(); }
}
