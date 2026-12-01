package io.eventreplay.sample;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OrderApplicationIntegrationTest extends PostgresTestSupport {
    @LocalServerPort int port;
    @Autowired OrderService service;
    @Autowired JsonMapper json;
    private HttpClient client;

    @BeforeEach
    void setUp() {
        service.reset();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterEach
    void tearDown() {
        client.close();
        service.reset();
    }

    @Test
    void realHttpWorkflowCapturesOnceAndRejectsAnotherCapture() throws Exception {
        assertEquals(200, request("GET", "/health", null).statusCode());
        assertEquals(404, request("GET", "/orders/order-demo-001", null).statusCode());
        for (String fixture : new String[] {"order-created", "payment-authorised", "payment-captured"}) {
            var response = request("POST", "/events", fixture(fixture));
            assertEquals(200, response.statusCode(), response.body());
            assertFalse(json.readTree(response.body()).get("duplicate").booleanValue());
        }
        var duplicate = request("POST", "/events", fixture("payment-captured"));
        assertEquals(200, duplicate.statusCode());
        assertTrue(json.readTree(duplicate.body()).get("duplicate").booleanValue());
        var secondCapture = request("POST", "/events", fixture("payment-captured")
                .replace("000000000003", "000000000004"));
        assertEquals(409, secondCapture.statusCode());
        var order = request("GET", "/orders/order-demo-001", null);
        assertEquals(200, order.statusCode());
        assertEquals("PAID", json.readTree(order.body()).get("state").stringValue());
        var payment = request("GET", "/payments/payment-demo-001", null);
        assertEquals(200, payment.statusCode());
        assertEquals("CAPTURED", json.readTree(payment.body()).get("state").stringValue());
        assertEquals(new BigDecimal("12.50"), json.readTree(payment.body()).get("capturedAmount").decimalValue());
    }

    @Test
    void independentRunStartsEmptyAndFailedEventsCanBeRetried() throws Exception {
        assertEquals(404, request("GET", "/payments/payment-demo-001", null).statusCode());
        assertEquals(404, request("POST", "/events", fixture("payment-authorised")).statusCode());
        assertEquals(200, request("POST", "/events", fixture("order-created")).statusCode());
        var retry = request("POST", "/events", fixture("payment-authorised"));
        assertEquals(200, retry.statusCode());
        assertFalse(json.readTree(retry.body()).get("duplicate").booleanValue());
        assertEquals(400, request("POST", "/events", "{malformed").statusCode());
    }

    private static String fixture(String name) throws Exception {
        return Files.readString(Path.of("examples", name + ".json"));
    }

    private HttpResponse<String> request(String method, String path, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (body == null) builder.GET();
        else builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
