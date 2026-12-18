package com.learn.secureagents.assistant;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stands in for the user's web browser during sign-in, so tests run without a person.
 * <p>
 * It does exactly what a browser does: follows the authorization URL, gets the login page,
 * submits the form (with its CSRF token and the session cookie), and stops at the redirect back
 * to the app, returning that callback URL. The app never sees the password; only this
 * "browser" and the authorization server do. Real users do this in a real browser.
 */
public class DemoBrowser implements Function<URI, String> {

    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    private final String username;
    private final String password;
    private final Consumer<String> log;

    public DemoBrowser(String username, String password, Consumer<String> log) {
        this.username = username;
        this.password = password;
        this.log = log;
    }

    /** Signs in and returns the redirect back to the app: {@code redirect_uri?code=...&state=...}. */
    @Override
    public String apply(URI authorizationUrl) {
        HttpClient browser = HttpClient.newBuilder()
                .cookieHandler(new CookieManager())          // keeps the login session
                .followRedirects(HttpClient.Redirect.NEVER)  // so we can see each hop
                .build();
        HttpResponse<String> response = get(browser, authorizationUrl);
        URI loginPage = authorizationUrl.resolve(location(response));
        if (!loginPage.getPath().equals("/login")) { // refused before any login, e.g. error=invalid_scope
            log.accept("browser: sent straight back to the app: " + loginPage.getQuery());
            return loginPage.toString();
        }
        log.accept("browser: not signed in -> " + loginPage.getPath());
        Matcher csrf = CSRF.matcher(get(browser, loginPage).body());
        if (!csrf.find()) {
            throw new IllegalStateException("no CSRF token on the login page");
        }
        String form = "username=" + enc(username) + "&password=" + enc(password) + "&_csrf=" + enc(csrf.group(1));
        response = send(browser, HttpRequest.newBuilder(loginPage).header("Content-Type",
                "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build());
        String afterLogin = location(response);
        if (afterLogin.contains("/login?error")) {
            throw new SecurityException("sign-in failed for " + username);
        }
        log.accept("browser: signed in as " + username + ", back to /oauth2/authorize");
        response = get(browser, authorizationUrl.resolve(afterLogin));
        String callback = location(response);
        log.accept("browser: redirected to app with " + (callback.contains("code=") ? "a code" : callback));
        return callback;
    }

    private static HttpResponse<String> get(HttpClient browser, URI uri) {
        return send(browser, HttpRequest.newBuilder(uri).header("Accept", "text/html").GET().build());
    }

    private static HttpResponse<String> send(HttpClient browser, HttpRequest request) {
        try {
            return browser.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location")
                .orElseThrow(() -> new IllegalStateException("expected a redirect, got HTTP " + response.statusCode()));
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
