package com.payflow.payment.messaging;

import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Parses a JSON event envelope into the payload type registered for its {@code eventType}. */
@Component
public class EventReader {

    private final JsonMapper jsonMapper;

    EventReader(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * @return the typed envelope, or empty if the event type is not handled by this consumer
     * @throws InvalidEventException if the message is not a valid envelope of a supported schema version
     */
    public Optional<EventEnvelope<?>> read(String json, Map<String, Class<?>> handledTypes) {
        if (json == null || json.isBlank()) {
            throw new InvalidEventException("Empty message");
        }
        try {
            JsonNode tree = jsonMapper.readTree(json);
            String eventType = tree.path("eventType").asString(null);
            if (eventType == null) {
                throw new InvalidEventException("Message has no eventType");
            }
            Class<?> payloadType = handledTypes.get(eventType);
            if (payloadType == null) {
                return Optional.empty();
            }
            int schemaVersion = tree.path("schemaVersion").asInt(-1);
            if (schemaVersion != EventTypes.SCHEMA_VERSION) {
                throw new InvalidEventException("Unsupported schema version " + schemaVersion + " for " + eventType);
            }
            // Parse the raw text again (not the tree) so decimal amounts keep their exact BigDecimal value.
            JavaType type = jsonMapper.getTypeFactory().constructParametricType(EventEnvelope.class, payloadType);
            return Optional.of(jsonMapper.readValue(json, type));
        } catch (JacksonException e) {
            throw new InvalidEventException("Malformed event: " + e.getOriginalMessage(), e);
        }
    }
}
