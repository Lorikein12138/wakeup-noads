package o0oOoO0;

import java.util.Map;

/** JVM fixture matching the 6.7.6 raw parser input's public construction ABI. */
public final class OooOo00 {
    private final String url;
    public final Map<?, ?> parameters;
    public final int method;
    public final Class<?> responseType;

    public OooOo00(String url, Map<?, ?> parameters, int method, Class<?> responseType) {
        this.url = url;
        this.parameters = parameters;
        this.method = method;
        this.responseType = responseType;
    }

    @Override public String toString() {
        return url;
    }
}
