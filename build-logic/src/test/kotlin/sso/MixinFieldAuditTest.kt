package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.nio.file.Path

class MixinFieldAuditTest {

    @Test
    fun allowsShadowStaticFinalPrimitivesAndPureSsoState(@TempDir tempDir: Path) {
        val classesDir = tempDir.toFile()
        writeClass(classesDir, "github/kasuminova/ssoptimizer/state/PureState") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL,
                "github/kasuminova/ssoptimizer/state/PureState",
                null,
                "java/lang/Object",
                null
            )
        }
        writeClass(classesDir, "github/kasuminova/ssoptimizer/mixin/SafeMixin") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
                "github/kasuminova/ssoptimizer/mixin/SafeMixin",
                null,
                "java/lang/Object",
                null
            )
            cw.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false).visitEnd()

            val shadow = cw.visitField(Opcodes.ACC_PRIVATE, "font", "Lcom/fs/graphics/font/BitmapFont;", null, null)
            shadow.visitAnnotation("Lorg/spongepowered/asm/mixin/Shadow;", false).visitEnd()
            shadow.visitEnd()

            cw.visitField(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                "CONST_TAG",
                "Ljava/lang/String;",
                null,
                "ok"
            ).visitEnd()
            cw.visitField(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_SYNTHETIC,
                "\$assertionsDisabled",
                "Z",
                null,
                null
            ).visitEnd()
            cw.visitField(
                Opcodes.ACC_PRIVATE,
                "ssoptimizer\$state",
                "Lgithub/kasuminova/ssoptimizer/state/PureState;",
                null,
                null
            ).visitEnd()
            cw.visitField(Opcodes.ACC_PRIVATE, "ssoptimizer\$counter", "I", null, null).visitEnd()
        }

        val result = MixinFieldBytecodeScanner.scanClassesDirs(listOf(classesDir))
        assertEquals(1, result.scannedMixinCount)
        assertTrue(result.violations.isEmpty(), "expected no violations, got ${result.violations}")
        assertEquals(setOf("I ssoptimizer\$counter"), result.primitiveFieldMixins["github.kasuminova.ssoptimizer.mixin.SafeMixin"])
    }

    @Test
    fun rejectsExternalTypesArraysMutableStaticAndExternalInterfaceStates(@TempDir tempDir: Path) {
        val classesDir = tempDir.toFile()
        writeClass(classesDir, "github/kasuminova/ssoptimizer/state/SpriteLikeState") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC,
                "github/kasuminova/ssoptimizer/state/SpriteLikeState",
                null,
                "java/lang/Object",
                arrayOf("com/fs/starfarer/api/graphics/SpriteAPI")
            )
        }
        writeClass(classesDir, "github/kasuminova/ssoptimizer/state/ListDerivedState") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC,
                "github/kasuminova/ssoptimizer/state/ListDerivedState",
                null,
                "java/util/ArrayList",
                null
            )
        }
        writeClass(classesDir, "github/kasuminova/ssoptimizer/mixin/BadMixin") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
                "github/kasuminova/ssoptimizer/mixin/BadMixin",
                null,
                "java/lang/Object",
                null
            )
            cw.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false).visitEnd()

            cw.visitField(Opcodes.ACC_PRIVATE, "ssoptimizer\$font", "Lcom/fs/graphics/font/BitmapFont;", null, null).visitEnd()
            cw.visitField(Opcodes.ACC_PRIVATE, "ssoptimizer\$text", "Ljava/lang/String;", null, null).visitEnd()
            cw.visitField(Opcodes.ACC_PRIVATE, "ssoptimizer\$buf", "[I", null, null).visitEnd()
            cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "ssoptimizer\$shared", "Ljava/util/Map;", null, null).visitEnd()
            cw.visitField(
                Opcodes.ACC_PRIVATE,
                "ssoptimizer\$spriteState",
                "Lgithub/kasuminova/ssoptimizer/state/SpriteLikeState;",
                null,
                null
            ).visitEnd()
            cw.visitField(
                Opcodes.ACC_PRIVATE,
                "ssoptimizer\$listState",
                "Lgithub/kasuminova/ssoptimizer/state/ListDerivedState;",
                null,
                null
            ).visitEnd()
        }

        val result = MixinFieldBytecodeScanner.scanClassesDirs(listOf(classesDir))
        val violations = result.violations["github.kasuminova.ssoptimizer.mixin.BadMixin"] ?: emptySet()
        val byName = violations.associateBy { it.fieldName }

        assertEquals(6, violations.size)
        assertEquals(MixinFieldViolationKind.EXTERNAL_TYPE_OR_ARRAY, byName["ssoptimizer\$font"]?.kind)
        assertEquals(MixinFieldViolationKind.EXTERNAL_TYPE_OR_ARRAY, byName["ssoptimizer\$text"]?.kind)
        assertEquals(MixinFieldViolationKind.EXTERNAL_TYPE_OR_ARRAY, byName["ssoptimizer\$buf"]?.kind)
        assertEquals(MixinFieldViolationKind.STATIC_MUTABLE_FIELD, byName["ssoptimizer\$shared"]?.kind)
        assertEquals(MixinFieldViolationKind.STATE_CLASS_IMPLEMENTS_EXTERNAL_INTERFACE, byName["ssoptimizer\$spriteState"]?.kind)
        assertEquals("com.fs.starfarer.api.graphics.SpriteAPI", byName["ssoptimizer\$spriteState"]?.detail)
        assertEquals(MixinFieldViolationKind.STATE_CLASS_IMPLEMENTS_EXTERNAL_INTERFACE, byName["ssoptimizer\$listState"]?.kind)
        assertEquals("java.util.ArrayList", byName["ssoptimizer\$listState"]?.detail)
    }

    @Test
    fun ignoresNonMixinClasses(@TempDir tempDir: Path) {
        val classesDir = tempDir.toFile()
        writeClass(classesDir, "github/kasuminova/ssoptimizer/normal/RegularClass") { cw ->
            cw.visit(
                Opcodes.V21,
                Opcodes.ACC_PUBLIC,
                "github/kasuminova/ssoptimizer/normal/RegularClass",
                null,
                "java/lang/Object",
                null
            )
            cw.visitField(Opcodes.ACC_PRIVATE, "font", "Lcom/fs/graphics/font/BitmapFont;", null, null).visitEnd()
            cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "cache", "Ljava/util/Map;", null, null).visitEnd()
        }

        val result = MixinFieldBytecodeScanner.scanClassesDirs(listOf(classesDir))
        assertEquals(0, result.scannedMixinCount)
        assertTrue(result.violations.isEmpty())
    }

    private fun writeClass(classesDir: File, internalName: String, builder: (ClassWriter) -> Unit) {
        val cw = ClassWriter(0)
        builder(cw)
        cw.visitEnd()
        val outFile = File(classesDir, "$internalName.class")
        outFile.parentFile.mkdirs()
        outFile.writeBytes(cw.toByteArray())
    }

}
