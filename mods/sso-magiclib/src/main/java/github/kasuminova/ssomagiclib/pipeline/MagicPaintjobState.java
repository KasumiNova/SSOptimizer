package github.kasuminova.ssomagiclib.pipeline;

public final class MagicPaintjobState {

    private static final PaintjobNotificationState NOTIFICATION_STATE = new PaintjobNotificationState();
    private static final PaintjobSpecIndex<Object> SPEC_INDEX         = new PaintjobSpecIndex<>();

    private MagicPaintjobState() {
    }

    public static PaintjobNotificationState notificationState() {
        return NOTIFICATION_STATE;
    }

    @SuppressWarnings("unchecked")
    public static <T> PaintjobSpecIndex<T> specIndex() {
        return (PaintjobSpecIndex<T>) SPEC_INDEX;
    }

}
