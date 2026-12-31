package oO0Ooooo;

import java.util.Map;

/** JVM fixture matching the 7.0.0 raw parser input's public construction ABI. */
public final class o0000O {
    private final String url;
    public final Map<?, ?> parameters;
    public final int method;
    public final Class<?> responseType;

    public o0000O(String url, Map<?, ?> parameters, int method, Class<?> responseType) {
        this.url = url;
        this.parameters = parameters;
        this.method = method;
        this.responseType = responseType;
    }

    @Override public String toString() {
        return url;
    }
}
