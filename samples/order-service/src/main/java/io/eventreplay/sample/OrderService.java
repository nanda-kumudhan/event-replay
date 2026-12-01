package io.eventreplay.sample;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.eventreplay.sample.persistence.OrderRepository;
import io.eventreplay.sample.persistence.PaymentRepository;
import io.eventreplay.sample.persistence.ProcessedEvent;
import io.eventreplay.sample.persistence.ProcessedEventRepository;
import io.eventreplay.sample.persistence.StoredOrder;
import io.eventreplay.sample.persistence.StoredPayment;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import static io.eventreplay.sample.BusinessException.Kind.CONFLICT;
import static io.eventreplay.sample.BusinessException.Kind.INVALID_EVENT;
import static io.eventreplay.sample.BusinessException.Kind.NOT_FOUND;
import static io.eventreplay.sample.BusinessException.Kind.UNSUPPORTED_EVENT;

/** Database transactions keep business changes and the accepted-event ledger atomic. */
@Service
public class OrderService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final ProcessedEventRepository processed;
    private final EntityManager entityManager;
    private final JsonMapper mapper;

    public OrderService(OrderRepository orders, PaymentRepository payments, ProcessedEventRepository processed,
                        EntityManager entityManager, JsonMapper mapper) {
        this.orders = orders;
        this.payments = payments;
        this.processed = processed;
        this.entityManager = entityManager;
        this.mapper = mapper;
    }

    public record Receipt(UUID eventId, boolean duplicate) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Receipt receive(IncomingEvent event) {
        if (event == null) {
            throw new BusinessException(INVALID_EVENT, "event is required");
        }
        // One transaction-level lock serialises this small sample across application instances.
        // READ_COMMITTED ensures the ledger read sees the previous lock holder's commit.
        entityManager.createNativeQuery("SELECT 1 FROM pg_advisory_xact_lock(1487569137)").getSingleResult();
        var previous = processed.findById(event.eventId());
        if (previous.isPresent()) {
            if (!previous.get().snapshot(mapper).equals(event)) {
                throw new BusinessException(CONFLICT, "eventId was already used with different content");
            }
            return new Receipt(event.eventId(), true);
        }
        switch (event.type()) {
            case "order.created" -> create(event.payload());
            case "payment.authorised" -> authorise(event.payload());
            case "payment.captured" -> capture(event.payload());
            default -> throw new BusinessException(UNSUPPORTED_EVENT,
                    "supported event types: order.created, payment.authorised, payment.captured");
        }
        // Failed attempts are not recorded: they may be retried after their prerequisite arrives.
        // An explicit INSERT cannot silently merge over an accepted event with the same primary key.
        entityManager.persist(new ProcessedEvent(event, text(event.payload(), "orderId"), mapper));
        return new Receipt(event.eventId(), false);
    }

    private void create(JsonNode payload) {
        String orderId = text(payload, "orderId");
        if (orders.existsById(orderId)) {
            throw new BusinessException(CONFLICT, "order already exists: " + orderId);
        }
        orders.save(new StoredOrder(new Order(orderId, Order.State.CREATED, null, null, ZERO)));
    }

    private void authorise(JsonNode payload) {
        String orderId = text(payload, "orderId");
        String paymentId = text(payload, "paymentId");
        BigDecimal amount = amount(payload);
        String currency = currency(payload);
        Order order = order(orderId);
        if (order.state() != Order.State.CREATED || payments.existsById(paymentId)) {
            throw new BusinessException(CONFLICT, "authorisation requires a CREATED order and an unused paymentId");
        }
        Payment payment = new Payment(paymentId, orderId, Payment.State.AUTHORISED, currency, amount, ZERO);
        Order authorised = new Order(orderId, Order.State.PAYMENT_AUTHORISED, paymentId, currency, ZERO);
        payments.save(new StoredPayment(payment));
        orders.save(new StoredOrder(authorised));
    }

    private void capture(JsonNode payload) {
        String orderId = text(payload, "orderId");
        String paymentId = text(payload, "paymentId");
        BigDecimal amount = amount(payload);
        String currency = currency(payload);
        Order order = order(orderId);
        Payment payment = payment(paymentId);
        if (!payment.orderId().equals(orderId) || !paymentId.equals(order.paymentId())) {
            throw new BusinessException(CONFLICT, "payment does not belong to this order");
        }
        if (payment.state() != Payment.State.AUTHORISED || order.state() != Order.State.PAYMENT_AUTHORISED) {
            throw new BusinessException(CONFLICT, "capture requires an AUTHORISED payment and a PAYMENT_AUTHORISED order");
        }
        if (!currency.equals(payment.currency()) || amount.compareTo(payment.authorisedAmount()) != 0) {
            throw new BusinessException(CONFLICT, "capture must match the full authorised amount and currency");
        }
        Payment captured = new Payment(paymentId, orderId, Payment.State.CAPTURED, currency,
                payment.authorisedAmount(), amount);
        Order paid = new Order(orderId, Order.State.PAID, paymentId, currency, amount);
        payments.save(new StoredPayment(captured));
        orders.save(new StoredOrder(paid));
    }

    @Transactional(readOnly = true)
    public Order order(String orderId) {
        return orders.findById(orderId).map(StoredOrder::snapshot)
                .orElseThrow(() -> new BusinessException(NOT_FOUND, "order not found: " + orderId));
    }

    @Transactional(readOnly = true)
    public Payment payment(String paymentId) {
        return payments.findById(paymentId).map(StoredPayment::snapshot)
                .orElseThrow(() -> new BusinessException(NOT_FOUND, "payment not found: " + paymentId));
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank() || value.stringValue().length() > 128) {
            throw new BusinessException(INVALID_EVENT, "payload." + field + " must be a non-blank string (maximum 128 characters)");
        }
        return value.stringValue();
    }

    private static String currency(JsonNode payload) {
        String currency = text(payload, "currency");
        if (!currency.matches("[A-Z]{3}")) {
            throw new BusinessException(INVALID_EVENT, "payload.currency must contain three uppercase letters");
        }
        return currency;
    }

    private static BigDecimal amount(JsonNode payload) {
        JsonNode value = payload.get("amount");
        if (value == null || !value.isNumber()) {
            throw new BusinessException(INVALID_EVENT, "payload.amount must be a JSON number");
        }
        BigDecimal amount = value.decimalValue();
        if (amount.signum() <= 0 || amount.scale() > 2 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BusinessException(INVALID_EVENT,
                    "payload.amount must be positive, at most 9999999999999999.99, with at most two decimal places");
        }
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }
}
