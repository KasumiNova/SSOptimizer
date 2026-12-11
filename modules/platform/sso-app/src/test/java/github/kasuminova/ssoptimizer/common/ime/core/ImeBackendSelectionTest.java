package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.ime.linux.LinuxXimImeBackend;
import github.kasuminova.ssoptimizer.common.ime.linux.LinuxXimNativeBridge;
import github.kasuminova.ssoptimizer.common.ime.windows.WindowsImmImeBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class ImeBackendSelectionTest {
    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        SsoConfig.resetForTests();
    }

    @Test
    void selectsLinuxBackendWhenForced() throws Exception {
        final Path configFile = tempDir.resolve("ime-xim.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "ime.backend": "xim"
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);
        ImeBackend backend = ImeBackends.create(new LinuxXimImeBackend(new UnsupportedBridge()), new WindowsImmImeBackend());
        assertInstanceOf(LinuxXimImeBackend.class, backend);
    }

    @Test
    void fallsBackToNoopWhenDisabled() throws Exception {
        final Path configFile = tempDir.resolve("ime-none.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "ime.backend": "none"
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);
        ImeBackend backend = ImeBackends.create(new LinuxXimImeBackend(new UnsupportedBridge()), new WindowsImmImeBackend());
        assertInstanceOf(NoopImeBackend.class, backend);
    }

    private static final class UnsupportedBridge implements LinuxXimNativeBridge {
        @Override
        public boolean nativeIsSupported() {
            return false;
        }

        @Override
        public String nativeLastErrorMessage() {
            return "unsupported";
        }

        @Override
        public String nativeDebugSummary(long contextHandle) {
            return "unsupported";
        }

        @Override
        public long nativeCreateContext(long display, long window, int style) {
            return 0L;
        }

        @Override
        public void nativeDestroyContext(long contextHandle) {
        }

        @Override
        public void nativeFocusIn(long contextHandle) {
        }

        @Override
        public void nativeFocusOut(long contextHandle) {
        }

        @Override
        public void nativeUpdateSpot(long contextHandle, int x, int y, int height) {
        }

        @Override
        public boolean nativeHandleKeyEvent(long contextHandle, long keyEventAddress, int eventType) {
            return false;
        }

        @Override
        public String nativeLastKeyEventSummary(long contextHandle) {
            return "";
        }

        @Override
        public String nativePollCommittedText(long contextHandle) {
            return null;
        }

        @Override
        public String nativeCurrentPreeditText(long contextHandle) {
            return "";
        }

        @Override
        public boolean nativeIsComposing(long contextHandle) {
            return false;
        }

        @Override
        public boolean nativeFilterXimProtocolEvent(long contextHandle, long eventAddress) {
            return false;
        }
    }
}
