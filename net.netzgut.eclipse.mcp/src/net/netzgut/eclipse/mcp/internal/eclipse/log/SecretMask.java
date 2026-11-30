package net.netzgut.eclipse.mcp.internal.eclipse.log;

import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Masks secrets in a line of text: credentials in URLs, values of keys that name a secret, authorization values, and
/// the server's own token. Counts what it masked. Not thread-safe.
@NullMarked
public final class SecretMask {

    /// What replaces a secret.
    public static final String MASKED = "[masked]";

    /// `scheme://user:password@`. Group 1 is the scheme.
    private static final Pattern URL_CREDENTIALS =
        Pattern.compile("([a-zA-Z][a-zA-Z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@");

    /// `Bearer value` or `Basic value`, where the value has at least 8 characters and a digit, `+`, `/` or `=`. A word
    /// after "basic" in prose is no credential. Group 1 is the scheme, group 2 the space.
    private static final Pattern AUTH_SCHEME =
        Pattern.compile("(?i)\\b(bearer|basic)(\\s+)(?=[A-Za-z0-9._~+/=-]*[0-9+/=])([A-Za-z0-9._~+/=-]{8,})");

    /// `Authorization: value` without a scheme. Group 1 is everything before the value.
    private static final Pattern AUTHORIZATION =
        Pattern.compile("(?i)(\\bauthorization[\"']?\\s*[:=]\\s*[\"']?)(?!bearer\\b|basic\\b|\\[masked\\])([^\\s\"'&;,]+)");

    /// A key that names a secret, a separator and a value. Group 1 is everything before the value.
    private static final Pattern SECRET_VALUE =
        Pattern.compile("(?i)([\\w.-]*(?:password|passwd|pwd|secret|token|apikey|api_key|api-key|credential)[\\w.-]*"
                        + "[\"']?\\s*[:=]\\s*[\"']?)([^\\s\"'&;,]+)");

    private static final List<Rule> RULES = List.of(new Rule(URL_CREDENTIALS, matcher -> matcher.group(1) + MASKED + "@"),
                                                    new Rule(AUTH_SCHEME,
                                                             matcher -> matcher.group(1) + matcher.group(2) + MASKED),
                                                    new Rule(AUTHORIZATION, matcher -> matcher.group(1) + MASKED),
                                                    new Rule(SECRET_VALUE, matcher -> matcher.group(1) + MASKED));

    private final @Nullable String token;
    private int                    masked;

    /// @param token the server's bearer token, masked wherever it appears; absent when there is none
    public SecretMask(@Nullable String token) {
        this.token = token == null || token.isEmpty() ? null : token;
    }

    /// `line` with its secrets replaced by [#MASKED].
    public String mask(String line) {
        String text = line;
        String own = this.token;
        if (own != null) {
            int index;
            while ((index = text.indexOf(own)) >= 0) {
                text = text.substring(0, index) + MASKED + text.substring(index + own.length());
                this.masked++;
            }
        }

        for (Rule rule : RULES) {
            text = apply(rule, text);
        }

        return text;
    }

    /// The number of secrets masked so far.
    public int count() {
        return this.masked;
    }

    private String apply(Rule rule, //
                         String text) {
        Matcher matcher = rule.pattern().matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String replacement = matcher.group();
            if (matcher.group().endsWith(MASKED) == false && matcher.group().endsWith(MASKED + "@") == false) {
                replacement = rule.replacement().apply(matcher);
                this.masked++;
            }

            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }

        matcher.appendTail(result);
        return result.toString();
    }

    private record Rule(Pattern pattern, Function<Matcher, String> replacement) {
    }
}
