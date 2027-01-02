package ssoptimizer.standalone.host;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.selectors.MatchResult;
import org.spongepowered.asm.mixin.injection.struct.MemberInfo;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MixinMemberInfoCasePatcherTest {

    public interface MemberInfoProbe {

        MatchResult match(@Nullable String selectorOwner, @Nullable String selectorName, @Nullable String selectorDesc,
                          @Nullable String candidateOwner, @Nullable String candidateName, @Nullable String candidateDesc);

    }

    public static final class DirectMemberInfoProbe implements MemberInfoProbe {

        @Override
        public MatchResult match(@Nullable String selectorOwner, @Nullable String selectorName, @Nullable String selectorDesc,
                                 @Nullable String candidateOwner, @Nullable String candidateName, @Nullable String candidateDesc) {
            return new MemberInfo(selectorName, selectorOwner, selectorDesc)
                    .matches(candidateOwner, candidateName, candidateDesc);
        }

    }

    @Test
    void patchedMemberInfoMatchesNamesCaseSensitively() throws IOException {
        byte[] originalMemberInfo = readClassBytes(MixinMemberInfoCasePatcher.TARGET_INTERNAL_NAME);
        byte[] patchedMemberInfo = MixinMemberInfoCasePatcher.patch(originalMemberInfo);
        byte[] probeBytes = readClassBytes(DirectMemberInfoProbe.class.getName().replace('.', '/'));

        ClassLoader isolated = new IsolatedProbeClassLoader(
                getClass().getClassLoader(),
                Map.of(
                        MemberInfo.class.getName(), patchedMemberInfo,
                        DirectMemberInfoProbe.class.getName(), probeBytes
                ),
                MemberInfoProbe.class.getName(),
                DirectMemberInfoProbe.class.getName()
        );
        MemberInfoProbe probe = ServiceLoader.load(MemberInfoProbe.class, isolated)
                .findFirst()
                .orElseThrow();

        assertEquals(MatchResult.EXACT_MATCH, probe.match(null, "OO0000", "F", null, "OO0000", "F"));
        assertEquals(MatchResult.NONE, probe.match(null, "OO0000", "F", null, "oO0000", "F"));
        assertEquals(MatchResult.NONE, probe.match(null, "ø00000", "F", null, "Ø00000", "F"));
        assertEquals(MatchResult.NONE, probe.match(
                null, "ö00000", "Lorg/lwjgl/util/vector/Vector2f;",
                null, "Ö00000", "Lorg/lwjgl/util/vector/Vector2f;"));
        assertEquals(MatchResult.NONE, probe.match(null, "oo0000", "()V", null, "OO0000", "()V"));
        assertEquals(MatchResult.EXACT_MATCH, probe.match(null, null, "F", null, "oO0000", "F"));
        assertEquals(MatchResult.NONE, probe.match(null, "OO0000", "F", null, "OO0000", "I"));
        assertEquals(MatchResult.NONE, probe.match("a/B", "OO0000", "F", "a/C", "OO0000", "F"));

        assertThrows(IllegalStateException.class, () -> MixinMemberInfoCasePatcher.patch(patchedMemberInfo));
    }

    private static byte[] readClassBytes(String internalName) throws IOException {
        try (InputStream in = MixinMemberInfoCasePatcherTest.class.getClassLoader()
                .getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                throw new IOException("缺少类字节码资源: " + internalName);
            }
            return in.readAllBytes();
        }
    }

    private static final class IsolatedProbeClassLoader extends ClassLoader {

        private final Map<String, byte[]> overrides;

        private final String serviceResource;
        private final byte[] serviceContent;

        private IsolatedProbeClassLoader(ClassLoader parent,
                                         Map<String, byte[]> overrides,
                                         String serviceName,
                                         String implName) {
            super(parent);
            this.overrides = overrides;
            this.serviceResource = "META-INF/services/" + serviceName;
            this.serviceContent = (implName + "\n").getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            byte[] bytes = overrides.get(name);
            if (bytes != null) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            if (serviceResource.equals(name)) {
                URL url = URL.of(URI.create("memory:///service"), new URLStreamHandler() {

                    @Override
                    protected URLConnection openConnection(URL u) {
                        return new URLConnection(u) {

                            @Override
                            public void connect() {
                            }

                            @Override
                            public InputStream getInputStream() {
                                return new ByteArrayInputStream(serviceContent);
                            }

                        };
                    }

                });
                return Collections.enumeration(List.of(url));
            }
            return super.getResources(name);
        }

    }

}
