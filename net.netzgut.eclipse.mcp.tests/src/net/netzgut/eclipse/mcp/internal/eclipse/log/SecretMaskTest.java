package net.netzgut.eclipse.mcp.internal.eclipse.log;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class SecretMaskTest {

    @Test
    void shouldMaskTheCredentialsOfAUrl() {
        // ARRANGE
        SecretMask mask = new SecretMask(null);

        // ACT
        String masked = mask.mask("Cannot reach https://user:s3cret@repo.example.com/maven");

        // ASSERT
        assertEquals("Cannot reach https://[masked]@repo.example.com/maven", masked);
        assertEquals(1, mask.count());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        password=hunter2                    | password=[masked]
        db.passwd: hunter2 next             | db.passwd: [masked] next
        PWD=abc&user=me                     | PWD=[masked]&user=me
        clientSecret = abc; more            | clientSecret = [masked]; more
        "access_token": "abc.def"           | "access_token": "[masked]"
        X-ApiKey=k1,other                   | X-ApiKey=[masked],other
        api_key=k1                          | api_key=[masked]
        api-key: k1                         | api-key: [masked]
        credentials=abc                     | credentials=[masked]
        """)
    void shouldMaskTheValueOfASecretKey(String line, String expected) {
        // ARRANGE
        SecretMask mask = new SecretMask(null);

        // ACT
        String masked = mask.mask(line);

        // ASSERT
        assertEquals(expected, masked);
        assertEquals(1, mask.count());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        Authorization: Bearer eyJhbGciOi.J9x1      | Authorization: Bearer [masked]
        authorization=Basic dXNlcjpwYXNzMQ==       | authorization=Basic [masked]
        Authorization: abc123secret                | Authorization: [masked]
        """)
    void shouldMaskAnAuthorizationValue(String line, String expected) {
        // ARRANGE
        SecretMask mask = new SecretMask(null);

        // ACT
        String masked = mask.mask(line);

        // ASSERT
        assertEquals(expected, masked);
        assertEquals(1, mask.count());
    }

    @Test
    void shouldMaskTheServerToken() {
        // ARRANGE
        SecretMask mask = new SecretMask("t0k3n-of-the-server");

        // ACT
        String masked = mask.mask("got t0k3n-of-the-server twice: t0k3n-of-the-server");

        // ASSERT
        assertEquals("got [masked] twice: [masked]", masked);
        assertEquals(2, mask.count());
    }

    @Test
    void shouldNotCountTheTokenTwice() {
        // ARRANGE
        SecretMask mask = new SecretMask("t0k3n-of-the-server");

        // ACT
        String masked = mask.mask("token=t0k3n-of-the-server");

        // ASSERT
        assertEquals("token=[masked]", masked);
        assertEquals(1, mask.count());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        Could not resolve dependencies for project a:b:jar:1.0
        Basic configuration failed
        at org.eclipse.core.internal.jobs.Worker.run(Worker.java:63)
        """)
    void shouldLeaveALineWithoutSecrets(String line) {
        // ARRANGE
        SecretMask mask = new SecretMask(null);

        // ACT
        String masked = mask.mask(line);

        // ASSERT
        assertEquals(line, masked);
        assertEquals(0, mask.count());
    }
}
