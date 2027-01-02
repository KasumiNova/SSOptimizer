package org.json;

import org.jspecify.annotations.Nullable;

import java.io.StringWriter;

public class JSONStringer extends JSONWriter {

    public JSONStringer() {
        super(new StringWriter());
    }

    @Override
    public @Nullable String toString() {
        return this.mode == 'd' ? this.writer.toString() : null;
    }

}
