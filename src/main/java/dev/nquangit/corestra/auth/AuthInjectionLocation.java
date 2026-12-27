package dev.nquangit.corestra.auth;

/**
 * Defines where an AuthProvider injection rule will place rendered auth material.
 */
public enum AuthInjectionLocation {
    HEADER,
    COOKIE,
    QUERY,
    BODY_JSON,
    BODY_FORM,
    PATH,
    /** Signs the final request with AWS SigV4; the value is the {@code key=value} config block. */
    AWS_SIGV4,
    /**
     * Every cookie of the user's session, each for its own host and path ({@code http.cookie.CookieJar}). With an enabled rule
     * the auth flows keep all cookies and follow redirects, and live responses keep them current. The target is not used.
     */
    COOKIE_JAR
}
