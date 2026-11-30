package com.github.cerealklla.tinywyrlds.wyrldprint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Global, file-based store of every saved {@link WyrldPrintRecord} -- one JSON file per
 * WyrldPrint, living outside any world save, same precedent as Blueprynts' own {@code
 * BlueprintStorage} (mirrored closely here). Layout: {@code tinywyrlds/wyrldprints/<Type>/
 * <Name> - <Author>.json}. Not a cache -- every read/write goes straight to disk.
 */
public final class WyrldPrintStorage {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String EXTENSION = ".json";

    private static final WyrldPrintStorage INSTANCE = new WyrldPrintStorage();

    private final Path root;

    private WyrldPrintStorage() {
        this.root = FMLPaths.GAMEDIR.get().resolve("tinywyrlds").resolve("wyrldprints");
    }

    public static WyrldPrintStorage get() {
        return INSTANCE;
    }

    public void save(WyrldPrintRecord record) {
        // A fresh capture (re-saving a print from the crafting zone) carries no arena rules -- keep the existing
        // print's, so re-saving an Arena after moving a block never wipes its rule list (2026-11-30).
        if (record.arena().equals(com.github.cerealklla.tinywyrlds.arena.ArenaSpec.EMPTY)) {
            WyrldPrintRecord incoming = record;
            record = load(record.name()).map(com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord::arena)
                    .filter(a -> !a.equals(com.github.cerealklla.tinywyrlds.arena.ArenaSpec.EMPTY))
                    .map(incoming::withArena).orElse(incoming);
        }
        // Always stamped here, regardless of what the caller passed in -- the one guarantee
        // "latest TUTORIAL print" generation (see WyrldPrintType's own TUTORIAL doc) needs is that
        // savedAt reflects real save order, which only holds if no caller can accidentally skip or
        // fake it.
        WyrldPrintRecord stamped = record.withSavedAt(System.currentTimeMillis());
        deleteExisting(stamped.name());
        Path dir = root.resolve(sanitize(stamped.type().name()));
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(fileNameFor(stamped));
            JsonElement json = WyrldPrintRecord.CODEC.encodeStart(JsonOps.INSTANCE, stamped)
                    .getOrThrow(msg -> new IOException("Failed to encode WyrldPrint '" + stamped.name() + "': " + msg));
            Files.writeString(file, GSON.toJson(json), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException("Failed to save WyrldPrint '" + record.name() + "'", e);
        }
    }

    public Optional<WyrldPrintRecord> load(String name) {
        return findFile(name).map(this::readRecord);
    }

    public List<String> listNames() {
        List<String> names = new ArrayList<>();
        forEachRecord((path, record) -> names.add(record.name()));
        return names;
    }

    public List<WyrldPrintRecord> listAll() {
        List<WyrldPrintRecord> records = new ArrayList<>();
        forEachRecord((path, record) -> records.add(record));
        return records;
    }

    /** The most recently-saved record of {@code type}, by {@link WyrldPrintRecord#savedAt} -- the
     *  real lookup behind "a TUTORIAL recipe always uses whichever TUTORIAL print was captured
     *  last," no name parsing involved. Empty if none of that type exist yet. */
    public Optional<WyrldPrintRecord> loadLatestOfType(WyrldPrintType type) {
        return listAll().stream()
                .filter(r -> r.type() == type)
                .max(java.util.Comparator.comparingLong(WyrldPrintRecord::savedAt));
    }

    private String fileNameFor(WyrldPrintRecord record) {
        return sanitize(record.name()) + " - " + sanitize(record.author()) + EXTENSION;
    }

    private static String sanitize(String value) {
        return value.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private Optional<Path> findFile(String name) {
        if (!Files.isDirectory(root)) {
            return Optional.empty();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> p.toString().endsWith(EXTENSION))
                    .filter(p -> {
                        WyrldPrintRecord record = readRecord(p);
                        return record != null && record.name().equals(name);
                    })
                    .findFirst();
        } catch (IOException e) {
            throw new RuntimeException("Failed to search WyrldPrint store", e);
        }
    }

    private void deleteExisting(String name) {
        findFile(name).ifPresent(path -> {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                throw new RuntimeException("Failed to remove previous copy of WyrldPrint '" + name + "'", e);
            }
        });
    }

    /** Strips {@code retiredTags} from every saved WyrldPrint, rewriting only files that had one --
     *  in place, same file, {@code savedAt} untouched (unlike {@link #save}, which would re-stamp it
     *  and reorder "latest TUTORIAL"). One unreadable file is logged and skipped, never fatal. Added
     *  2026-11-30 when the HasMobs/MobFree Tags were retired (see {@code WyrldRecipe#RETIRED_TAGS}).
     *  @return how many files were rewritten. */
    public int scrubTags(List<String> retiredTags) {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int[] rewritten = {0};
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.toString().endsWith(EXTENSION)).forEach(path -> {
                try {
                    WyrldPrintRecord record = readRecord(path);
                    if (record == null || record.tags().stream().noneMatch(retiredTags::contains)) {
                        return;
                    }
                    WyrldPrintRecord cleaned = record.withTags(record.tags().stream().filter(t -> !retiredTags.contains(t)).toList());
                    JsonElement json = WyrldPrintRecord.CODEC.encodeStart(JsonOps.INSTANCE, cleaned)
                            .getOrThrow(msg -> new IOException("Failed to encode WyrldPrint '" + cleaned.name() + "': " + msg));
                    Files.writeString(path, GSON.toJson(json), StandardCharsets.UTF_8);
                    rewritten[0]++;
                } catch (IOException | RuntimeException e) {
                    com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.warn("Skipping {} while removing retired tags -- failed to read/write", path, e);
                }
            });
        } catch (IOException e) {
            com.github.cerealklla.tinywyrlds.TinyWyrldsMod.LOGGER.warn("Couldn't scan the WyrldPrint store for retired tags", e);
        }
        return rewritten[0];
    }

    private void forEachRecord(BiConsumer<Path, WyrldPrintRecord> consumer) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.toString().endsWith(EXTENSION)).forEach(path -> {
                WyrldPrintRecord record = readRecord(path);
                if (record != null) {
                    consumer.accept(path, record);
                }
            });
        } catch (IOException e) {
            throw new RuntimeException("Failed to list WyrldPrint store", e);
        }
    }

    private WyrldPrintRecord readRecord(Path file) {
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement element = GSON.fromJson(json, JsonElement.class);
            return WyrldPrintRecord.CODEC.parse(JsonOps.INSTANCE, element)
                    .getOrThrow(msg -> new IOException("Failed to decode " + file + ": " + msg));
        } catch (IOException e) {
            throw new RuntimeException("Failed to read WyrldPrint file " + file, e);
        }
    }
}
