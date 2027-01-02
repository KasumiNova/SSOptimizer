package github.kasuminova.ssoptimizer.common.save.xstream;

import org.jspecify.annotations.Nullable;

public final class XStreamReferenceMarshallerState {

    public boolean optimizedSequenceInitialized;
    public int     nextReferenceId;
    public boolean idAliasInitialized;

    public @Nullable String idAttributeAlias;

}
