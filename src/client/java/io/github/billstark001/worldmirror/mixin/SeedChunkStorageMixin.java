package io.github.billstark001.worldmirror.mixin;

import io.github.billstark001.worldmirror.io.SeedChunkTracking;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.file.Path;
import java.io.IOException;

@Mixin(RegionFileStorage.class)
abstract class SeedChunkStorageMixin {
    @Shadow @Final private RegionStorageInfo info;
    @Shadow @Final private Path folder;
    @Shadow public abstract CompoundTag read(ChunkPos pos) throws IOException;
    @Unique private SeedChunkTracking.IndexWrites worldmirror$seedWrites;

    @Inject(method = "read", at = @At("RETURN"))
    private void worldmirror$observeReadChunk(ChunkPos pos, CallbackInfoReturnable<CompoundTag> result) {
        if (result.getReturnValue() != null && worldmirror$seedWrites() != null)
            worldmirror$seedWrites.observedRead(info.dimension(), pos);
    }

    @Inject(method = "write", at = @At("HEAD"))
    private void worldmirror$observeWrittenChunk(ChunkPos pos, CompoundTag tag, CallbackInfo result) {
        if (worldmirror$seedWrites() != null)
            worldmirror$seedWrites.beforeWrite(info.dimension(), pos);
    }

    @Inject(method = "write", at = @At("RETURN"))
    private void worldmirror$completedWrittenChunk(ChunkPos pos, CompoundTag tag, CallbackInfo result) {
        if (worldmirror$seedWrites() != null)
            worldmirror$seedWrites.written(info.dimension(), pos);
    }

    @Unique
    private SeedChunkTracking.IndexWrites worldmirror$seedWrites() {
        if (!"chunk".equals(info.type()))
            return null;
        if (worldmirror$seedWrites == null)
            worldmirror$seedWrites = new SeedChunkTracking.IndexWrites(folder);
        return worldmirror$seedWrites;
    }

    @Inject(method = "flush", at = @At("RETURN"))
    private void worldmirror$publishDurableChunks(CallbackInfo result) {
        if (worldmirror$seedWrites != null)
            worldmirror$seedWrites.flushed(info.dimension(), this::read);
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void worldmirror$publishClosedChunks(CallbackInfo result) {
        if (worldmirror$seedWrites != null)
            worldmirror$seedWrites.closed(info.dimension());
    }
}
