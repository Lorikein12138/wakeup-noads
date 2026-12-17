package o0oOoo;

import java.util.Map;

/** JVM fixture matching the 6.9.0 raw parser input's public construction ABI. */
public final class o000O0o {
    private final String url;
    public final Map<?, ?> parameters;
    public final int method;
    public final Class<?> responseType;

    public o000O0o(String url, Map<?, ?> parameters, int method, Class<?> responseType) {
        this.url = url;
        this.parameters = parameters;
        this.method = method;
        this.responseType = responseType;
    }

    @Override public String toString() {
        return url;
    }
}
