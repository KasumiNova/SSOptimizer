package github.kasuminova.flare2d.bridge.opengl.state;

/**
 * 并行次级切片录制遇到不可并行操作时抛出的轻量无栈控制异常，由协调器捕获并在原位退回主线程串行补录。
 */
public final class ParallelRecordFallbackException extends RuntimeException {
    public static final ParallelRecordFallbackException BLOCKING_GL_CALL =
            new ParallelRecordFallbackException("blocking_gl_call");
    public static final ParallelRecordFallbackException DISPLAY_LIST =
            new ParallelRecordFallbackException("display_list");
    public static final ParallelRecordFallbackException GL_GET_QUERY =
            new ParallelRecordFallbackException("gl_get_query");
    public static final ParallelRecordFallbackException TEXTURE_NOT_READY =
            new ParallelRecordFallbackException("texture_not_ready");
    public static final ParallelRecordFallbackException EXTERNAL_LISTENER =
            new ParallelRecordFallbackException("external_listener");
    public static final ParallelRecordFallbackException MATRIX_MODE_CHANGE =
            new ParallelRecordFallbackException("matrix_mode_change");
    public static final ParallelRecordFallbackException RESOURCE_DELETE =
            new ParallelRecordFallbackException("resource_delete");

    private final String reason;

    private ParallelRecordFallbackException(final String reason) {
        super(reason, null, false, false);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
