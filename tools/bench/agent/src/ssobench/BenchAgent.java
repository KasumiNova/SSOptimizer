package ssobench;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 仅用于离线基准测试原版与 FastRender 的轻量 Java Agent，注入启动器直启、主菜单自动进入任务与战斗帧采样。
 */
public final class BenchAgent {

    private static final String      COLLECTOR_OWNER    = "ssobench/BenchCollector";
    private static final String      LAUNCHER_CLASS     = "com/fs/starfarer/StarfarerLauncher";
    private static final String      TITLE_CLASS        = "com/fs/starfarer/title/TitleScreenState";
    private static final String      COMBAT_CLASS       = "com/fs/starfarer/combat/CombatState";
    private static final String      SPEC_STORE_CLASS   = "com/fs/starfarer/loading/SpecStore";
    private static final String      MISSION_SPEC_CLASS = "com/fs/starfarer/title/Object/Oo0O";
    private static final String      MISSION_DEF_CLASS  = "com/fs/starfarer/title/Object/L";
    private static final Set<String> OBF_KEYWORDS       = new HashSet<>(Arrays.asList(
            "class", "do", "float", "for", "if", "int", "interface", "new", "null",
            "Object", "private", "public", "return", "String", "super", "this", "void", "while"
    ));

    private BenchAgent() {
    }

    public static void premain(final String agentArgs, final Instrumentation instrumentation) {
        if (!BenchCollector.isEnabled()) {
            return;
        }
        final boolean sanitizeIllegal = Boolean.parseBoolean(System.getProperty("bench.sanitizeIllegalNames", "false"));
        instrumentation.addTransformer(new BenchTransformer(sanitizeIllegal), false);
        System.out.println("[BenchAgent] transformer registered (sanitizeIllegal=" + sanitizeIllegal + ")");
    }

    private static final class BenchTransformer implements ClassFileTransformer {

        private final boolean sanitizeIllegal;

        private BenchTransformer(final boolean sanitizeIllegal) {
            this.sanitizeIllegal = sanitizeIllegal;
        }

        @Override
        public byte[] transform(final ClassLoader loader,
                                final String className,
                                final Class<?> classBeingRedefined,
                                final ProtectionDomain protectionDomain,
                                final byte[] classfileBuffer) {
            if (className == null) {
                return null;
            }
            byte[] current = classfileBuffer;
            boolean modified = false;
            if (sanitizeIllegal && isGameClass(className)) {
                final byte[] sanitized = sanitizeIllegalConstantPoolNames(current);
                if (sanitized != null) {
                    current = sanitized;
                    modified = true;
                }
            }
            return switch (className) {
                case LAUNCHER_CLASS -> transformLauncher(current);
                case TITLE_CLASS -> transformTitleScreen(current);
                case COMBAT_CLASS -> transformCombatState(current);
                default -> modified ? current : null;
            };
        }

    }

    private static boolean isGameClass(final String internalName) {
        return internalName.startsWith("com/fs/")
                || internalName.startsWith("sound/")
                || internalName.startsWith("zzz/com/fs/");
    }

    /**
     * 原地将常量池中 Zelix 混淆生成的合法性冲突符号（如 new.super）中的 '.' 替换为 '_'，不改变类文件长度。
     */
    private static byte[] sanitizeIllegalConstantPoolNames(final byte[] data) {
        if (data.length < 10) {
            return null;
        }
        final int cpCount = ((data[8] & 0xFF) << 8) | (data[9] & 0xFF);
        int offset = 10;
        byte[] copy = null;
        for (int idx = 1; idx < cpCount && offset < data.length; idx++) {
            final int tag = data[offset] & 0xFF;
            switch (tag) {
                case 1 -> { // CONSTANT_Utf8
                    if (offset + 3 > data.length) {
                        return copy;
                    }
                    final int len = ((data[offset + 1] & 0xFF) << 8) | (data[offset + 2] & 0xFF);
                    final int start = offset + 3;
                    if (start + len > data.length) {
                        return copy;
                    }
                    if (len >= 5 && len <= 35) {
                        final int dotOffset = findIllegalDotOffset(data, start, len);
                        if (dotOffset >= 0) {
                            if (copy == null) {
                                copy = Arrays.copyOf(data, data.length);
                            }
                            copy[dotOffset] = '_';
                        }
                    }
                    offset = start + len;
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> offset += 5;
                case 5, 6 -> {
                    offset += 9;
                    idx++;
                }
                case 7, 8, 16, 19, 20 -> offset += 3;
                case 15 -> offset += 4;
                default -> {
                    return copy;
                }
            }
        }
        return copy;
    }

    private static int findIllegalDotOffset(final byte[] data, final int start, final int len) {
        int dot = -1;
        int dollar = -1;
        for (int i = 0; i < len; i++) {
            final byte b = data[start + i];
            if (b == '.') {
                if (dot >= 0 || dollar >= 0) {
                    return -1;
                }
                dot = i;
            } else if (b == '$') {
                if (dot < 0 || dollar >= 0) {
                    return -1;
                }
                dollar = i;
            } else if (!((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z'))) {
                return -1;
            }
        }
        if (dot <= 0 || dot >= len - 1) {
            return -1;
        }
        final String s1 = new String(data, start, dot, StandardCharsets.US_ASCII);
        if (!OBF_KEYWORDS.contains(s1)) {
            return -1;
        }
        if (dollar < 0) {
            final String s2 = new String(data, start + dot + 1, len - dot - 1, StandardCharsets.US_ASCII);
            return OBF_KEYWORDS.contains(s2) ? start + dot : -1;
        }
        final String s2 = new String(data, start + dot + 1, dollar - dot - 1, StandardCharsets.US_ASCII);
        final String s3 = new String(data, start + dollar + 1, len - dollar - 1, StandardCharsets.US_ASCII);
        return (OBF_KEYWORDS.contains(s2) && OBF_KEYWORDS.contains(s3)) ? start + dot : -1;
    }

    private static byte[] transformLauncher(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String desc,
                                             final String signature, final String[] exceptions) {
                final MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                if (!"<init>".equals(name) || !"(Z)V".equals(desc)) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {

                    private boolean injected;

                    @Override
                    public void visitLdcInsn(final Object value) {
                        if (!injected && "legacyLauncher".equals(value)) {
                            injected = true;
                            final Label continueLabel = new Label();
                            visitVarInsn(Opcodes.ALOAD, 5);
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER,
                                    "shouldDirectStart", "(Ljava/lang/String;)Z", false);
                            visitJumpInsn(Opcodes.IFEQ, continueLabel);
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "startFullscreen", "()Z", false);
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "startSound", "()Z", false);
                            visitVarInsn(Opcodes.ALOAD, 5);
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER,
                                    "startWidth", "(Ljava/lang/String;)Ljava/lang/String;", false);
                            visitVarInsn(Opcodes.ALOAD, 5);
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER,
                                    "startHeight", "(Ljava/lang/String;)Ljava/lang/String;", false);
                            visitMethodInsn(Opcodes.INVOKESTATIC, LAUNCHER_CLASS,
                                    "o00000", "(ZZLjava/lang/String;Ljava/lang/String;)V", false);
                            visitInsn(Opcodes.RETURN);
                            visitLabel(continueLabel);
                            visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                        }
                        super.visitLdcInsn(value);
                    }

                };
            }

        }, 0);
        return writer.toByteArray();
    }

    private static byte[] transformTitleScreen(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String desc,
                                             final String signature, final String[] exceptions) {
                final MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                if (!"advance".equals(name)) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {

                    @Override
                    public void visitInsn(final int opcode) {
                        if (opcode == Opcodes.RETURN) {
                            visitVarInsn(Opcodes.ALOAD, 0);
                            visitMethodInsn(Opcodes.INVOKESPECIAL, TITLE_CLASS,
                                    "$benchOnAdvance", "()V", false);
                        }
                        super.visitInsn(opcode);
                    }

                };
            }

            @Override
            public void visitEnd() {
                emitTitleBenchHelper(cv);
                super.visitEnd();
            }

        }, 0);
        return writer.toByteArray();
    }

    private static void emitTitleBenchHelper(final ClassVisitor cv) {
        final MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE, "$benchOnAdvance", "()V", null, null);
        mv.visitCode();
        final Label exitLabel = new Label();
        final Label loopStart = new Label();
        final Label loopNext = new Label();
        final Label loopEnd = new Label();

        // String missionId = BenchCollector.pollMissionToLaunch();
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "pollMissionToLaunch", "()Ljava/lang/String;", false);
        mv.visitVarInsn(Opcodes.ASTORE, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitJumpInsn(Opcodes.IFNULL, exitLabel);

        // List specs = SpecStore.new();
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, SPEC_STORE_CLASS, "new", "()Ljava/util/List;", false);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        // int size = specs.size(); int i = 0;
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/List", "size", "()I", true);
        mv.visitVarInsn(Opcodes.ISTORE, 3);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitVarInsn(Opcodes.ISTORE, 4);

        mv.visitLabel(loopStart);
        mv.visitFrame(Opcodes.F_FULL, 5,
                new Object[] {TITLE_CLASS, "java/lang/String", "java/util/List", Opcodes.INTEGER, Opcodes.INTEGER},
                0, new Object[] {});
        mv.visitVarInsn(Opcodes.ILOAD, 4);
        mv.visitVarInsn(Opcodes.ILOAD, 3);
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, loopEnd);

        // Oo0O spec = (Oo0O) specs.get(i);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitVarInsn(Opcodes.ILOAD, 4);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true);
        mv.visitTypeInsn(Opcodes.CHECKCAST, MISSION_SPEC_CLASS);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        // if (missionId.equals(spec.Õ00000()))
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MISSION_SPEC_CLASS, "\u00d500000", "()Ljava/lang/String;", false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, loopNext);

        // this.missionAccepted(new L(spec));
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MISSION_DEF_CLASS);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MISSION_DEF_CLASS,
                "<init>", "(L" + MISSION_SPEC_CLASS + ";)V", false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, TITLE_CLASS,
                "missionAccepted", "(L" + MISSION_DEF_CLASS + ";)V", false);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "markMissionLaunched", "()V", false);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(loopNext);
        mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        mv.visitIincInsn(4, 1);
        mv.visitJumpInsn(Opcodes.GOTO, loopStart);

        mv.visitLabel(loopEnd);
        mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        mv.visitVarInsn(Opcodes.ILOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "reportMissionMissing", "(I)V", false);

        mv.visitLabel(exitLabel);
        mv.visitFrame(Opcodes.F_FULL, 1, new Object[] {TITLE_CLASS}, 0, new Object[] {});
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static byte[] transformCombatState(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String desc,
                                             final String signature, final String[] exceptions) {
                final MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                if (("showWarroom".equals(name) || "showDeployDialog".equals(name)) && "()V".equals(desc)) {
                    return new MethodVisitor(Opcodes.ASM9, mv) {

                        @Override
                        public void visitCode() {
                            super.visitCode();
                            final Label proceed = new Label();
                            visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER, "isEnabled", "()Z", false);
                            visitJumpInsn(Opcodes.IFEQ, proceed);
                            visitInsn(Opcodes.RETURN);
                            visitLabel(proceed);
                            visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                        }

                    };
                }
                if ("traverse".equals(name) && "()Ljava/lang/String;".equals(desc)) {
                    return new MethodVisitor(Opcodes.ASM9, mv) {

                        @Override
                        public void visitMethodInsn(final int opcode, final String owner, final String mName,
                                                    final String mDesc, final boolean isInterface) {
                            super.visitMethodInsn(opcode, owner, mName, mDesc, isInterface);
                            if (opcode == Opcodes.INVOKESTATIC
                                    && "update".equals(mName)
                                    && "(Z)V".equals(mDesc)
                                    && (owner.endsWith("/Display") || owner.endsWith("/Sync"))) {
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, COLLECTOR_OWNER,
                                        "onCombatFrameEnd", "()V", false);
                            }
                        }

                    };
                }
                return mv;
            }

        }, 0);
        return writer.toByteArray();
    }

}
