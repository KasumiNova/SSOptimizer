package github.kasuminova.ssoptimizer.common.debug;

import net.minecraft.launchwrapper.LaunchClassLoader;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptCompilerClasspathTest {

    @Test
    void unwrapsFileAndJarFileUrls() throws Exception {
        final File jar = new File("/tmp/path with space/starfarer.api.jar").getAbsoluteFile();
        final URL fileUrl = jar.toURI().toURL();
        final URL jarUrl = URI.create("jar:" + fileUrl.toExternalForm() + "!/").toURL();
        final URL nestedJarUrl = URI.create("jar:" + fileUrl.toExternalForm() + "!/com/fs/Global.class").toURL();

        assertEquals(jar.getAbsolutePath(), ScriptCompiler.toClasspathEntry(fileUrl));
        assertEquals(jar.getAbsolutePath(), ScriptCompiler.toClasspathEntry(jarUrl));
        assertEquals(jar.getAbsolutePath(), ScriptCompiler.toClasspathEntry(nestedJarUrl));
        assertNull(ScriptCompiler.toClasspathEntry(URI.create("https://example.com/a.jar").toURL()));
        assertNull(ScriptCompiler.toClasspathEntry(null));
    }

    @Test
    void collectsLaunchClassLoaderSourcesAndJarProtocolUrls() throws Exception {
        final File apiJar = new File("/tmp/sso-test/starfarer.api.jar").getAbsoluteFile();
        final File payloadJar = new File("/tmp/sso-test/payload.jar").getAbsoluteFile();
        final File parentJar = new File("/tmp/sso-test/parent.jar").getAbsoluteFile();

        try (URLClassLoader parent = new URLClassLoader(
                new URL[]{URI.create("jar:" + parentJar.toURI().toURL().toExternalForm() + "!/").toURL()},
                null)) {
            final LaunchClassLoader launch = new LaunchClassLoader(new URL[0]);
            launch.getSources().add(apiJar.toURI().toURL());
            launch.addSilentURL(URI.create("jar:" + payloadJar.toURI().toURL().toExternalForm() + "!/").toURL());

            final List<String> fromLaunch = List.of(
                    ScriptCompiler.compilationClasspath(launch, "").split(File.pathSeparator));
            assertTrue(fromLaunch.contains(apiJar.getAbsolutePath()));
            assertTrue(fromLaunch.contains(payloadJar.getAbsolutePath()));

            final List<String> fromParent = List.of(
                    ScriptCompiler.compilationClasspath(parent, "").split(File.pathSeparator));
            assertTrue(fromParent.contains(parentJar.getAbsolutePath()));
        }
    }
}
