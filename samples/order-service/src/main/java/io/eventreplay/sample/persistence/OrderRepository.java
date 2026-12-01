package io.eventreplay.sample.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<StoredOrder, String> { }
