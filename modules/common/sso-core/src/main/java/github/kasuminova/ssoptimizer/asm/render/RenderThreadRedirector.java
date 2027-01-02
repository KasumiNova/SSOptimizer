package github.kasuminova.ssoptimizer.asm.render;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassReaders;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 将 Launch 域类中的 LWJGL GL 调用重定向到渲染命令桥。
 * 调用方包含开放的游戏、模组与动态编译类集合，Mixin 无法逐类声明，故使用 ASM。
 * 仅改写桥已镜像的方法；GLSync、Drawable、SharedDrawable 的声明、调用描述符与帧类型必须同步替换，
 * System 域声明保持不变。invokedynamic 站点必须整体改写或整体保留，避免链接期类型不一致。
 */
public final class RenderThreadRedirector {

    private static final Logger LOGGER = Logger.getLogger(RenderThreadRedirector.class);

    private static final String LWJGL_PREFIX           = "org/lwjgl/opengl/";
    private static final byte[] LWJGL_PREFIX_BYTES     = LWJGL_PREFIX.getBytes(StandardCharsets.UTF_8);
    private static final String GLU_SPHERE_OWNER       = "org/lwjgl/util/glu/Sphere";
    private static final byte[] GLU_SPHERE_OWNER_BYTES = GLU_SPHERE_OWNER.getBytes(StandardCharsets.UTF_8);
    private static final String GLU_SPHERE_DRAW_NAME   = "draw";
    private static final String GLU_SPHERE_DRAW_DESC   = "(FII)V";
    private static final String GLU_SUPPORT_OWNER      = "github/kasuminova/flare2d/bridge/opengl/state/GluSupport";
    private static final String GLU_SUPPORT_DRAW_DESC  = "(Lorg/lwjgl/util/glu/Sphere;FII)V";
    private static final String BRIDGE_PREFIX          = "github/kasuminova/flare2d/bridge/opengl/mirror/";
    private static final String BRIDGE_PACKAGE         = "github/kasuminova/flare2d/bridge/opengl/";
    private static final String SYSTEM_LWJGL_PREFIX    = "org/lwjgl/";

    private static final String MIRROR_LIST_RESOURCE = "META-INF/ssoptimizer-gl-mirrors.list";

    private static final Map<String, String> TYPE_REMAP = new HashMap<>();

    static {
        for (String simpleName : new String[] {"GLSync", "Drawable", "SharedDrawable"}) {
            TYPE_REMAP.put('L' + LWJGL_PREFIX + simpleName + ';',
                    'L' + BRIDGE_PREFIX + simpleName + ';');
        }
    }

    private static volatile @Nullable Map<String, String>      ownerRemap;
    private static volatile @Nullable Map<String, Set<String>> mirrorTable;

    private static volatile @Nullable String cachedRedirectFingerprint;

    private static final Set<String> WARNED_UNMIRRORED = ConcurrentHashMap.newKeySet();

    private RenderThreadRedirector() {
    }

    /**
     * 返回当前重定向目标包名与镜像清单的 SHA-256 指纹，供脚本磁盘缓存校验。
     * 任一目标包名、类型替换表或镜像清单变化时指纹都会改变，避免复用旧版重定向字节码。
     */
    public static String redirectFingerprint() {
        String existing = cachedRedirectFingerprint;
        if (existing != null) {
            return existing;
        }
        synchronized (RenderThreadRedirector.class) {
            existing = cachedRedirectFingerprint;
            if (existing != null) {
                return existing;
            }
            final MessageDigest digest = Digests.sha256();
            Digests.updateUtf8(digest, "sso-redirect-v1");
            Digests.updateUtf8(digest, BRIDGE_PREFIX);
            Digests.updateUtf8(digest, BRIDGE_PACKAGE);
            Digests.updateUtf8(digest, GLU_SUPPORT_OWNER);
            Digests.updateUtf8(digest, GLU_SUPPORT_DRAW_DESC);
            final List<String> typeKeys = new ArrayList<>(TYPE_REMAP.keySet());
            Collections.sort(typeKeys);
            for (final String key : typeKeys) {
                Digests.updateUtf8(digest, key);
                final String remapped = TYPE_REMAP.get(key);
                if (remapped != null) {
                    Digests.updateUtf8(digest, remapped);
                }
            }
            final ClassLoader loader = RenderThreadRedirector.class.getClassLoader();
            if (loader != null) {
                try (InputStream in = loader.getResourceAsStream(MIRROR_LIST_RESOURCE)) {
                    if (in != null) {
                        final byte[] listBytes = in.readAllBytes();
                        digest.update(listBytes);
                    } else {
                        Digests.updateUtf8(digest, "mirror-list-missing");
                    }
                } catch (IOException e) {
                    LOGGER.warn("[SSOptimizer] 读取 GL 镜像清单计算指纹失败，改用基础规则指纹", e);
                    Digests.updateUtf8(digest, "mirror-list-io-error");
                }
            }
            existing = Digests.hex(digest.digest());
            cachedRedirectFingerprint = existing;
            return existing;
        }
    }

    public static byte[] redirect(final @Nullable String internalClassName, final byte[] classBytes) {
        if (internalClassName != null && isExcluded(internalClassName.replace('.', '/'))) {
            return classBytes;
        }
        if (!containsRedirectableReference(classBytes)) {
            return classBytes;
        }

        final MirrorTables tables = ensureMirrorTable();

        ClassReader reader = new ClassReader(classBytes);
        if (internalClassName == null && isExcluded(reader.getClassName())) {
            return classBytes;
        }

        final String resolvedName = internalClassName != null ? internalClassName : reader.getClassName();
        final RedirectPass pass = AsmClassReaders.acceptSkippingCorruptDebug(
                reader,
                resolvedName,
                0,
                () -> new RedirectPass(reader, tables),
                RedirectPass::visitor
        );
        return pass.visitor.modified ? pass.writer.toByteArray() : classBytes;
    }

    private record MirrorTables(Map<String, String> ownerRemap, Map<String, Set<String>> mirrorTable) {
    }

    private static final class RedirectPass {

        private final ClassWriter          writer;
        private final RedirectClassVisitor visitor;

        private RedirectPass(final ClassReader reader, final MirrorTables tables) {
            this.writer = new ClassWriter(reader, 0);
            this.visitor = new RedirectClassVisitor(this.writer, tables);
        }

        private RedirectClassVisitor visitor() {
            return visitor;
        }

    }

    public static @Nullable Map<String, byte[]> redirectAll(final @Nullable Map<String, byte[]> bytecodes) {
        if (bytecodes == null || bytecodes.isEmpty()) {
            return bytecodes;
        }
        Map<String, byte[]> result = new LinkedHashMap<>(bytecodes.size());
        boolean any = false;
        for (Map.Entry<String, byte[]> entry : bytecodes.entrySet()) {
            byte[] rewritten = redirect(entry.getKey(), entry.getValue());
            any |= rewritten != entry.getValue();
            result.put(entry.getKey(), rewritten);
        }
        return any ? result : bytecodes;
    }

    static boolean isExcluded(final String internalClassName) {
        return internalClassName.startsWith(LWJGL_PREFIX)
                || internalClassName.startsWith(BRIDGE_PACKAGE)
                || internalClassName.startsWith("github/kasuminova/ssoptimizer/bootstrap/")
                || internalClassName.startsWith("github/kasuminova/ssoptimizer/asm/");
    }

    private static boolean containsRedirectableReference(final byte[] bytes) {
        return containsBytes(bytes, LWJGL_PREFIX_BYTES) || containsBytes(bytes, GLU_SPHERE_OWNER_BYTES);
    }

    private static boolean containsBytes(final byte[] bytes, final byte[] needle) {
        outer : for (int i = 0; i <= bytes.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (bytes[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static String remapType(final String internalName) {
        switch (internalName) {
            case "org/lwjgl/opengl/GLSync" :
                return BRIDGE_PREFIX + "GLSync";
            case "org/lwjgl/opengl/Drawable" :
                return BRIDGE_PREFIX + "Drawable";
            case "org/lwjgl/opengl/SharedDrawable" :
                return BRIDGE_PREFIX + "SharedDrawable";
            default :
                return internalName;
        }
    }

    private static String remapDescriptor(final String desc) {
        String result = desc;
        for (Map.Entry<String, String> entry : TYPE_REMAP.entrySet()) {
            if (result.contains(entry.getKey())) {
                result = result.replace(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private static MirrorTables ensureMirrorTable() {
        Map<String, String> existingOwners = ownerRemap;
        Map<String, Set<String>> existingMirrors = mirrorTable;
        if (existingOwners != null && existingMirrors != null) {
            return new MirrorTables(existingOwners, existingMirrors);
        }
        synchronized (RenderThreadRedirector.class) {
            existingOwners = ownerRemap;
            existingMirrors = mirrorTable;
            if (existingOwners == null || existingMirrors == null) {
                List<String> mirroredNames = loadMirroredClassNames();
                Map<String, String> owners = new HashMap<>(mirroredNames.size() * 2);
                for (String simpleName : mirroredNames) {
                    owners.put(LWJGL_PREFIX + simpleName, BRIDGE_PREFIX + simpleName);
                }
                Map<String, Set<String>> mirrors = buildMirrorTable(mirroredNames);
                ownerRemap = owners;
                mirrorTable = mirrors;
                existingOwners = owners;
                existingMirrors = mirrors;
                int total = 0;
                for (Set<String> methods : mirrors.values()) {
                    total += methods.size();
                }
                LOGGER.debug("[SSOptimizer] 渲染线程重定向镜像表就绪：" + total + " 个方法");
            }
            return new MirrorTables(existingOwners, existingMirrors);
        }
    }

    private static List<String> loadMirroredClassNames() {
        ClassLoader loader = RenderThreadRedirector.class.getClassLoader();
        if (loader == null) {
            throw new IllegalStateException("[SSOptimizer] 无法获取加载 GL 镜像清单的 ClassLoader");
        }
        try (InputStream in = loader.getResourceAsStream(MIRROR_LIST_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("[SSOptimizer] GL 镜像类名清单缺失: " + MIRROR_LIST_RESOURCE);
            }
            List<String> names = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        names.add(trimmed);
                    }
                }
            }
            return names;
        } catch (IOException e) {
            throw new IllegalStateException("[SSOptimizer] 读取 GL 镜像类名清单失败: " + MIRROR_LIST_RESOURCE, e);
        }
    }

    /**
     * 镜像表必须包含 bridge 继承链上的全部方法，链上资源缺失时直接报错。
     */
    private static Map<String, Set<String>> buildMirrorTable(final List<String> mirroredClassNames) {
        Map<String, Set<String>> table = new HashMap<>();
        ClassLoader loader = RenderThreadRedirector.class.getClassLoader();
        if (loader == null) {
            throw new IllegalStateException("[SSOptimizer] 无法获取加载 bridge 类资源的 ClassLoader");
        }
        for (String simpleName : mirroredClassNames) {
            Set<String> methods = new HashSet<>();
            String internalName = BRIDGE_PREFIX + simpleName;
            while (internalName != null && internalName.startsWith(BRIDGE_PREFIX)) {
                String resource = internalName + ".class";
                final Set<String> collected = methods;
                final @Nullable String[] superName = new @Nullable String[1];
                try (InputStream in = loader.getResourceAsStream(resource)) {
                    if (in == null) {
                        throw new IllegalStateException("[SSOptimizer] bridge 类资源缺失: " + resource);
                    }
                    new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9, null) {

                        @Override
                        public void visit(int version, int access, String name, @Nullable String signature,
                                          @Nullable String superNameArg, String @Nullable [] interfaces) {
                            superName[0] = superNameArg;
                        }

                        @Override
                        public @Nullable MethodVisitor visitMethod(int access, String name, String desc,
                                                                   @Nullable String signature,
                                                                   String @Nullable [] exceptions) {
                            collected.add(name + desc);
                            return null;
                        }

                    }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                } catch (IOException e) {
                    throw new IllegalStateException("[SSOptimizer] 读取 bridge 类资源失败: " + resource, e);
                }
                internalName = superName[0];
            }
            table.put(simpleName, methods);
        }
        return table;
    }

    private static void warnUnmirrored(final String className, final String owner,
                                       final String name, final String desc) {
        if (WARNED_UNMIRRORED.add(owner + '.' + name + desc)) {
            LOGGER.warn("[SSOptimizer] GL 调用未镜像，分离模式下将在无 context 的调用线程执行真实 GL"
                    + "（崩溃风险/覆盖面缺口）：" + owner + '.' + name + desc + "（首见于 " + className + "）");
        }
    }

    private static final class RedirectClassVisitor extends ClassVisitor {

        private final MirrorTables tables;

        private boolean modified;
        private String  className = "";

        RedirectClassVisitor(final ClassWriter writer, final MirrorTables tables) {
            super(Opcodes.ASM9, writer);
            this.tables = tables;
        }

        @Override
        public void visit(int version, int access, String name, @Nullable String signature,
                          @Nullable String superName, String @Nullable [] interfaces) {
            this.className = name;
            String remappedSignature = signature == null ? null : remapDescriptor(signature);
            String remappedSuper = superName == null ? null : remapType(superName);
            String[] remappedInterfaces = null;
            if (interfaces != null) {
                String[] copy = interfaces;
                for (int i = 0; i < interfaces.length; i++) {
                    String remapped = remapType(interfaces[i]);
                    if (!remapped.equals(interfaces[i])) {
                        if (copy == interfaces) {
                            copy = interfaces.clone();
                        }
                        copy[i] = remapped;
                    }
                }
                remappedInterfaces = copy;
            }
            if ((remappedSignature != null && !remappedSignature.equals(signature))
                    || (remappedSuper != null && !remappedSuper.equals(superName))
                    || remappedInterfaces != interfaces) {
                modified = true;
            }
            super.visit(version, access, name, remappedSignature, remappedSuper, remappedInterfaces);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String desc,
                                       @Nullable String signature, @Nullable Object value) {
            String remappedDesc = remapDescriptor(desc);
            String remappedSignature = signature == null ? null : remapDescriptor(signature);
            if (!remappedDesc.equals(desc)
                    || (remappedSignature != null && !remappedSignature.equals(signature))) {
                modified = true;
            }
            return super.visitField(access, name, remappedDesc, remappedSignature, value);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String desc,
                                         @Nullable String signature, String @Nullable [] exceptions) {
            String remappedDesc = remapDescriptor(desc);
            String remappedSignature = signature == null ? null : remapDescriptor(signature);
            if (!remappedDesc.equals(desc)
                    || (remappedSignature != null && !remappedSignature.equals(signature))) {
                modified = true;
            }
            MethodVisitor delegate = super.visitMethod(access, name, remappedDesc,
                    remappedSignature, exceptions);
            return new RedirectMethodVisitor(delegate, className, this, tables);
        }

    }

    private static final class RedirectMethodVisitor extends MethodVisitor {

        private final String className;

        private final RedirectClassVisitor classVisitor;
        private final MirrorTables         tables;

        RedirectMethodVisitor(final MethodVisitor delegate, final String className,
                              final RedirectClassVisitor classVisitor, final MirrorTables tables) {
            super(Opcodes.ASM9, delegate);
            this.className = className;
            this.classVisitor = classVisitor;
            this.tables = tables;
        }

        @Override
        public void visitMethodInsn(int opcode, String ownerName, String name, String desc, boolean itf) {
            // GLU Sphere 的整段绘制入队，System 域内部调用无法经 owner 改写覆盖。
            if (opcode == Opcodes.INVOKEVIRTUAL && GLU_SPHERE_OWNER.equals(ownerName)
                    && GLU_SPHERE_DRAW_NAME.equals(name) && GLU_SPHERE_DRAW_DESC.equals(desc)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, GLU_SUPPORT_OWNER,
                        "enqueueSphereDraw", GLU_SUPPORT_DRAW_DESC, false);
                classVisitor.modified = true;
                return;
            }
            String bridgeOwner = tables.ownerRemap().get(ownerName);
            if (bridgeOwner == null) {
                // System 域 owner 的声明不改写，调用描述符保持原样。
                if (!ownerName.startsWith(SYSTEM_LWJGL_PREFIX)) {
                    String remappedModDesc = remapDescriptor(desc);
                    if (!remappedModDesc.equals(desc)) {
                        super.visitMethodInsn(opcode, ownerName, name, remappedModDesc, itf);
                        classVisitor.modified = true;
                        return;
                    }
                }
                super.visitMethodInsn(opcode, ownerName, name, desc, itf);
                return;
            }
            String remappedDesc = remapDescriptor(desc);
            Set<String> mirrored = tables.mirrorTable().get(bridgeOwner.substring(BRIDGE_PREFIX.length()));
            if (mirrored != null && mirrored.contains(name + remappedDesc)) {
                super.visitMethodInsn(opcode, bridgeOwner, name, remappedDesc, itf);
                classVisitor.modified = true;
            } else {
                warnUnmirrored(className, ownerName, name, desc);
                super.visitMethodInsn(opcode, ownerName, name, desc, itf);
            }
        }

        @Override
        public void visitFieldInsn(int opcode, String ownerName, String name, String desc) {
            // GL 字段访问的 owner 不改写，bridge 类未声明这些字段。
            if (tables.ownerRemap().containsKey(ownerName)) {
                warnUnmirrored(className, ownerName, name, desc);
                super.visitFieldInsn(opcode, ownerName, name, desc);
                return;
            }
            if (!ownerName.startsWith(SYSTEM_LWJGL_PREFIX)) {
                String remappedDesc = remapDescriptor(desc);
                if (!remappedDesc.equals(desc)) {
                    super.visitFieldInsn(opcode, ownerName, name, remappedDesc);
                    classVisitor.modified = true;
                    return;
                }
            }
            super.visitFieldInsn(opcode, ownerName, name, desc);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object @Nullable [] local, int numStack, Object @Nullable [] stack) {
            // 帧中的身份类型名须与改写后的局部变量和操作数栈类型同步。
            super.visitFrame(type, numLocal, remapFrameEntries(local), numStack, remapFrameEntries(stack));
        }

        private Object @Nullable [] remapFrameEntries(final Object @Nullable [] entries) {
            if (entries == null) {
                return null;
            }
            Object[] remapped = entries;
            for (int i = 0; i < entries.length; i++) {
                if (entries[i] instanceof String typeName) {
                    String mapped = remapType(typeName);
                    if (!mapped.equals(typeName)) {
                        if (remapped == entries) {
                            remapped = entries.clone();
                        }
                        remapped[i] = mapped;
                        classVisitor.modified = true;
                    }
                }
            }
            return remapped;
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            String remapped = remapType(type);
            if (!remapped.equals(type)) {
                super.visitTypeInsn(opcode, remapped);
                classVisitor.modified = true;
            } else {
                super.visitTypeInsn(opcode, type);
            }
        }

        @Override
        public void visitLdcInsn(Object value) {
            // 字符串字面量不改写，仅替换对象身份类型的 Type 字面量。
            if (value instanceof Type type && type.getSort() == Type.OBJECT) {
                String remapped = remapType(type.getInternalName());
                if (!remapped.equals(type.getInternalName())) {
                    super.visitLdcInsn(Type.getObjectType(remapped));
                    classVisitor.modified = true;
                    return;
                }
            }
            super.visitLdcInsn(value);
        }

        @Override
        public void visitMultiANewArrayInsn(String desc, int numDimensions) {
            String remapped = remapDescriptor(desc);
            if (!remapped.equals(desc)) {
                super.visitMultiANewArrayInsn(remapped, numDimensions);
                classVisitor.modified = true;
            } else {
                super.visitMultiANewArrayInsn(desc, numDimensions);
            }
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String desc, Handle bsm, Object... bsmArgs) {
            String remappedDesc = remapDescriptor(desc);
            // indy 描述符、Handle 与 Type 参数必须整站一致改写或保留。
            boolean keepWholeSite = false;
            for (Object arg : bsmArgs) {
                if (!(arg instanceof Handle handle)) {
                    continue;
                }
                String remappedHandleDesc = remapDescriptor(handle.getDesc());
                if (remappedHandleDesc.equals(handle.getDesc())) {
                    continue;
                }
                if (willRemapHandle(handle, remappedHandleDesc)) {
                    continue;
                }
                keepWholeSite = true;
                break;
            }
            Object[] remappedArgs = bsmArgs;
            for (int i = 0; i < bsmArgs.length; i++) {
                Object arg = bsmArgs[i];
                if (arg instanceof Type type) {
                    if (keepWholeSite) {
                        continue;
                    }
                    String remappedTypeDesc = remapDescriptor(type.getDescriptor());
                    if (!remappedTypeDesc.equals(type.getDescriptor())) {
                        if (remappedArgs == bsmArgs) {
                            remappedArgs = bsmArgs.clone();
                        }
                        remappedArgs[i] = Type.getType(remappedTypeDesc);
                    }
                } else if (arg instanceof Handle handle) {
                    String remappedHandleDesc = remapDescriptor(handle.getDesc());
                    String bridgeOwner = tables.ownerRemap().get(handle.getOwner());
                    if (bridgeOwner != null) {
                        // 未镜像 Handle 保留原 owner，避免链接到 bridge 类中不存在的方法。
                        Set<String> mirrored = tables.mirrorTable().get(bridgeOwner.substring(BRIDGE_PREFIX.length()));
                        if (mirrored != null && mirrored.contains(handle.getName() + remappedHandleDesc)) {
                            if (remappedArgs == bsmArgs) {
                                remappedArgs = bsmArgs.clone();
                            }
                            remappedArgs[i] = new Handle(handle.getTag(), bridgeOwner, handle.getName(),
                                    remappedHandleDesc, handle.isInterface());
                        } else {
                            warnUnmirrored(className, handle.getOwner(), handle.getName(), handle.getDesc());
                        }
                    } else if (!handle.getOwner().startsWith(SYSTEM_LWJGL_PREFIX)
                            && !remappedHandleDesc.equals(handle.getDesc()) && !keepWholeSite) {
                        if (remappedArgs == bsmArgs) {
                            remappedArgs = bsmArgs.clone();
                        }
                        remappedArgs[i] = new Handle(handle.getTag(), handle.getOwner(), handle.getName(),
                                remappedHandleDesc, handle.isInterface());
                    }
                }
            }
            boolean changed = (!keepWholeSite && !remappedDesc.equals(desc)) || remappedArgs != bsmArgs;
            super.visitInvokeDynamicInsn(name, keepWholeSite ? desc : remappedDesc, bsm, remappedArgs);
            if (changed) {
                classVisitor.modified = true;
            }
        }

        /**
         * 未镜像的 System 域 Handle 保留，其余 Handle 随声明同步改写。
         */
        private boolean willRemapHandle(final Handle handle, final String remappedHandleDesc) {
            if (handle.getOwner().startsWith(SYSTEM_LWJGL_PREFIX)) {
                String bridgeOwner = tables.ownerRemap().get(handle.getOwner());
                if (bridgeOwner == null) {
                    return false;
                }
                Set<String> mirrored = tables.mirrorTable().get(bridgeOwner.substring(BRIDGE_PREFIX.length()));
                return mirrored != null && mirrored.contains(handle.getName() + remappedHandleDesc);
            }
            return true;
        }

    }

}
