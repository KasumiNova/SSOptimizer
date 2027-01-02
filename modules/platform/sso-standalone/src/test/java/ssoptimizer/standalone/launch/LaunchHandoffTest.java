package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchHandoffTest {

    @TempDir
    Path temp;

    @Test
    void parsesFullLaunchProperties() {
        Properties props = new Properties();
        props.setProperty("action", " LAUNCH ");
        props.setProperty("width", "1920");
        props.setProperty("height", "1080");
        props.setProperty("fullscreen", "TRUE");
        props.setProperty("sound", "false");
        props.setProperty("aaSamples", "4");
        props.setProperty("screenScale", "1.25");

        LaunchHandoff handoff = LaunchHandoff.parse(props);
        assertEquals(LaunchHandoff.Action.LAUNCH, handoff.action());
        assertEquals(1920, handoff.width());
        assertEquals(1080, handoff.height());
        assertTrue(handoff.fullscreen());
        assertFalse(handoff.sound());
        assertEquals(4, handoff.aaSamples());
        assertEquals(1.25, handoff.screenScale());
    }

    @Test
    void appliesOptionalDefaultsForLaunch() {
        Properties props = new Properties();
        props.setProperty("action", "launch");
        props.setProperty("width", "1280");
        props.setProperty("height", "720");
        props.setProperty("fullscreen", "false");
        props.setProperty("sound", "true");

        LaunchHandoff handoff = LaunchHandoff.parse(props);
        assertEquals(LaunchHandoff.Action.LAUNCH, handoff.action());
        assertEquals(0, handoff.aaSamples());
        assertEquals(1.0, handoff.screenScale());
    }

    @Test
    void parsesControlActionsWithoutWindowFields() {
        for (var entry : java.util.Map.of(
                "restart", LaunchHandoff.Action.RESTART,
                "exit", LaunchHandoff.Action.EXIT,
                "unactivated", LaunchHandoff.Action.UNACTIVATED
        ).entrySet()) {
            Properties props = new Properties();
            props.setProperty("action", entry.getKey());
            assertEquals(entry.getValue(), LaunchHandoff.parse(props).action());
        }
    }

    @Test
    void rejectsMissingOrUnknownAction() {
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(new Properties()));

        Properties blank = new Properties();
        blank.setProperty("action", "   ");
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(blank));

        Properties unknown = new Properties();
        unknown.setProperty("action", "abort");
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(unknown));
    }

    @Test
    void rejectsMalformedLaunchFields() {
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("0", "720", "false", "true", "0", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "-1", "false", "true", "0", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("wide", "720", "false", "true", "0", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "yes", "true", "0", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "1", "0", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "true", "-2", "1.0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "true", "0", "0")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "true", "0", "-1.5")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "true", "0", "NaN")));
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(launchProps("1280", "720", "false", "true", "0", "Infinity")));

        Properties missingHeight = new Properties();
        missingHeight.setProperty("action", "launch");
        missingHeight.setProperty("width", "1280");
        missingHeight.setProperty("fullscreen", "false");
        missingHeight.setProperty("sound", "true");
        assertThrows(IllegalArgumentException.class, () -> LaunchHandoff.parse(missingHeight));
    }

    @Test
    void readsFileDefaultsMissingToExitAndRejectsMalformedFile() throws IOException {
        Path missing = temp.resolve("absent.properties");
        assertEquals(LaunchHandoff.Action.EXIT, LaunchHandoff.read(missing).action());

        Path valid = temp.resolve("launch-handoff.properties");
        Files.writeString(valid, "action=launch\nwidth=2560\nheight=1440\nfullscreen=false\nsound=true\naaSamples=2\nscreenScale=1.5\n",
                StandardCharsets.UTF_8);
        LaunchHandoff handoff = LaunchHandoff.read(valid);
        assertEquals(LaunchHandoff.Action.LAUNCH, handoff.action());
        assertEquals(2560, handoff.width());
        assertEquals(1440, handoff.height());
        assertEquals(2, handoff.aaSamples());
        assertEquals(1.5, handoff.screenScale());

        Path malformed = temp.resolve("broken.properties");
        Files.writeString(malformed, "action=launch\nwidth=abc\nheight=720\nfullscreen=false\nsound=true\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> LaunchHandoff.read(malformed));

        Path badEscape = temp.resolve("bad-escape.properties");
        Files.writeString(badEscape, "action=\\uZZZZ\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> LaunchHandoff.read(badEscape));
    }

    private static Properties launchProps(String width, String height, String fullscreen, String sound,
                                          String aaSamples, String screenScale) {
        Properties props = new Properties();
        props.setProperty("action", "launch");
        props.setProperty("width", width);
        props.setProperty("height", height);
        props.setProperty("fullscreen", fullscreen);
        props.setProperty("sound", sound);
        props.setProperty("aaSamples", aaSamples);
        props.setProperty("screenScale", screenScale);
        return props;
    }

}
