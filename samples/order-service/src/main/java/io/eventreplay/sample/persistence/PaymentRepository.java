package io.eventreplay.sample.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<StoredPayment, String> { }
