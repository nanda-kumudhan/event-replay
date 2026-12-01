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
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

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
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterEach
    void tearDown() {
        client.close();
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

    @Test
    void simultaneousHttpDuplicatesHaveExactlyOneBusinessEffect() throws Exception {
        assertEquals(200, request("POST", "/events", fixture("order-created")).statusCode());
        assertEquals(200, request("POST", "/events", fixture("payment-authorised")).statusCode());
        String capture = fixture("payment-captured");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            Callable<Boolean> submit = () -> {
                start.await();
                var response = request("POST", "/events", capture);
                assertEquals(200, response.statusCode(), response.body());
                return json.readTree(response.body()).get("duplicate").booleanValue();
            };
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (var action : Collections.nCopies(8, submit)) futures.add(executor.submit(action));
            start.countDown();
            int applied = 0;
            for (var future : futures) if (!future.get()) applied++;
            assertEquals(1, applied);
        }
        assertEquals(new BigDecimal("12.50"), service.payment("payment-demo-001").capturedAmount());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM processed_events", Integer.class));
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
