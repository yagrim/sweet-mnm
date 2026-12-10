package org.mnm.nativeimage;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

class ReachabilityMetadataReader {

    static final Path PROJECT_METADATA = Path.of("src/main/resources/META-INF/native-image/reachability-metadata.json");

    record ResourceGlob(String module, String glob) {
    }

    record ReflectionMethod(String type, String name, List<String> parameterTypes) {
    }

    record Downcall(String returnType, List<String> parameterTypes, Options options) {
    }

    record Options(Critical critical) {

        static final Options NONE = new Options(null);
    }

    record Critical(boolean allowHeapAccess) {
    }

    private static final Set<String> DOWNCALL_KEYS = Set.of("returnType", "parameterTypes", "options");
    private static final Set<String> OPTIONS_KEYS = Set.of("critical");
    private static final Set<String> CRITICAL_KEYS = Set.of("allowHeapAccess");

    private final JsonObject root;

    private ReachabilityMetadataReader(JsonObject root) {
        this.root = root;
    }

    static ReachabilityMetadataReader read(Path metadata) throws IOException {
        try (Reader reader = Files.newBufferedReader(metadata)) {
            return new ReachabilityMetadataReader(JsonParser.parseReader(reader).getAsJsonObject());
        }
    }

    List<Downcall> downcalls() {
        final JsonObject foreign = root.getAsJsonObject("foreign");
        if (foreign == null || !foreign.has("downcalls")) {
            return List.of();
        }
        return foreign.getAsJsonArray("downcalls").asList().stream()
            .map(JsonElement::getAsJsonObject)
            .map(ReachabilityMetadataReader::downcall)
            .toList();
    }

    List<ResourceGlob> resourceGlobs() {
        final JsonArray resources = root.getAsJsonArray("resources");
        if (resources == null) {
            return List.of();
        }
        return resources.asList().stream()
            .map(JsonElement::getAsJsonObject)
            .filter(resource -> resource.has("glob"))
            .map(resource -> new ResourceGlob(
                resource.has("module") ? resource.get("module").getAsString() : null,
                resource.get("glob").getAsString()))
            .toList();
    }

    List<ReflectionMethod> reflectionMethods() {
        final JsonArray reflection = root.getAsJsonArray("reflection");
        if (reflection == null) {
            return List.of();
        }
        return reflection.asList().stream()
            .map(JsonElement::getAsJsonObject)
            .filter(entry -> entry.has("methods"))
            .flatMap(entry -> entry.getAsJsonArray("methods").asList().stream()
                .map(JsonElement::getAsJsonObject)
                .map(method -> new ReflectionMethod(
                    entry.get("type").getAsString(),
                    method.get("name").getAsString(),
                    method.has("parameterTypes")
                        ? method.getAsJsonArray("parameterTypes").asList().stream().map(JsonElement::getAsString).toList()
                        : List.of())))
            .toList();
    }

    private static Downcall downcall(JsonObject json) {
        requireKnownKeys(json, DOWNCALL_KEYS, "downcall");
        final List<String> parameterTypes = json.getAsJsonArray("parameterTypes").asList().stream()
            .map(JsonElement::getAsString)
            .toList();
        final Options options = json.has("options") ? options(json.getAsJsonObject("options")) : Options.NONE;
        return new Downcall(json.get("returnType").getAsString(), parameterTypes, options);
    }

    private static Options options(JsonObject json) {
        requireKnownKeys(json, OPTIONS_KEYS, "downcall options");
        if (!json.has("critical")) {
            return Options.NONE;
        }
        final JsonElement critical = json.get("critical");
        // "critical" is either a boolean or an object with "allowHeapAccess".
        if (critical.isJsonPrimitive()) {
            return critical.getAsBoolean() ? new Options(new Critical(false)) : Options.NONE;
        }
        final JsonObject criticalObject = critical.getAsJsonObject();
        requireKnownKeys(criticalObject, CRITICAL_KEYS, "critical option");
        return new Options(new Critical(
            criticalObject.has("allowHeapAccess") && criticalObject.get("allowHeapAccess").getAsBoolean()));
    }

    private static void requireKnownKeys(JsonObject json, Set<String> knownKeys, String name) {
        for (String key : json.keySet()) {
            if (!knownKeys.contains(key)) {
                throw new IllegalArgumentException("Unknown key '%s' in %s: %s".formatted(key, name, json));
            }
        }
    }
}
