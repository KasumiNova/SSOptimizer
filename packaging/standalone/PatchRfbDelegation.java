// RetroFuturaBootstrap 1.0.12 的独立版构建补丁。依据 LGPL-3.0 分发。
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Files.createDirectories(output.getParent());
        try (var source = new ZipFile(input.toFile())) {
            var systemClass = source.getEntry(SYSTEM + ".class");
            if (systemClass == null) throw new IOException("RFB 缺少 SystemClassLoader: " + input);
            var launchClass = source.getEntry(LAUNCH + ".class");
            if (launchClass == null) throw new IOException("RFB 缺少 LaunchClassLoader: " + input);
            final byte[] patchedSystem;
            try (var stream = source.getInputStream(systemClass)) {
                patchedSystem = patch(stream.readAllBytes());
            }
            final byte[] patchedLaunch;
            try (var stream = source.getInputStream(launchClass)) {
                patchedLaunch = patchLaunchClassLoader(stream.readAllBytes());
            }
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
    }

    private static final String APPEND_INSTRUMENTATION = "(Ljava/lang/String;)V";
    private static final String CLEAR_NEGATIVE_CACHES = "rfb$clearNegativeCaches";

    /**
     * 覆写 {@code LaunchClassLoader.getURLs()} 返回公开的 {@code sources} 列表，
     * 避免通过 {@code addSilentURL} 挂载的内部 {@code jar:file:/...!/} 视图暴露给调用 {@code URLClassLoader.getURLs()} 的代码；
     * 在 {@code findClass} 未命中自身类路径时延迟无来源包校验并向 {@code rfb$parent}（{@code RfbSystemClassLoader}）回退，
     * 同时补齐 {@code getResource}/{@code getResources} 对 {@code rfb$parent} 自身类路径的单向回退以及负缓存清理方法
     * {@code rfb$clearNegativeCaches()}，使通过 {@code appendToClassPathForInstrumentation} 动态加入系统类路径的 agent 类与资源
     * 对游戏与模组可见并维持单一定义域。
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
        VarInsnNode launchSource = null;
        MethodInsnNode unsealedPackage = null;
        AbstractInsnNode invalidAddStart = null;
        JumpInsnNode hasBytes = null;
        for (var instruction : method.instructions) {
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
        if (launchSource == null || unsealedPackage == null || invalidAddStart == null || hasBytes == null) {
            throw new IllegalStateException("RFB 1.0.12 LaunchClassLoader 的 findClass 结构与补丁不匹配");
        }
        deferPackage(method, launchSource.var, unsealedPackage, hasBytes.label);

        int parentLocal = method.maxLocals++;
        var notInParent = new LabelNode();
        var delegateToParent = new LabelNode();
        var fallback = new InsnList();
        fallback.add(new VarInsnNode(ALOAD, 0));
        fallback.add(new FieldInsnNode(GETFIELD, LAUNCH, "rfb$parent", "L" + SYSTEM + ";"));
        fallback.add(new VarInsnNode(ASTORE, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new JumpInsnNode(IFNULL, notInParent));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, 1));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, SYSTEM, "findCachedClass", FIND_CLASS, false));
        fallback.add(new JumpInsnNode(IFNONNULL, delegateToParent));
        fallback.add(new VarInsnNode(ALOAD, parentLocal));
        fallback.add(new VarInsnNode(ALOAD, 1));
        fallback.add(new org.objectweb.asm.tree.IntInsnNode(BIPUSH, '.'));
        fallback.add(new org.objectweb.asm.tree.IntInsnNode(BIPUSH, '/'));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "replace", "(CC)Ljava/lang/String;", false));
        fallback.add(new LdcInsnNode(".class"));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false));
        fallback.add(new MethodInsnNode(INVOKEVIRTUAL, SYSTEM, "findResource", GET_RESOURCE, false));
        fallback.add(new JumpInsnNode(IFNULL, notInParent));
        fallback.add(delegateToParent);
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
                if (!name.equals("findClass") || !descriptor.equals(FIND_CLASS)) return next;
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

    private static void patchFindClass(MethodNode method) {
        VarInsnNode resource = null;
        VarInsnNode systemSource = null;
        VarInsnNode delegateGuard = null;
        VarInsnNode delegating = null;
        MethodInsnNode unsealedPackage = null;
        AbstractInsnNode missing = null;
        for (var instruction : method.instructions) {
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
        if (resource == null || systemSource == null || delegateGuard == null || delegating == null
                || unsealedPackage == null || missing == null
                || !(previousInstruction(missing) instanceof JumpInsnNode hasClass) || hasClass.getOpcode() != IFNONNULL) {
            throw new IllegalStateException("RFB 1.0.12 的 findClass 结构与补丁不匹配");
        }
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
}
