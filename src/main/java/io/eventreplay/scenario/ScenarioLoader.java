package io.eventreplay.scenario;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.exc.ValueInstantiationException;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Loads a bounded, data-only YAML document into immutable scenario records. */
public final class ScenarioLoader {
    public static final int MAX_FILE_BYTES = 1_048_576;
    private final ObjectMapper mapper;

    public ScenarioLoader() {
        YAMLFactory factory = YAMLFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(YamlStructureValidator.MAX_DEPTH)
                        .maxStringLength(YamlStructureValidator.MAX_SCALAR_LENGTH)
                        .maxNumberLength(128)
                        .build())
                .build();
        mapper = YAMLMapper.builder(factory)
                .addModule(new JavaTimeModule())
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .withCoercionConfig(LogicalType.Textual, config -> config
                        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
                .build();
    }

    public Scenario load(Path path) throws IOException {
        Objects.requireNonNull(path, "path is required");
        byte[] bytes;
        try (var input = Files.newInputStream(path)) {
            // Bound the read itself, including if the file changes after opening.
            bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new ScenarioValidationException("scenario exceeds " + MAX_FILE_BYTES + " bytes (1 MiB)");
        }
        String yaml;
        try {
            yaml = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException exception) {
            throw new ScenarioValidationException("scenario must use valid UTF-8 encoding", exception);
        }
        YamlStructureValidator.validate(yaml);
        try {
            JsonNode root = mapper.readTree(yaml);
            if (root == null || !root.isObject()) {
                throw new ScenarioValidationException("scenario must be a YAML mapping");
            }
            JsonNode events = root.path("events");
            if (events.isArray()) {
                for (int i = 0; i < events.size(); i++) {
                    JsonNode timestamp = events.get(i).path("timestamp");
                    if (!timestamp.isTextual()) {
                        throw new ScenarioValidationException("events[" + i
                                + "].timestamp must be an ISO-8601 string with a UTC offset");
                    }
                }
            }
            // Only these concrete records are bound; default/polymorphic typing is never enabled.
            return mapper.treeToValue(root, Scenario.class);
        } catch (JsonMappingException exception) {
            StringBuilder location = new StringBuilder("scenario");
            for (var reference : exception.getPath()) {
                if (reference.getFieldName() != null) {
                    location.append('.').append(reference.getFieldName());
                } else {
                    location.append('[').append(reference.getIndex()).append(']');
                }
            }
            String reason = exception instanceof ValueInstantiationException && exception.getCause() != null
                    ? exception.getCause().getMessage() : exception.getOriginalMessage();
            throw new ScenarioValidationException(concise(location + ": " + reason), exception);
        } catch (JsonProcessingException exception) {
            var location = exception.getLocation();
            String position = location == null ? "" : " at line " + location.getLineNr()
                    + ", column " + location.getColumnNr();
            throw new ScenarioValidationException("Invalid YAML" + position + ": "
                    + concise(exception.getOriginalMessage()), exception);
        }
    }

    static String concise(String message) {
        String line = message == null ? "invalid configuration" : message.replaceAll("[\\r\\n]+", " ");
        return line.length() > 240 ? line.substring(0, 237) + "..." : line;
    }
}
