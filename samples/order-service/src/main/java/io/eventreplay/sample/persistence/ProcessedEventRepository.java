package io.eventreplay.sample.persistence;

import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

/** Accepted events are read here and inserted explicitly with EntityManager.persist. */
public interface ProcessedEventRepository extends Repository<ProcessedEvent, UUID> {
    Optional<ProcessedEvent> findById(UUID eventId);
}
