package ro.upt.exchange.s1.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ro.upt.exchange.s1.config.ExchangeTopics;
import ro.upt.exchange.s1.domain.IncidentSeverity;
import ro.upt.exchange.s1.domain.IncidentType;
import ro.upt.exchange.s1.domain.OutboxEvent;
import ro.upt.exchange.s1.domain.OutboxEventRepository;
import ro.upt.exchange.s1.ops.IncidentService;

import java.time.Instant;
import java.util.Map;

@Service
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;
    private final IncidentService incidents;
    private final ExchangeTopics topics;

    public OutboxRelay(OutboxEventRepository outbox, KafkaTemplate<String, String> kafka,
                       ObjectMapper mapper, IncidentService incidents, ExchangeTopics topics) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.mapper = mapper;
        this.incidents = incidents;
        this.topics = topics;
    }

    @Scheduled(fixedDelayString = "${exchange.platform.outbox-interval-ms:200}")
    @Transactional
    public void publishBatch() {
        for (OutboxEvent event : outbox.lockUnpublishedBatch(100)) {
            try {
                kafka.send(event.getTopic(), event.getMsgKey(), mapper.writeValueAsString(event.getPayload())).get();
                outbox.markPublished(event.getId(), Instant.now());
            } catch (Exception ex) {
                outbox.markAttempt(event.getId());
                log.warn("Could not publish outbox event {} to {}: {}", event.getId(), event.getTopic(), ex.getMessage());
                if (event.getAttempts() == 0 && !topics.incidents().equals(event.getTopic())) {
                    try {
                        incidents.raise(
                                IncidentType.EVENT_PUBLISH_FAILED,
                                IncidentSeverity.HIGH,
                                null,
                                null,
                                null,
                                "Failed to publish " + event.getType() + " to " + event.getTopic(),
                                Map.of(
                                        "outboxEventId", event.getId(),
                                        "topic", event.getTopic(),
                                        "type", event.getType(),
                                        "error", String.valueOf(ex.getMessage())
                                ));
                    } catch (Exception incidentEx) {
                        log.warn("Could not record EVENT_PUBLISH_FAILED incident: {}", incidentEx.getMessage());
                    }
                }
            }
        }
    }
}
