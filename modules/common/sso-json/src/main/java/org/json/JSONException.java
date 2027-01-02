package org.json;

import org.jspecify.annotations.Nullable;

public class JSONException extends Exception {

    private static final long serialVersionUID = 0L;

    private @Nullable Throwable cause;

    public JSONException(final @Nullable String message) {
        super(message);
    }

    public JSONException(final @Nullable Throwable cause) {
        super(cause == null ? null : cause.getMessage());
        this.cause = cause;
    }

    @Override
    public @Nullable Throwable getCause() {
        return this.cause;
    }

}
