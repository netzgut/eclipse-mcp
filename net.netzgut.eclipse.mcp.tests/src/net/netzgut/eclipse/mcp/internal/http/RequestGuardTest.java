package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class RequestGuardTest {

    private static final TransportConfig CONFIG = new TransportConfig(InetAddress.getLoopbackAddress(),
                                                                      5189,
                                                                      "secret",
                                                                      TransportConfig.LOCAL_HOSTS,
                                                                      Set.of("http://localhost:6274"),
                                                                      Duration.ofSeconds(1));

    @Nested
    class HostName {

        @ParameterizedTest
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # header                       | host
            localhost                      | localhost
            LOCALHOST:5189                 | localhost
            127.0.0.1:5189                 | 127.0.0.1
            [::1]:5189                     | ::1
            host.docker.internal:5189      | host.docker.internal
            [::1                           | NONE
            a:b:c                          | NONE
            """)
        void shouldStripPortAndLowerCase(String header, @Nullable String expected) {
            // ACT
            String host = RequestGuard.hostName(header);

            // ASSERT
            assertEquals(expected, host);
        }
    }

    @Nested
    class Check {

        @Test
        void shouldLetAValidRequestPass() {
            // ARRANGE
            Map<String, String> headers = validHeaders();

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNull(refusal);
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
            # case                       | header         | value                         			| status
            no Host                      | Host           | NONE                          	 		| 403
            rebinding Host               | Host           | evil.example:5189             	 		| 403
            foreign Origin               | Origin         | https://evil.example          	 		| 403
            null Origin                  | Origin         | null                          	 		| 403
            no token                     | Authorization  | NONE                          	 		| 401
            wrong token                  | Authorization  | Bearer guess                  	 		| 401
            token prefix only            | Authorization  | Bearer secre                  	 		| 401
            text body                    | Content-Type   | text/plain                    	 		| 415
            other scheme                 | Authorization  | Basic c2VjcmV0                	 		| 401
            no content type              | Content-Type   | NONE                          	 		| 415
            other charset                | Content-Type   | application/json; charset=utf-16 		| 415
            no Accept                    | Accept         | NONE                          			| 406
            JSON only                    | Accept         | application/json              			| 406
            stream refused by q          | Accept         | application/json, text/event-stream;q=0 | 406
            stream refused despite */*   | Accept         | */*, text/event-stream;q=0    			| 406
            """)
        void shouldRefuse(String name, String header, @Nullable String value, int status) {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put(header, value);

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNotNull(refusal);
            assertEquals(status, refusal.status());
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            GET
            DELETE
            PUT
            """)
        void shouldRefuseEveryMethodButPost(String method) {
            // ACT
            RequestGuard.Refusal refusal = check(method, validHeaders());

            // ASSERT
            assertNotNull(refusal);
            assertEquals(RequestGuard.METHOD_NOT_ALLOWED, refusal.status());
        }

        @Test
        void shouldAcceptAnAllowedOrigin() {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put("Origin", "http://localhost:6274");

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNull(refusal);
        }

        @Test
        void shouldAcceptJsonWithACharset() {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put("Content-Type", "application/json; charset=utf-8");

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNull(refusal);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', textBlock = """
            # header         | value
            Authorization    | bearer secret
            Authorization    | BEARER secret
            Accept           | */*
            Accept           | APPLICATION/JSON, TEXT/EVENT-STREAM
            Accept           | application/*;q=0.5, text/*
            Host             | [0:0:0:0:0:0:0:1]:5189
            Host             | [::1]
            """)
        void shouldAccept(String header, String value) {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put(header, value);

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNull(refusal);
        }

        @Test
        void shouldCheckTheHostBeforeTheToken() {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put("Host", "evil.example");
            headers.remove("Authorization");

            // ACT
            RequestGuard.Refusal refusal = check("POST", headers);

            // ASSERT
            assertNotNull(refusal);
            assertEquals(RequestGuard.FORBIDDEN, refusal.status());
        }
    }

    @Nested
    class Preflight {

        @Test
        void shouldBeAPreflightForOptionsWithAnOrigin() {
            // ARRANGE
            Map<String, String> headers = validHeaders();
            headers.put("Origin", "http://localhost:6274");

            // ACT & ASSERT
            assertTrue(RequestGuard.isPreflight("OPTIONS", lookup(headers)));
        }

        @Test
        void shouldNotBeAPreflightWithoutAnOrigin() {
            // ACT & ASSERT
            assertFalse(RequestGuard.isPreflight("OPTIONS", lookup(validHeaders())));
        }

        @Test
        void shouldAllowThePreflightOfAnAllowedOriginWithoutAToken() {
            // ARRANGE
            Map<String, String> headers = new HashMap<>();
            headers.put("Host", "localhost:5189");
            headers.put("Origin", "http://localhost:6274");

            // ACT
            RequestGuard.Refusal refusal = RequestGuard.checkPreflight(lookup(headers), CONFIG);

            // ASSERT
            assertNull(refusal);
        }

        @Test
        void shouldRefuseThePreflightOfAForeignOrigin() {
            // ARRANGE
            Map<String, String> headers = new HashMap<>();
            headers.put("Host", "localhost:5189");
            headers.put("Origin", "https://evil.example");

            // ACT
            RequestGuard.Refusal refusal = RequestGuard.checkPreflight(lookup(headers), CONFIG);

            // ASSERT
            assertNotNull(refusal);
            assertEquals(RequestGuard.FORBIDDEN, refusal.status());
        }

        @Test
        void shouldNameTheAllowedOriginInTheCorsHeaders() {
            // ACT
            Map<String, String> cors = RequestGuard.corsHeaders("http://localhost:6274");

            // ASSERT
            assertEquals("http://localhost:6274", cors.get("Access-Control-Allow-Origin"));
            assertTrue(cors.get("Access-Control-Allow-Headers").contains("Authorization"),
                       cors.get("Access-Control-Allow-Headers"));
        }
    }

    private static Map<String, String> validHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "127.0.0.1:5189");
        headers.put("Authorization", "Bearer secret");
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json, text/event-stream");
        return headers;
    }

    private static RequestGuard.@Nullable Refusal check(String method, Map<String, String> headers) {
        return RequestGuard.check(method, lookup(headers), CONFIG);
    }

    private static HeaderLookup lookup(Map<String, String> headers) {
        Map<String, String> lowerCase = new HashMap<>();
        for (var entry : headers.entrySet()) {
            if (entry.getValue() != null) {
                lowerCase.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }

        return name -> lowerCase.get(name.toLowerCase(Locale.ROOT));
    }
}
