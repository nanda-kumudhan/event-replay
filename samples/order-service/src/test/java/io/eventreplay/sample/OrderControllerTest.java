package io.eventreplay.sample;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(OrderController.class)
@Import(JsonConfiguration.class)
class OrderControllerTest {
    private static final String CREATE = """
            {"eventId":"00000000-0000-4000-8000-000000000001","type":"order.created",
             "timestamp":"2026-01-01T12:00:00Z","payload":{"orderId":"order-1"}}
            """;
    @Autowired MockMvc mvc;
    @Autowired OrderService service;
    @Autowired JsonMapper json;

    @BeforeEach
    void reset() {
        service.reset();
    }

    @Test
    void createsAndInspectsOrdersAndAcknowledgesDuplicates() throws Exception {
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(false));
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(get("/orders/order-1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value("order-1"))
                .andExpect(jsonPath("$.state").value("CREATED"));
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("order-1", "other")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void exposesHealthAndMeaningfulBusinessErrors() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/orders/missing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get("/payments/missing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(containsString("payment not found")));
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("order.created", "unsupported")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_EVENT"));
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"orderId\":\"order-1\"", "\"orderId\":1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("payload.orderId")));
    }

    @ParameterizedTest
    @MethodSource("malformedEvents")
    void rejectsMalformedEvents(String body) throws Exception {
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EVENT"));
    }

    static Stream<String> malformedEvents() {
        return Stream.of("{", "null", "[]", "{}", "",
                CREATE.replace("00000000-0000-4000-8000-000000000001", "invalid"),
                CREATE.replace("\"type\":\"order.created\"", "\"type\":\" \""),
                CREATE.replace("\"type\":\"order.created\"", "\"type\":true"),
                CREATE.replace("\"timestamp\":\"2026-01-01T12:00:00Z\"", "\"timestamp\":\"invalid\""),
                CREATE.replace("\"timestamp\":\"2026-01-01T12:00:00Z\"", "\"timestamp\":42"),
                CREATE.replace("2026-01-01T12:00:00Z", "2026-01-01T12:00:00"),
                CREATE.replace("2026-01-01T12:00:00Z", "2026-01-01"),
                CREATE.replace("\"2026-01-01T12:00:00Z\"", "null"),
                CREATE.replace("{\"orderId\":\"order-1\"}", "[]"),
                CREATE.replace("{\"orderId\":\"order-1\"}", "null"),
                CREATE.replace("\"type\":", "\"unknown\":1,\"type\":"),
                CREATE.replace("\"type\":", "\"type\":\"order.created\",\"type\":"),
                CREATE + "{}");
    }

    @Test
    void acceptsAnExplicitNonUtcOffset() throws Exception {
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("2026-01-01T12:00:00Z", "2026-01-01T13:00:00+01:00")))
                .andExpect(status().isOk());
    }

    @Test
    void paymentHttpRoundTripPreservesValuesBeyondDoublePrecision() throws Exception {
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isOk());
        String amount = "9007199254740993.01";
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(OrderServiceTest.authorised(amount))))
                .andExpect(status().isOk());
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(OrderServiceTest.captured(3, amount))))
                .andExpect(status().isOk());
        String response = mvc.perform(get("/payments/payment-1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("CAPTURED"))
                .andReturn().getResponse().getContentAsString();
        assertEquals(new BigDecimal(amount), json.readTree(response).get("capturedAmount").decimalValue());
        mvc.perform(post("/events").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(OrderServiceTest.captured(4, amount))))
                .andExpect(status().isConflict());
    }
}
