// RetroFuturaBootstrap 1.0.12 的独立版构建补丁。依据 LGPL-3.0 分发。
import com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader;
import com.gtnewhorizons.retrofuturabootstrap.api.ExtensibleClassLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class PatchRfbDelegation implements Opcodes {
    private static final String SYSTEM = "com/gtnewhorizons/retrofuturabootstrap/RfbSystemClassLoader";
    private static final String LAUNCH = "net/minecraft/launchwrapper/LaunchClassLoader";
    private static final String URL_LOADER_SUPER = "com/gtnewhorizons/retrofuturabootstrap/URLClassLoaderWithUtilities";
    private static final String CHILD = "com/gtnewhorizons/retrofuturabootstrap/api/ExtensibleClassLoader";
    private static final String FIND_CLASS = "(Ljava/lang/String;)Ljava/lang/Class;";
    private static final String GET_URLS = "()[Ljava/net/URL;";
    private static final String GET_RESOURCE = "(Ljava/lang/String;)Ljava/net/URL;";
    private static final String GET_RESOURCES = "(Ljava/lang/String;)Ljava/util/Enumeration;";

    public static void main(String[] args) throws IOException {
        if (args.length == 2 && "--verify".equals(args[0])) {
            verifyRuntime(Path.of(args[1]));
            return;
        }
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("用法: PatchRfbDelegation <inputJar> <outputJar> [sourceFile]");
        }
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Files.createDirectories(output.getParent());
        final byte[] patchedSystem;
        final byte[] patchedLaunch;
        try (var source = new ZipFile(input.toFile())) {
            var systemClass = source.getEntry(SYSTEM + ".class");
            if (systemClass == null) throw new IOException("RFB 缺少 SystemClassLoader: " + input);
            var launchClass = source.getEntry(LAUNCH + ".class");
            if (launchClass == null) throw new IOException("RFB 缺少 LaunchClassLoader: " + input);
            try (var stream = source.getInputStream(systemClass)) {
                patchedSystem = patch(stream.readAllBytes());
            }
            try (var stream = source.getInputStream(launchClass)) {
                patchedLaunch = patchLaunchClassLoader(stream.readAllBytes());
            }
            verifyPatchedBytecode(patchedSystem, patchedLaunch);
            try (var target = new ZipOutputStream(Files.newOutputStream(output))) {
                var entries = source.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var next = new ZipEntry(entry.getName());
                    next.setTime(entry.getTime());
                    target.putNextEntry(next);
                    if (entry.getName().equals(systemClass.getName())) {
                        target.write(patchedSystem);
                    } else if (entry.getName().equals(launchClass.getName())) {
                        target.write(patchedLaunch);
                    } else if (!entry.isDirectory()) {
                        try (var stream = source.getInputStream(entry)) {
                            stream.transferTo(target);
                        }
                    }
                    target.closeEntry();
                }
            }
        }
        if (args.length == 3) {
            runRuntimeVerification(input, output, Path.of(args[2]));
        }
    }

    private static final String APPEND_INSTRUMENTATION = "(Ljava/lang/String;)V";
    private static final String CLEAR_NEGATIVE_CACHES = "rfb$clearNegativeCaches";

    /**
     * 修改 {@code LaunchClassLoader}：
     * <ul>
     *   <li>覆写 {@code getURLs()} 返回公开的 {@code sources}，隐藏通过 {@code addSilentURL} 挂载的内部视图。</li>
     *   <li>在 {@code findCachedClass} 和 {@code findClass} 未命中 {@code cachedClasses} 时查询 {@code ClassLoader.findLoadedClass}，识别绕过 RFB 缓存定义的动态内存类。</li>
     *   <li>在 {@code findClass} 未命中自身类路径时延迟无来源包校验，并向 {@code rfb$parent} 回退，保持单一定义域。</li>
     *   <li>补充 {@code getResource}/{@code getResources} 对 {@code rfb$parent} 的回退，以及清理负缓存的 {@code rfb$clearNegativeCaches()}。</li>
     * </ul>
     */
    private static byte[] patchLaunchClassLoader(byte[] original) {
        var reader = new ClassReader(original);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES);
        final boolean[] hasSourcesField = {false};
        final boolean[] hasRfbParentField = {false};
        final boolean[] hasInvalidClassesField = {false};
        final boolean[] hasNegativeResourceCacheField = {false};
        final boolean[] alreadyDefinesGetUrls = {false};
        final boolean[] alreadyDefinesGetResource = {false};
        final boolean[] alreadyDefinesGetResources = {false};
        final boolean[] alreadyDefinesClearCaches = {false};
        final boolean[] patchedFindCachedClass = {false};
        final boolean[] patchedFindClass = {false};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if ("sources".equals(name) && "Ljava/util/List;".equals(descriptor)) {
                    hasSourcesField[0] = true;
                } else if ("rfb$parent".equals(name) && ("L" + SYSTEM + ";").equals(descriptor)) {
                    hasRfbParentField[0] = true;
                } else if ("invalidClasses".equals(name) && "Ljava/util/Set;".equals(descriptor)) {
                    hasInvalidClassesField[0] = true;
                } else if ("negativeResourceCache".equals(name) && "Ljava/util/Set;".equals(descriptor)) {
                    hasNegativeResourceCacheField[0] = true;
                }
                return super.visitField(access, name, descriptor, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if ("getURLs".equals(name) && GET_URLS.equals(descriptor)) {
                    alreadyDefinesGetUrls[0] = true;
                } else if ("getResource".equals(name) && GET_RESOURCE.equals(descriptor)) {
                    alreadyDefinesGetResource[0] = true;
                } else if ("getResources".equals(name) && GET_RESOURCES.equals(descriptor)) {
                    alreadyDefinesGetResources[0] = true;
                } else if (CLEAR_NEGATIVE_CACHES.equals(name) && "()V".equals(descriptor)) {
                    alreadyDefinesClearCaches[0] = true;
                }
                var next = super.visitMethod(access, name, descriptor, signature, exceptions);
                if ("findCachedClass".equals(name) && FIND_CLASS.equals(descriptor)) {
                    patchedFindCachedClass[0] = true;
                    return new MethodNode(ASM9, access, name, descriptor, signature, exceptions) {
                        @Override
                        public void visitEnd() {
                            patchFindCachedClass(this, LAUNCH);
                            accept(next);
                        }
                    };
                }
                if (!"findClass".equals(name) || !FIND_CLASS.equals(descriptor)) {
                    return next;
                }
                patchedFindClass[0] = true;
                return new MethodNode(ASM9, access, name, descriptor, signature, exceptions) {
                    @Override
                    public void visitEnd() {
                        patchLaunchFindClass(this);
                        accept(next);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (!hasSourcesField[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 LaunchClassLoader 缺少 sources 字段");
                }
                if (!hasRfbParentField[0] || !hasInvalidClassesField[0] || !hasNegativeResourceCacheField[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 LaunchClassLoader 缺少 rfb$parent 或负缓存字段");
                }
                if (!patchedFindCachedClass[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 LaunchClassLoader 缺少 findCachedClass 方法");
                }
                if (!patchedFindClass[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 LaunchClassLoader 缺少 findClass 方法");
                }
                if (!alreadyDefinesGetUrls[0]) {
                    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "getURLs", GET_URLS, null, null);
                    mv.visitCode();
                    var fallback = new Label();
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, LAUNCH, "sources", "Ljava/util/List;");
                    mv.visitVarInsn(ASTORE, 1);
                    mv.visitVarInsn(ALOAD, 1);
                    mv.visitJumpInsn(IFNULL, fallback);
                    mv.visitVarInsn(ALOAD, 1);
                    mv.visitInsn(ICONST_0);
                    mv.visitTypeInsn(ANEWARRAY, "java/net/URL");
                    mv.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "toArray", "([Ljava/lang/Object;)[Ljava/lang/Object;", true);
                    mv.visitTypeInsn(CHECKCAST, "[Ljava/net/URL;");
                    mv.visitInsn(ARETURN);
                    mv.visitLabel(fallback);
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitMethodInsn(INVOKESPECIAL, URL_LOADER_SUPER, "getURLs", GET_URLS, false);
                    mv.visitInsn(ARETURN);
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                }
                if (!alreadyDefinesGetResource[0]) {
                    emitLaunchGetResource(cv);
                }
                if (!alreadyDefinesGetResources[0]) {
                    emitLaunchGetResources(cv);
                }
                if (!alreadyDefinesClearCaches[0]) {
                    emitLaunchClearNegativeCaches(cv);
                }
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }

    private static void emitLaunchGetResource(ClassVisitor cv) {
        MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "getResource", GET_RESOURCE, null, null);
        mv.visitCode();
        var notFoundLocally = new Label();
        var noParent = new Label();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKESPECIAL, URL_LOADER_SUPER, "getResource", GET_RESOURCE, false);
        mv.visitVarInsn(ASTORE, 2);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitJumpInsn(IFNULL, notFoundLocally);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitInsn(ARETURN);
        mv.visitLabel(notFoundLocally);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, LAUNCH, "rfb$parent", "L" + SYSTEM + ";");
        mv.visitVarInsn(ASTORE, 3);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitJumpInsn(IFNULL, noParent);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKEVIRTUAL, SYSTEM, "findResource", GET_RESOURCE, false);
        mv.visitInsn(ARETURN);
        mv.visitLabel(noParent);
        mv.visitInsn(ACONST_NULL);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitLaunchGetResources(ClassVisitor cv) {
        MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "getResources", GET_RESOURCES,
                "(Ljava/lang/String;)Ljava/util/Enumeration<Ljava/net/URL;>;",
                new String[]{"java/io/IOException"});
        mv.visitCode();
        var returnOwn = new Label();
        var combine = new Label();
        var ownLoop = new Label();
        var parentLoop = new Label();
        var finish = new Label();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKESPECIAL, URL_LOADER_SUPER, "getResources", GET_RESOURCES, false);
        mv.visitVarInsn(ASTORE, 2);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, LAUNCH, "rfb$parent", "L" + SYSTEM + ";");
        mv.visitVarInsn(ASTORE, 3);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitJumpInsn(IFNULL, returnOwn);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKEVIRTUAL, SYSTEM, "findResources", GET_RESOURCES, false);
        mv.visitVarInsn(ASTORE, 4);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, returnOwn);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFNE, combine);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitInsn(ARETURN);
        mv.visitLabel(combine);
        mv.visitTypeInsn(NEW, "java/util/LinkedHashMap");
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESPECIAL, "java/util/LinkedHashMap", "<init>", "()V", false);
        mv.visitVarInsn(ASTORE, 5);
        mv.visitLabel(ownLoop);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, parentLoop);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "nextElement", "()Ljava/lang/Object;", true);
        mv.visitTypeInsn(CHECKCAST, "java/net/URL");
        mv.visitVarInsn(ASTORE, 6);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URL", "toExternalForm", "()Ljava/lang/String;", false);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "putIfAbsent", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitInsn(POP);
        mv.visitJumpInsn(GOTO, ownLoop);
        mv.visitLabel(parentLoop);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, finish);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "nextElement", "()Ljava/lang/Object;", true);
        mv.visitTypeInsn(CHECKCAST, "java/net/URL");
        mv.visitVarInsn(ASTORE, 6);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URL", "toExternalForm", "()Ljava/lang/String;", false);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "putIfAbsent", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitInsn(POP);
        mv.visitJumpInsn(GOTO, parentLoop);
        mv.visitLabel(finish);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "values", "()Ljava/util/Collection;", false);
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Collections", "enumeration", "(Ljava/util/Collection;)Ljava/util/Enumeration;", false);
        mv.visitInsn(ARETURN);
        mv.visitLabel(returnOwn);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitLaunchClearNegativeCaches(ClassVisitor cv) {
        MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, CLEAR_NEGATIVE_CACHES, "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, LAUNCH, "invalidClasses", "Ljava/util/Set;");
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Set", "clear", "()V", true);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, LAUNCH, "negativeResourceCache", "Ljava/util/Set;");
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Set", "clear", "()V", true);
        mv.visitInsn(RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void patchLaunchFindClass(MethodNode method) {
        LabelNode afterCacheMiss = null;
        VarInsnNode launchSource = null;
        MethodInsnNode unsealedPackage = null;
        AbstractInsnNode invalidAddStart = null;
        JumpInsnNode hasBytes = null;
        for (var instruction : method.instructions) {
            if (afterCacheMiss == null
                    && instruction instanceof FieldInsnNode field
                    && field.getOpcode() == GETFIELD
                    && field.owner.equals(LAUNCH)
                    && "cachedClasses".equals(field.name)) {
                var loadName = nextInstruction(field);
                var mapGet = nextInstruction(loadName);
                var cast = nextInstruction(mapGet);
                var storeCached = nextInstruction(cast);
                var reloadCached = nextInstruction(storeCached);
                var missJump = nextInstruction(reloadCached);
                if (loadName instanceof VarInsnNode nameVar && nameVar.getOpcode() == ALOAD && nameVar.var == 1
                        && mapGet instanceof MethodInsnNode getCall && "get".equals(getCall.name)
                        && cast.getOpcode() == CHECKCAST
                        && storeCached instanceof VarInsnNode storeVar && storeVar.getOpcode() == ASTORE
                        && reloadCached instanceof VarInsnNode reloadVar && reloadVar.getOpcode() == ALOAD && reloadVar.var == storeVar.var
                        && missJump instanceof JumpInsnNode jump && jump.getOpcode() == IFNULL
                        && nextInstruction(jump.label).getOpcode() == ICONST_1) {
                    afterCacheMiss = jump.label;
                }
            }
            if (instruction instanceof MethodInsnNode call) {
                if (call.owner.equals(LAUNCH) && call.name.equals("findCodeSourceConnectionFor")) {
                    launchSource = local(nextInstruction(call), ASTORE);
                }
                if (call.owner.equals(LAUNCH) && call.name.equals("getAndVerifyPackage")
                        && previousInstruction(call).getOpcode() == ACONST_NULL
                        && previousInstruction(previousInstruction(call)).getOpcode() == ACONST_NULL) {
                    unsealedPackage = call;
                }
            } else if (instruction instanceof LdcInsnNode literal && "Class bytes are null for %s (%s, %s)".equals(literal.cst)) {
                var newCnf = previousInstruction(previousInstruction(literal));
                if (newCnf.getOpcode() != NEW) {
                    throw new IllegalStateException("RFB 1.0.12 LaunchClassLoader 缺少空字节异常入口");
                }
                var pop = previousInstruction(newCnf);
                var addCall = previousInstruction(pop);
                var loadName = previousInstruction(addCall);
                var getInvalid = previousInstruction(loadName);
                var loadThis = previousInstruction(getInvalid);
                var bytesJump = previousInstruction(loadThis);
                if (pop.getOpcode() != POP
                        || !(addCall instanceof MethodInsnNode add) || !"add".equals(add.name)
                        || !(loadName instanceof VarInsnNode nameVar) || nameVar.getOpcode() != ALOAD || nameVar.var != 1
                        || !(getInvalid instanceof FieldInsnNode invalidField) || !"invalidClasses".equals(invalidField.name)
                        || !(loadThis instanceof VarInsnNode thisVar) || thisVar.getOpcode() != ALOAD || thisVar.var != 0
                        || !(bytesJump instanceof JumpInsnNode jump) || jump.getOpcode() != IFNONNULL) {
                    throw new IllegalStateException("RFB 1.0.12 LaunchClassLoader 的 findClass 空字节分支与补丁不匹配");
                }
                invalidAddStart = loadThis;
                hasBytes = jump;
            }
        }
        if (afterCacheMiss == null || launchSource == null || unsealedPackage == null
                || invalidAddStart == null || hasBytes == null) {
            throw new IllegalStateException("RFB 1.0.12 LaunchClassLoader 的 findClass 结构与补丁不匹配");
        }
        insertFindLoadedClassReturn(method, afterCacheMiss, LAUNCH);
        deferPackage(method, launchSource.var, unsealedPackage, hasBytes.label);

        int parentLocal = method.maxLocals++;
        var notInParent = new LabelNode();
        var notCachedInParent = new LabelNode();
        var fallback = new InsnList();
        fallback.add(new VarInsnNode(ALOAD, 0));
        fallback.add(new FieldInsnNode(GETFIELD, LAUNCH, "rfb$parent", "L" + SYSTEM + ";"));
        fallback.add(new VarInsnNode(ASTORE, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new JumpInsnNode(IFNULL, notInParent));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, 1));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, SYSTEM, "findCachedClass", FIND_CLASS, false));
        fallback.add(new InsnNode(DUP));
        fallback.add(new JumpInsnNode(IFNULL, notCachedInParent));
        fallback.add(new InsnNode(ARETURN));
        fallback.add(notCachedInParent);
        fallback.add(new InsnNode(POP));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, 1));
        fallback.add(new org.objectweb.asm.tree.IntInsnNode(BIPUSH, '.'));
        fallback.add(new org.objectweb.asm.tree.IntInsnNode(BIPUSH, '/'));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "replace", "(CC)Ljava/lang/String;", false));
        fallback.add(new LdcInsnNode(".class"));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, SYSTEM, "findResource", GET_RESOURCE, false));
        fallback.add(new JumpInsnNode(IFNULL, notInParent));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, 1));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, SYSTEM, "loadClass", FIND_CLASS, false));
        fallback.add(new InsnNode(ARETURN));
        fallback.add(notInParent);
        method.instructions.insertBefore(invalidAddStart, fallback);
    }

    private static byte[] patch(byte[] original) {
        var reader = new ClassReader(original);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES);
        final boolean[] hasChildLoaderField = {false};
        final boolean[] alreadyDefinesGetResource = {false};
        final boolean[] alreadyDefinesGetResources = {false};
        final boolean[] patchedAppendInstrumentation = {false};
        final boolean[] patchedFindCachedClass = {false};
        final boolean[] patchedFindClass = {false};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if ("childLoader".equals(name) && ("L" + CHILD + ";").equals(descriptor)) {
                    hasChildLoaderField[0] = true;
                }
                return super.visitField(access, name, descriptor, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if ("getResource".equals(name) && GET_RESOURCE.equals(descriptor)) {
                    alreadyDefinesGetResource[0] = true;
                } else if ("getResources".equals(name) && GET_RESOURCES.equals(descriptor)) {
                    alreadyDefinesGetResources[0] = true;
                }
                var next = super.visitMethod(access, name, descriptor, signature, exceptions);
                if ("appendToClassPathForInstrumentation".equals(name) && APPEND_INSTRUMENTATION.equals(descriptor)) {
                    patchedAppendInstrumentation[0] = true;
                    return new MethodNode(ASM9, access, name, descriptor, signature, exceptions) {
                        @Override
                        public void visitEnd() {
                            patchAppendToClassPathForInstrumentation(this);
                            accept(next);
                        }
                    };
                }
                if ("findCachedClass".equals(name) && FIND_CLASS.equals(descriptor)) {
                    patchedFindCachedClass[0] = true;
                    return new MethodNode(ASM9, access, name, descriptor, signature, exceptions) {
                        @Override
                        public void visitEnd() {
                            patchFindCachedClass(this, SYSTEM);
                            accept(next);
                        }
                    };
                }
                if (!name.equals("findClass") || !descriptor.equals(FIND_CLASS)) return next;
                patchedFindClass[0] = true;
                return new MethodNode(ASM9, access, name, descriptor, signature, exceptions) {
                    @Override
                    public void visitEnd() {
                        patchFindClass(this);
                        accept(next);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (!hasChildLoaderField[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 RfbSystemClassLoader 缺少 childLoader 字段");
                }
                if (!patchedAppendInstrumentation[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 RfbSystemClassLoader 缺少 appendToClassPathForInstrumentation 方法");
                }
                if (!patchedFindCachedClass[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 RfbSystemClassLoader 缺少 findCachedClass 方法");
                }
                if (!patchedFindClass[0]) {
                    throw new IllegalStateException("RFB 1.0.12 的 RfbSystemClassLoader 缺少 findClass 方法");
                }
                // 仅覆写 getResource / getResources 向 childLoader（LaunchClassLoader）回退，
                // 保持 findResource 仅查找自身类路径，避免 findClass 的 findCodeSourceConnectionFor 误把游戏类定义到系统加载器。
                if (!alreadyDefinesGetResource[0]) {
                    emitSystemGetResource(cv);
                }
                if (!alreadyDefinesGetResources[0]) {
                    emitSystemGetResources(cv);
                }
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }

    private static void patchAppendToClassPathForInstrumentation(MethodNode method) {
        int childLocal = method.maxLocals++;
        boolean patched = false;
        for (var node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node.getOpcode() == RETURN) {
                var skip = new LabelNode();
                var clear = new InsnList();
                clear.add(new VarInsnNode(ALOAD, 0));
                clear.add(new FieldInsnNode(GETFIELD, SYSTEM, "childLoader", "L" + CHILD + ";"));
                clear.add(new VarInsnNode(ASTORE, childLocal));
                clear.add(new VarInsnNode(ALOAD, childLocal));
                clear.add(new org.objectweb.asm.tree.TypeInsnNode(INSTANCEOF, LAUNCH));
                clear.add(new JumpInsnNode(IFEQ, skip));
                clear.add(new VarInsnNode(ALOAD, childLocal));
                clear.add(new org.objectweb.asm.tree.TypeInsnNode(CHECKCAST, LAUNCH));
                clear.add(new MethodInsnNode(INVOKEVIRTUAL, LAUNCH, CLEAR_NEGATIVE_CACHES, "()V", false));
                clear.add(skip);
                method.instructions.insertBefore(node, clear);
                patched = true;
            }
        }
        if (!patched) {
            throw new IllegalStateException("RFB 1.0.12 的 appendToClassPathForInstrumentation 缺少返回指令");
        }
    }

    private static void emitSystemGetResource(ClassVisitor cv) {
        MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "getResource", GET_RESOURCE, null, null);
        mv.visitCode();
        var notFoundLocally = new Label();
        var noChild = new Label();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKESPECIAL, URL_LOADER_SUPER, "getResource", GET_RESOURCE, false);
        mv.visitVarInsn(ASTORE, 2);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitJumpInsn(IFNULL, notFoundLocally);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitInsn(ARETURN);
        mv.visitLabel(notFoundLocally);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, SYSTEM, "childLoader", "L" + CHILD + ";");
        mv.visitVarInsn(ASTORE, 3);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitJumpInsn(IFNULL, noChild);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitMethodInsn(INVOKEINTERFACE, CHILD, "asURLClassLoader", "()Ljava/net/URLClassLoader;", true);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URLClassLoader", "findResource", GET_RESOURCE, false);
        mv.visitInsn(ARETURN);
        mv.visitLabel(noChild);
        mv.visitInsn(ACONST_NULL);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitSystemGetResources(ClassVisitor cv) {
        MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "getResources", GET_RESOURCES,
                "(Ljava/lang/String;)Ljava/util/Enumeration<Ljava/net/URL;>;",
                new String[]{"java/io/IOException"});
        mv.visitCode();
        var returnOwn = new Label();
        var combine = new Label();
        var ownLoop = new Label();
        var childLoop = new Label();
        var finish = new Label();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKESPECIAL, URL_LOADER_SUPER, "getResources", GET_RESOURCES, false);
        mv.visitVarInsn(ASTORE, 2);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, SYSTEM, "childLoader", "L" + CHILD + ";");
        mv.visitVarInsn(ASTORE, 3);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitJumpInsn(IFNULL, returnOwn);
        mv.visitVarInsn(ALOAD, 3);
        mv.visitMethodInsn(INVOKEINTERFACE, CHILD, "asURLClassLoader", "()Ljava/net/URLClassLoader;", true);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URLClassLoader", "findResources", GET_RESOURCES, false);
        mv.visitVarInsn(ASTORE, 4);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, returnOwn);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFNE, combine);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitInsn(ARETURN);
        // LaunchClassLoader 初始化时会复制系统加载器的初始 URL，合并时按 URL.toExternalForm() 保序去重。
        mv.visitLabel(combine);
        mv.visitTypeInsn(NEW, "java/util/LinkedHashMap");
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESPECIAL, "java/util/LinkedHashMap", "<init>", "()V", false);
        mv.visitVarInsn(ASTORE, 5);
        mv.visitLabel(ownLoop);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, childLoop);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "nextElement", "()Ljava/lang/Object;", true);
        mv.visitTypeInsn(CHECKCAST, "java/net/URL");
        mv.visitVarInsn(ASTORE, 6);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URL", "toExternalForm", "()Ljava/lang/String;", false);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "putIfAbsent", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitInsn(POP);
        mv.visitJumpInsn(GOTO, ownLoop);
        mv.visitLabel(childLoop);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "hasMoreElements", "()Z", true);
        mv.visitJumpInsn(IFEQ, finish);
        mv.visitVarInsn(ALOAD, 4);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Enumeration", "nextElement", "()Ljava/lang/Object;", true);
        mv.visitTypeInsn(CHECKCAST, "java/net/URL");
        mv.visitVarInsn(ASTORE, 6);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/net/URL", "toExternalForm", "()Ljava/lang/String;", false);
        mv.visitVarInsn(ALOAD, 6);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "putIfAbsent", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitInsn(POP);
        mv.visitJumpInsn(GOTO, childLoop);
        mv.visitLabel(finish);
        mv.visitVarInsn(ALOAD, 5);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/util/LinkedHashMap", "values", "()Ljava/util/Collection;", false);
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Collections", "enumeration", "(Ljava/util/Collection;)Ljava/util/Enumeration;", false);
        mv.visitInsn(ARETURN);
        mv.visitLabel(returnOwn);
        mv.visitVarInsn(ALOAD, 2);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void patchFindCachedClass(MethodNode method, String owner) {
        boolean readsCachedClasses = false;
        List<AbstractInsnNode> areturns = new ArrayList<>();
        for (var node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node instanceof FieldInsnNode field
                    && field.getOpcode() == GETFIELD
                    && field.owner.equals(owner)
                    && "cachedClasses".equals(field.name)) {
                readsCachedClasses = true;
            } else if (node.getOpcode() == ARETURN) {
                areturns.add(node);
            }
        }
        if (!readsCachedClasses || areturns.isEmpty()) {
            throw new IllegalStateException("RFB 1.0.12 的 " + owner + ".findCachedClass 结构与补丁不匹配");
        }
        // cachedClasses 未命中或 WeakReference.get() 返回 null 时，统一回退到 JVM 原生已加载类表。
        for (var areturn : areturns) {
            var previous = previousInsnWithinBlock(areturn);
            if (previous != null && previous.getOpcode() == ACONST_NULL) {
                var fallback = new InsnList();
                fallback.add(new VarInsnNode(ALOAD, 0));
                fallback.add(new VarInsnNode(ALOAD, 1));
                fallback.add(new MethodInsnNode(INVOKEVIRTUAL, owner, "findLoadedClass", FIND_CLASS, false));
                method.instructions.insertBefore(previous, fallback);
                method.instructions.remove(previous);
            } else {
                var hit = new LabelNode();
                var fallback = new InsnList();
                fallback.add(new InsnNode(DUP));
                fallback.add(new JumpInsnNode(IFNONNULL, hit));
                fallback.add(new InsnNode(POP));
                fallback.add(new VarInsnNode(ALOAD, 0));
                fallback.add(new VarInsnNode(ALOAD, 1));
                fallback.add(new MethodInsnNode(INVOKEVIRTUAL, owner, "findLoadedClass", FIND_CLASS, false));
                fallback.add(hit);
                method.instructions.insertBefore(areturn, fallback);
            }
        }
    }

    private static void insertFindLoadedClassReturn(MethodNode method, LabelNode afterCacheMiss, String owner) {
        var notLoaded = new LabelNode();
        var checkLoaded = new InsnList();
        checkLoaded.add(new VarInsnNode(ALOAD, 0));
        checkLoaded.add(new VarInsnNode(ALOAD, 1));
        checkLoaded.add(new MethodInsnNode(INVOKEVIRTUAL, owner, "findLoadedClass", FIND_CLASS, false));
        checkLoaded.add(new InsnNode(DUP));
        checkLoaded.add(new JumpInsnNode(IFNULL, notLoaded));
        checkLoaded.add(new InsnNode(ARETURN));
        checkLoaded.add(notLoaded);
        checkLoaded.add(new InsnNode(POP));
        method.instructions.insert(afterCacheMiss, checkLoaded);
    }

    private static void patchFindClass(MethodNode method) {
        LabelNode afterCacheMiss = null;
        VarInsnNode resource = null;
        VarInsnNode systemSource = null;
        VarInsnNode delegateGuard = null;
        VarInsnNode delegating = null;
        MethodInsnNode unsealedPackage = null;
        AbstractInsnNode missing = null;
        for (var instruction : method.instructions) {
            if (afterCacheMiss == null
                    && instruction instanceof MethodInsnNode call
                    && call.owner.equals("java/lang/ref/WeakReference")
                    && call.name.equals("get")) {
                var cast = nextInstruction(call);
                var storeCached = nextInstruction(cast);
                var reloadCached = nextInstruction(storeCached);
                var missJump = nextInstruction(reloadCached);
                if (cast.getOpcode() == CHECKCAST
                        && storeCached instanceof VarInsnNode storeVar && storeVar.getOpcode() == ASTORE
                        && reloadCached instanceof VarInsnNode reloadVar && reloadVar.getOpcode() == ALOAD && reloadVar.var == storeVar.var
                        && missJump instanceof JumpInsnNode jump && jump.getOpcode() == IFNULL
                        && nextInstruction(jump.label) instanceof VarInsnNode nameVar && nameVar.getOpcode() == ALOAD && nameVar.var == 1) {
                    afterCacheMiss = jump.label;
                }
            }
            if (instruction instanceof MethodInsnNode call) {
                if (call.owner.equals(SYSTEM) && call.name.equals("findCodeSourceConnectionFor")) {
                    resource = local(previousInstruction(call), ALOAD);
                    systemSource = local(nextInstruction(call), ASTORE);
                }
                if (call.owner.equals(SYSTEM) && call.name.equals("getAndVerifyPackage")
                        && previousInstruction(call).getOpcode() == ACONST_NULL
                        && previousInstruction(previousInstruction(call)).getOpcode() == ACONST_NULL) {
                    unsealedPackage = call;
                }
                if (call.owner.equals("java/util/HashSet") && call.name.equals("add") && call.desc.equals("(Ljava/lang/Object;)Z")) {
                    delegateGuard = local(previousInstruction(previousInstruction(call)), ALOAD);
                    delegating = local(nextInstruction(call), ISTORE);
                }
            } else if (instruction instanceof LdcInsnNode literal && "Class bytes are null for %s (%s, %s)".equals(literal.cst)) {
                missing = previousInstruction(previousInstruction(literal));
                if (missing.getOpcode() != NEW) throw new IllegalStateException("RFB 1.0.12 缺少空字节异常入口");
            }
        }
        if (afterCacheMiss == null || resource == null || systemSource == null || delegateGuard == null
                || delegating == null || unsealedPackage == null || missing == null
                || !(previousInstruction(missing) instanceof JumpInsnNode hasClass) || hasClass.getOpcode() != IFNONNULL) {
            throw new IllegalStateException("RFB 1.0.12 的 findClass 结构与补丁不匹配");
        }
        insertFindLoadedClassReturn(method, afterCacheMiss, SYSTEM);
        deferPackage(method, systemSource.var, unsealedPackage, hasClass.label);
        var childLoad = nextInstruction(delegating);
        var delegation = method.tryCatchBlocks.stream()
                .filter(block -> block.type == null && nextInstruction(block.start) == childLoad)
                .findFirst().orElseThrow(() -> new IllegalStateException("RFB 1.0.12 缺少子加载委派的清理入口"));
        int child = method.maxLocals++;
        int resourceName = method.maxLocals++;
        var noChildCandidate = new LabelNode();
        var probeStart = new LabelNode();
        var probeEnd = new LabelNode();
        var lookup = new InsnList();
        lookup.add(new VarInsnNode(ALOAD, systemSource.var));
        lookup.add(new JumpInsnNode(IFNONNULL, noChildCandidate));
        lookup.add(new VarInsnNode(ALOAD, 0));
        lookup.add(new FieldInsnNode(GETFIELD, SYSTEM, "childLoader", "L" + CHILD + ";"));
        lookup.add(new VarInsnNode(ASTORE, child));
        lookup.add(new VarInsnNode(ALOAD, child));
        lookup.add(new JumpInsnNode(IFNULL, noChildCandidate));
        lookup.add(new VarInsnNode(ALOAD, resource.var));
        lookup.add(new VarInsnNode(ASTORE, resourceName));
        lookup.add(new VarInsnNode(ALOAD, delegateGuard.var));
        lookup.add(new VarInsnNode(ALOAD, 1));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL, "java/util/HashSet", "add", "(Ljava/lang/Object;)Z", false));
        lookup.add(new VarInsnNode(ISTORE, delegating.var));
        lookup.add(probeStart);
        lookup.add(new VarInsnNode(ALOAD, child));
        lookup.add(new VarInsnNode(ALOAD, 1));
        lookup.add(new MethodInsnNode(INVOKEINTERFACE, CHILD, "findCachedClass", FIND_CLASS, true));
        lookup.add(new JumpInsnNode(IFNONNULL, delegation.start));
        lookup.add(new VarInsnNode(ALOAD, child));
        lookup.add(new MethodInsnNode(INVOKEINTERFACE, CHILD, "asURLClassLoader", "()Ljava/net/URLClassLoader;", true));
        lookup.add(new VarInsnNode(ALOAD, resourceName));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL, "java/net/URLClassLoader", "findResource", "(Ljava/lang/String;)Ljava/net/URL;", false));
        lookup.add(new JumpInsnNode(IFNONNULL, delegation.start));
        lookup.add(probeEnd);
        lookup.add(new VarInsnNode(ALOAD, delegateGuard.var));
        lookup.add(new VarInsnNode(ALOAD, 1));
        lookup.add(new MethodInsnNode(INVOKEVIRTUAL, "java/util/HashSet", "remove", "(Ljava/lang/Object;)Z", false));
        lookup.add(new InsnNode(POP));
        lookup.add(noChildCandidate);
        method.instructions.insertBefore(missing, lookup);
        method.tryCatchBlocks.add(new TryCatchBlockNode(probeStart, probeEnd, delegation.handler, null));
    }

    private static void deferPackage(MethodNode method, int systemSource, MethodInsnNode definePackage, LabelNode hasClass) {
        var packageName = local(previousInstruction(previousInstruction(previousInstruction(definePackage))), ALOAD);
        var receiver = previousInstruction(packageName);
        local(receiver, ALOAD);
        var skip = new LabelNode();
        var guard = new InsnList();
        guard.add(new VarInsnNode(ALOAD, systemSource));
        guard.add(new JumpInsnNode(IFNULL, skip));
        method.instructions.insertBefore(receiver, guard);
        method.instructions.insert(local(nextInstruction(definePackage), ASTORE), skip);

        // 变换器可在没有来源的情况下生成类。只有收到字节后才定义其包。
        var defined = new LabelNode();
        var deferred = new InsnList();
        deferred.add(new VarInsnNode(ALOAD, systemSource));
        deferred.add(new JumpInsnNode(IFNONNULL, defined));
        deferred.add(new VarInsnNode(ALOAD, packageName.var));
        deferred.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "isEmpty", "()Z", false));
        deferred.add(new JumpInsnNode(IFNE, defined));
        deferred.add(new VarInsnNode(ALOAD, 0));
        deferred.add(new VarInsnNode(ALOAD, packageName.var));
        deferred.add(new InsnNode(ACONST_NULL));
        deferred.add(new InsnNode(ACONST_NULL));
        deferred.add(new MethodInsnNode(definePackage.getOpcode(), definePackage.owner, definePackage.name, definePackage.desc));
        deferred.add(new InsnNode(POP));
        deferred.add(defined);
        method.instructions.insert(hasClass, deferred);
    }

    private static VarInsnNode local(AbstractInsnNode instruction, int opcode) {
        if (instruction instanceof VarInsnNode variable && variable.getOpcode() == opcode) return variable;
        throw new IllegalStateException("RFB 1.0.12 的 findClass 局部变量与补丁不匹配");
    }

    private static AbstractInsnNode previousInsnWithinBlock(AbstractInsnNode instruction) {
        var node = instruction.getPrevious();
        while (node instanceof LineNumberNode || node instanceof FrameNode) {
            node = node.getPrevious();
        }
        return node instanceof LabelNode ? null : node;
    }

    private static AbstractInsnNode previousInstruction(AbstractInsnNode instruction) {
        var node = instruction.getPrevious();
        while (node.getOpcode() < 0) node = node.getPrevious();
        return node;
    }

    private static AbstractInsnNode nextInstruction(AbstractInsnNode instruction) {
        var node = instruction.getNext();
        while (node.getOpcode() < 0) node = node.getNext();
        return node;
    }

    private static void verifyPatchedBytecode(byte[] patchedSystem, byte[] patchedLaunch) {
        verifyFindCachedClassBytecode(readClassNode(patchedSystem), SYSTEM, 2);
        verifyFindCachedClassBytecode(readClassNode(patchedLaunch), LAUNCH, 1);
        verifyFindClassCallsFindLoadedClass(readClassNode(patchedSystem), SYSTEM);
        verifyFindClassCallsFindLoadedClass(readClassNode(patchedLaunch), LAUNCH);
    }

    private static ClassNode readClassNode(byte[] bytecode) {
        var node = new ClassNode(ASM9);
        new ClassReader(bytecode).accept(node, 0);
        return node;
    }

    private static void verifyFindCachedClassBytecode(ClassNode classNode, String owner, int expectedFallbackCount) {
        MethodNode method = classNode.methods.stream()
                .filter(m -> "findCachedClass".equals(m.name) && FIND_CLASS.equals(m.desc))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("补丁校验失败：缺少 " + owner + ".findCachedClass"));
        int fallbackCalls = 0;
        for (var node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node instanceof MethodInsnNode call
                    && call.getOpcode() == INVOKEVIRTUAL
                    && owner.equals(call.owner)
                    && "findLoadedClass".equals(call.name)
                    && FIND_CLASS.equals(call.desc)) {
                fallbackCalls++;
            } else if (node.getOpcode() == ARETURN) {
                var prev = previousInsnWithinBlock(node);
                if (prev != null && prev.getOpcode() == ACONST_NULL) {
                    throw new IllegalStateException("补丁校验失败：" + owner + ".findCachedClass 仍直接返回 null");
                }
            }
        }
        if (fallbackCalls != expectedFallbackCount) {
            throw new IllegalStateException("补丁校验失败：" + owner + ".findCachedClass 的 findLoadedClass 回退数不匹配，期望 "
                    + expectedFallbackCount + "，实际 " + fallbackCalls);
        }
    }

    private static void verifyFindClassCallsFindLoadedClass(ClassNode classNode, String owner) {
        MethodNode method = classNode.methods.stream()
                .filter(m -> "findClass".equals(m.name) && FIND_CLASS.equals(m.desc))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("补丁校验失败：缺少 " + owner + ".findClass"));
        boolean found = false;
        for (var node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (node instanceof MethodInsnNode call
                    && call.getOpcode() == INVOKEVIRTUAL
                    && owner.equals(call.owner)
                    && "findLoadedClass".equals(call.name)
                    && FIND_CLASS.equals(call.desc)) {
                found = true;
                break;
            }
        }
        if (!found) {
            throw new IllegalStateException("补丁校验失败：" + owner + ".findClass 未调用 findLoadedClass");
        }
    }

    private static void runRuntimeVerification(Path inputJar, Path outputJar, Path sourceFile) throws IOException {
        Path normalizedInput = inputJar.toRealPath();
        Path normalizedOutput = outputJar.toRealPath();
        String currentClasspath = System.getProperty("java.class.path", "");
        String[] entries = currentClasspath.split(java.util.regex.Pattern.quote(File.pathSeparator));
        List<String> verifyEntries = new ArrayList<>(entries.length);
        boolean replaced = false;
        for (String entry : entries) {
            if (entry.isEmpty()) {
                continue;
            }
            Path entryPath = Path.of(entry).toAbsolutePath().normalize();
            boolean matchesInput = entryPath.equals(inputJar.toAbsolutePath().normalize());
            if (!matchesInput && Files.exists(entryPath)) {
                matchesInput = entryPath.toRealPath().equals(normalizedInput);
            }
            if (matchesInput) {
                verifyEntries.add(normalizedOutput.toString());
                replaced = true;
            } else {
                verifyEntries.add(entry);
            }
        }
        if (!replaced) {
            throw new IOException("无法在当前 classpath 中替换待校验的 RFB JAR: " + inputJar);
        }
        String javaExecutable = ProcessHandle.current().info().command()
                .orElseGet(() -> Path.of(System.getProperty("java.home"), "bin",
                        System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java").toString());
        ProcessBuilder builder = new ProcessBuilder(
                javaExecutable,
                "-cp", String.join(File.pathSeparator, verifyEntries),
                sourceFile.toAbsolutePath().toString(),
                "--verify",
                normalizedOutput.toString()
        );
        builder.redirectErrorStream(true);
        Process process = builder.start();
        boolean verified = false;
        try {
            String output;
            try (var stream = process.getInputStream()) {
                output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            final int exitCode;
            try {
                exitCode = process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待 RFB 补丁运行时自检子进程被中断", e);
            }
            if (exitCode != 0) {
                throw new IOException("RFB 补丁运行时自检失败（退出码 " + exitCode + "）：\n" + output);
            }
            verified = true;
        } finally {
            if (!verified) {
                process.destroyForcibly();
                Files.deleteIfExists(outputJar);
            }
        }
    }

    private static void verifyRuntime(Path patchedJar) throws IOException {
        Path expectedJar = patchedJar.toRealPath();
        Path loadedJar;
        try {
            loadedJar = Path.of(RfbSystemClassLoader.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        } catch (URISyntaxException e) {
            throw new IOException("无法解析已加载 RfbSystemClassLoader 的 JAR 位置", e);
        }
        if (!expectedJar.equals(loadedJar)) {
            throw new IllegalStateException("运行时自检加载了错误的 RFB JAR：期望 " + expectedJar + "，实际 " + loadedJar);
        }

        Path tempRoot = Files.createTempDirectory("sso-rfb-verify-");
        try {
            Path systemDir = tempRoot.resolve("system-classes");
            Path launchOnlyDir = tempRoot.resolve("launch-only-classes");
            Files.createDirectories(systemDir);
            Files.createDirectories(launchOnlyDir);

            String systemAnchorName = "ssoptimizer.verify.sysdyn.SystemLookupAnchor";
            String systemAnchorKey = "sso.rfb.verify.sysLookup";
            writeClassFile(systemDir, systemAnchorName, generateLookupAnchorClass(systemAnchorName, systemAnchorKey));

            String launchAnchorName = "ssoptimizer.verify.launchdyn.LaunchLookupAnchor";
            String launchAnchorKey = "sso.rfb.verify.launchLookup";
            writeClassFile(launchOnlyDir, launchAnchorName, generateLookupAnchorClass(launchAnchorName, launchAnchorKey));

            String childOnlyName = "ssoptimizer.verify.childonly.ChildOnlyClass";
            writeClassFile(launchOnlyDir, childOnlyName, generateEmptyClass(childOnlyName));

            URL[] systemUrls = {
                    expectedJar.toUri().toURL(),
                    systemDir.toUri().toURL()
            };
            try (var system = new RfbSystemClassLoader("VerifySystem", systemUrls)) {
                ExtensibleClassLoader child = system.getChildLoader();
                URLClassLoader launch = child.asURLClassLoader();
                child.addURL(launchOnlyDir.toUri().toURL());

                // 1. 在 RfbSystemClassLoader 中通过 Lookup.defineClass 定义无磁盘资源的动态内存类
                Class<?> systemAnchor = Class.forName(systemAnchorName, true, system);
                if (systemAnchor.getClassLoader() != system) {
                    throw new IllegalStateException("SystemLookupAnchor 未由 RfbSystemClassLoader 定义: " + systemAnchor.getClassLoader());
                }
                MethodHandles.Lookup systemLookup = takeLookup(systemAnchorKey);
                String systemDynamicName = "ssoptimizer.verify.sysdyn.DynamicMemoryClass";
                Class<?> systemDynamic = systemLookup.defineClass(generateEmptyClass(systemDynamicName));
                if (systemDynamic.getClassLoader() != system) {
                    throw new IllegalStateException("DynamicMemoryClass 未由 RfbSystemClassLoader 定义: " + systemDynamic.getClassLoader());
                }
                String systemDynamicResource = systemDynamicName.replace('.', '/') + ".class";
                if (system.findResource(systemDynamicResource) != null || launch.findResource(systemDynamicResource) != null) {
                    throw new IllegalStateException("DynamicMemoryClass 不应存在磁盘 .class 资源");
                }
                if (system.findCachedClass(systemDynamicName) != systemDynamic) {
                    throw new IllegalStateException("RfbSystemClassLoader.findCachedClass 未命中 Lookup.defineClass 定义的动态类");
                }
                if (system.findClass(systemDynamicName) != systemDynamic) {
                    throw new IllegalStateException("RfbSystemClassLoader.findClass 未命中 Lookup.defineClass 定义的动态类");
                }

                // 2. LaunchClassLoader 及其子加载器应能解析该动态内存类，且不误写入 invalidClasses
                if (launch.loadClass(systemDynamicName) != systemDynamic) {
                    throw new IllegalStateException("LaunchClassLoader.loadClass 未解析到父加载器的动态内存类");
                }
                if (child.findClass(systemDynamicName) != systemDynamic) {
                    throw new IllegalStateException("LaunchClassLoader.findClass 未返回父加载器的动态内存类或误写入 invalidClasses");
                }
                try (var scriptSubLoader = new URLClassLoader("VerifyScriptParent", new URL[0], launch)) {
                    if (scriptSubLoader.loadClass(systemDynamicName) != systemDynamic) {
                        throw new IllegalStateException("LaunchClassLoader 的子加载器未解析到动态内存类");
                    }
                    expectClassNotFound(scriptSubLoader, "ssoptimizer.verify.missing.DoesNotExist");
                }

                // 3. 对称验证：在 LaunchClassLoader 中通过 Lookup.defineClass 定义动态内存类
                Class<?> launchAnchor = Class.forName(launchAnchorName, true, launch);
                if (launchAnchor.getClassLoader() != launch) {
                    throw new IllegalStateException("LaunchLookupAnchor 未由 LaunchClassLoader 定义: " + launchAnchor.getClassLoader());
                }
                MethodHandles.Lookup launchLookup = takeLookup(launchAnchorKey);
                String launchDynamicName = "ssoptimizer.verify.launchdyn.LaunchMemoryClass";
                Class<?> launchDynamic = launchLookup.defineClass(generateEmptyClass(launchDynamicName));
                if (launchDynamic.getClassLoader() != launch) {
                    throw new IllegalStateException("LaunchMemoryClass 未由 LaunchClassLoader 定义: " + launchDynamic.getClassLoader());
                }
                if (child.findCachedClass(launchDynamicName) != launchDynamic) {
                    throw new IllegalStateException("LaunchClassLoader.findCachedClass 未命中自身动态内存类");
                }
                if (child.findClass(launchDynamicName) != launchDynamic) {
                    throw new IllegalStateException("LaunchClassLoader.findClass 未命中自身动态内存类");
                }
                if (system.loadClass(launchDynamicName) != launchDynamic) {
                    throw new IllegalStateException("RfbSystemClassLoader.loadClass 未能向 LaunchClassLoader 回退解析动态内存类");
                }

                // 4. 验证未定义类正常抛 ClassNotFoundException，且 childDelegations 正常工作且不递归
                expectClassNotFound(system, "ssoptimizer.verify.missing.DoesNotExist");
                expectClassNotFound(launch, "ssoptimizer.verify.missing.DoesNotExist");

                system.childDelegations.add("ssoptimizer.verify.childonly.");
                Class<?> childOnly = system.loadClass(childOnlyName);
                if (childOnly.getClassLoader() != launch) {
                    throw new IllegalStateException("childDelegations 未将类委派给 LaunchClassLoader 定义: " + childOnly.getClassLoader());
                }
                expectClassNotFound(system, "ssoptimizer.verify.childonly.MissingChildClass");
                expectClassNotFound(launch, "ssoptimizer.verify.childonly.MissingChildClass");
            } catch (ClassNotFoundException | IllegalAccessException e) {
                throw new IOException("RFB 运行时自检发生异常", e);
            }
        } finally {
            deleteRecursively(tempRoot);
        }
    }

    private static MethodHandles.Lookup takeLookup(String propertyKey) {
        Object value = System.getProperties().remove(propertyKey);
        if (value instanceof MethodHandles.Lookup lookup) {
            return lookup;
        }
        throw new IllegalStateException("锚点类未能注册 MethodHandles.Lookup: " + propertyKey);
    }

    private static ClassNotFoundException expectClassNotFound(ClassLoader loader, String className) {
        try {
            Class<?> unexpected = loader.loadClass(className);
            throw new IllegalStateException("未定义类 " + className + " 不应被 " + loader + " 加载，实际返回 " + unexpected);
        } catch (ClassNotFoundException expected) {
            return expected;
        }
    }

    private static byte[] generateEmptyClass(String binaryName) {
        String internalName = binaryName.replace('.', '/');
        var cw = new ClassWriter(0);
        cw.visit(V17, ACC_PUBLIC | ACC_FINAL, internalName, null, "java/lang/Object", null);
        MethodVisitor ctor = cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(ALOAD, 0);
        ctor.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] generateLookupAnchorClass(String binaryName, String propertyKey) {
        String internalName = binaryName.replace('.', '/');
        var cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC | ACC_FINAL, internalName, null, "java/lang/Object", null);
        MethodVisitor clinit = cw.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false);
        clinit.visitLdcInsn(propertyKey);
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        clinit.visitMethodInsn(INVOKEVIRTUAL, "java/util/Properties", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        clinit.visitInsn(POP);
        clinit.visitInsn(RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void writeClassFile(Path root, String binaryName, byte[] bytes) throws IOException {
        Path classFile = root.resolve(binaryName.replace('.', '/') + ".class");
        Files.createDirectories(classFile.getParent());
        Files.write(classFile, bytes);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
