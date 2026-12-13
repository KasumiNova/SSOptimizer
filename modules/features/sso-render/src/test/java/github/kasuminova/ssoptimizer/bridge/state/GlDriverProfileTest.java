package github.kasuminova.ssoptimizer.bridge.state;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlDriverProfileTest {

    @Test
    void detectsWindowsIntelIrisXeArcAndUhd() {
        final GlDriverProfile irisXe = GlDriverProfile.detect(
                "Windows 11",
                "Intel",
                "Intel(R) Iris(R) Xe Graphics",
                "4.6.0 - Build 32.0.101.7092");
        assertTrue(irisXe.isWindowsIntel());
        assertTrue(irisXe.requireSharedContextLock());
        assertTrue(irisXe.avoidClientVertexArrays());

        final GlDriverProfile arc = GlDriverProfile.detect(
                "Windows 11",
                "Intel",
                "Intel(R) Arc(TM) Graphics",
                "4.6.0 - Build 32.0.101.9150");
        assertTrue(arc.isWindowsIntel());
        assertTrue(arc.requireSharedContextLock());
        assertTrue(arc.avoidClientVertexArrays());

        final GlDriverProfile uhdFallbackVendor = GlDriverProfile.detect(
                "Windows 10",
                "",
                "Intel(R) UHD Graphics 770",
                "4.6.0");
        assertTrue(uhdFallbackVendor.isWindowsIntel());
        assertTrue(uhdFallbackVendor.requireSharedContextLock());
        assertTrue(uhdFallbackVendor.avoidClientVertexArrays());
    }

    @Test
    void doesNotFlagNvidiaAmdOrLinuxMesaIntel() {
        final GlDriverProfile nvidia = GlDriverProfile.detect(
                "Windows 11",
                "NVIDIA Corporation",
                "NVIDIA GeForce RTX 3060 Laptop GPU/PCIe/SSE2",
                "4.6.0 NVIDIA 560.94");
        assertFalse(nvidia.isWindowsIntel());
        assertFalse(nvidia.requireSharedContextLock());
        assertFalse(nvidia.avoidClientVertexArrays());

        final GlDriverProfile amd = GlDriverProfile.detect(
                "Windows 11",
                "ATI Technologies Inc.",
                "AMD Radeon RX 7800 XT",
                "4.6.0 Compatibility Profile Context");
        assertFalse(amd.isWindowsIntel());
        assertFalse(amd.requireSharedContextLock());
        assertFalse(amd.avoidClientVertexArrays());

        final GlDriverProfile linuxMesa = GlDriverProfile.detect(
                "Linux",
                "Intel",
                "Mesa Intel(R) Iris(R) Xe Graphics (TGL GT2)",
                "4.6 (Compatibility Profile) Mesa 24.2.0");
        assertFalse(linuxMesa.isWindowsIntel());
        assertFalse(linuxMesa.requireSharedContextLock());
        assertFalse(linuxMesa.avoidClientVertexArrays());
    }

    @Test
    void excludesTranslationLayersAndHandlesMissingStrings() {
        final GlDriverProfile zink = GlDriverProfile.detect(
                "Windows 11",
                "Mesa",
                "zink Vulkan 1.3(Intel(R) Iris(R) Xe Graphics)",
                "4.6 (Compatibility Profile) Mesa 24.1.0");
        assertFalse(zink.isWindowsIntel());
        assertFalse(zink.requireSharedContextLock());

        final GlDriverProfile d3d12 = GlDriverProfile.detect(
                "Windows 11",
                "Microsoft Corporation",
                "D3D12 (Intel(R) Iris(R) Xe Graphics)",
                "4.6 (Compatibility Profile) Mesa 24.0.0");
        assertFalse(d3d12.isWindowsIntel());
        assertFalse(d3d12.requireSharedContextLock());

        final GlDriverProfile llvmpipe = GlDriverProfile.detect(
                "Windows 11",
                "Intel",
                "llvmpipe (LLVM 17.0.6, 256 bits)",
                "4.5");
        assertFalse(llvmpipe.isWindowsIntel());

        final GlDriverProfile blank = GlDriverProfile.detect("", "", "", "");
        assertFalse(blank.isWindowsIntel());

        final GlDriverProfile missing = GlDriverProfile.detect(null, null, null, null);
        assertFalse(missing.isWindowsIntel());
        assertFalse(missing.requireSharedContextLock());
    }
}
