package io.github.billstark001.worldmirror.legacy;

import io.github.billstark001.worldmirror.format.MirrorFormat;

import com.google.gson.JsonObject;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.JsonSupport;

import java.io.IOException;
import java.nio.file.Path;

/** Reads released schema-two documents without publishing a current document or changing its identity. */
public final class LegacySchemaTwoMetadata {
    private LegacySchemaTwoMetadata() {}

    public static WorldMetadata read(Path world) throws IOException {
        Path file = world.resolve(MirrorFormat.METADATA_FILE);
        var before = FileProof.version(file);
        var document = JsonSupport.readDocument(file, JsonObject.class);
        if (document.state() != JsonSupport.ReadState.VALID || !before.equals(FileProof.version(file)))
            throw new IOException(
                    "Legacy mirror metadata is unreadable or changed: " + file, document.failure());
        try {
            JsonObject json = document.value();
            if (!json.has("format") || !json.get("format").isJsonPrimitive()
                    || !json.get("format").getAsJsonPrimitive().isString()
                    || !MirrorFormat.FORMAT.equals(json.get("format").getAsString())
                    || !json.has("metadataSchema") || !json.get("metadataSchema").isJsonPrimitive()
                    || !json.get("metadataSchema").getAsJsonPrimitive().isNumber()
                    || !"2".equals(json.get("metadataSchema").getAsString()))
                throw new IllegalArgumentException("Not released schema-two metadata");
            JsonObject upgraded = json.deepCopy();
            upgraded.addProperty("metadataSchema", MirrorFormat.METADATA_SCHEMA);
            return WorldMetadata.decode(upgraded);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Invalid schema-two mirror metadata: " + file, invalid);
        }
    }
}
