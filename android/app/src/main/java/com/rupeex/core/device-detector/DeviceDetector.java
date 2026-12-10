package com.rupeex.core.device.detector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.StatFs;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import com.rupeex.R;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

/**
 * Detecta las capacidades de hardware del dispositivo Android.
 * Usado por RupeeX para ajustar automÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ticamente los grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos y predecir FPS.
 */
public class DeviceDetector {

    /** Nivel de rendimiento detectado del dispositivo */
    public enum PerformanceTier {
        LOW,      // Dispositivo modesto -> GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos BAJO por defecto
        MEDIUM,   // Gama media -> GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos MEDIO por defecto
        HIGH      // Gama alta / gaming phone -> GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos ALTO por defecto
    }

    /** InformaciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n completa del dispositivo */
    public static final class DeviceInfo {
        public final String model;
        public final String manufacturer;
        public final String gpu;
        public final String cpuArchitecture;
        public final int cpuCores;
        public final int ramTotalMb;
        public final int ramAvailableMb;
        public final int androidApiLevel;
        public final String vulkanVersion;
        public final boolean hasTurnipDriver;
        public final PerformanceTier tier;
        public final int screenWidth;
        public final int screenHeight;
        public final float screenDensity;

        public DeviceInfo(String model, String manufacturer, String gpu,
                          String cpuArchitecture, int cpuCores, int ramTotalMb,
                          int ramAvailableMb, int androidApiLevel, String vulkanVersion,
                          boolean hasTurnipDriver, PerformanceTier tier,
                          int screenWidth, int screenHeight, float screenDensity) {
            this.model = model;
            this.manufacturer = manufacturer;
            this.gpu = gpu;
            this.cpuArchitecture = cpuArchitecture;
            this.cpuCores = cpuCores;
            this.ramTotalMb = ramTotalMb;
            this.ramAvailableMb = ramAvailableMb;
            this.androidApiLevel = androidApiLevel;
            this.vulkanVersion = vulkanVersion;
            this.hasTurnipDriver = hasTurnipDriver;
            this.tier = tier;
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.screenDensity = screenDensity;
        }
    }

    private final Context context;

    public DeviceDetector(Context context) {
        this.context = context;
    }

    /**
     * Detecta toda la informaciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n del dispositivo y determina su nivel de rendimiento.
     */
    public DeviceInfo detect() {
        String model = Build.MODEL;
        String manufacturer = Build.MANUFACTURER;
        String gpu = detectGpu();
        String cpuArch = detectCpuArchitecture();
        int cpuCores = detectCpuCores();
        int ramTotal = detectTotalRamMb();
        int ramAvail = detectAvailableRamMb();
        int apiLevel = Build.VERSION.SDK_INT;
        String vulkan = detectVulkanVersion();
        boolean turnip = hasTurnipDriver();
        PerformanceTier tier = classifyTier(gpu, cpuCores, ramTotal, ramAvail, turnip);

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            wm.getDefaultDisplay().getMetrics(metrics);
        } else {
            metrics.setToDefaults();
        }

        return new DeviceInfo(
                model, manufacturer, gpu, cpuArch, cpuCores,
                ramTotal, ramAvail, apiLevel, vulkan, turnip, tier,
                metrics.widthPixels, metrics.heightPixels, metrics.density
        );
    }

    /** Detecta la GPU basada en el renderer OpenGL reportado.
     *  glGetString sin contexto GL en el hilo principal devuelve null,
     *  asi que se crea un contexto EGL temporal en un hilo aparte. */
    private String detectGpu() {
        final String[] result = new String[1];
        Thread t = new Thread(() -> {
            try {
                android.opengl.EGLDisplay display = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
                if (display == android.opengl.EGL14.EGL_NO_DISPLAY) return;
                int[] version = new int[2];
                if (!android.opengl.EGL14.eglInitialize(display, version, 0, version, 1)) return;
                int[] configAttribs = {
                        android.opengl.EGL14.EGL_RED_SIZE, 8,
                        android.opengl.EGL14.EGL_GREEN_SIZE, 8,
                        android.opengl.EGL14.EGL_BLUE_SIZE, 8,
                        android.opengl.EGL14.EGL_ALPHA_SIZE, 8,
                        android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                        android.opengl.EGL14.EGL_NONE
                };
                android.opengl.EGLConfig[] configs = new android.opengl.EGLConfig[1];
                int[] numConfigs = new int[1];
                if (!android.opengl.EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)) return;
                int[] ctxAttribs = {
                        android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                        android.opengl.EGL14.EGL_NONE
                };
                android.opengl.EGLContext ctx = android.opengl.EGL14.eglCreateContext(
                        display, configs[0], android.opengl.EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
                if (ctx == android.opengl.EGL14.EGL_NO_CONTEXT) return;
                // Superficie 1x1 para poder hacer current el contexto
                android.opengl.EGLSurface surface = android.opengl.EGL14.eglCreatePbufferSurface(
                        display, configs[0], new int[]{android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE}, 0);
                if (surface == android.opengl.EGL14.EGL_NO_SURFACE) return;
                if (android.opengl.EGL14.eglMakeCurrent(display, surface, surface, ctx)) {
                    result[0] = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER);
                }
                android.opengl.EGL14.eglMakeCurrent(display, android.opengl.EGL14.EGL_NO_SURFACE,
                        android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
                android.opengl.EGL14.eglDestroySurface(display, surface);
                android.opengl.EGL14.eglDestroyContext(display, ctx);
                android.opengl.EGL14.eglTerminate(display);
            } catch (Throwable ignored) {
            }
        }, "rupeex-gpu-detect");
        t.start();
        try { t.join(1500); } catch (InterruptedException ignored) {}
        return result[0] != null ? result[0] : "Unknown";
    }

    /** Detecta la arquitectura de CPU */
    private String detectCpuArchitecture() {
        return Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown";
    }

    /** Detecta el nÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Âºmero de cores de CPU */
    private int detectCpuCores() {
        try {
            return Runtime.getRuntime().availableProcessors();
        } catch (Exception e) {
            return 4;
        }
    }

    /** Detecta la RAM total en MB (MemoryInfo.totalMem; antes se media el
     *  almacenamiento con StatFs y salian cientos de miles de MB) */
    private int detectTotalRamMb() {
        try {
            android.app.ActivityManager actMgr = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo memInfo = new android.app.ActivityManager.MemoryInfo();
            if (actMgr != null) {
                actMgr.getMemoryInfo(memInfo);
                return (int) (memInfo.totalMem / (1024 * 1024));
            }
        } catch (Exception ignored) {}
        return 4096;
    }

    /** Detecta la RAM disponible en MB (aproximada) */
    private int detectAvailableRamMb() {
        android.app.ActivityManager actMgr = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo memInfo = new android.app.ActivityManager.MemoryInfo();
        if (actMgr != null) {
            actMgr.getMemoryInfo(memInfo);
            return (int) (memInfo.availMem / (1024 * 1024));
        }
        return 2048;
    }

    /** Detecta la versiÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n de Vulkan disponible */
    private String detectVulkanVersion() {
        PackageManager pm = context.getPackageManager();
        if (pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)) {
            return "1.3+";
        }
        return "1.0/1.1";
    }

    /** Detecta si el dispositivo tiene el driver Turnip (Vulkan para Qualcomm) */
    private boolean hasTurnipDriver() {
        // Turnip se identifica tÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â­picamente por "turnip" o "fd" en el renderer
        String renderer = detectGpu().toLowerCase();
        return renderer.contains("turnip") || renderer.contains("freedreno");
    }

    /**
     * Clasifica el dispositivo en un nivel de rendimiento.
     * RupeeX usa esto para definir los grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos por defecto.
     */
    private PerformanceTier classifyTier(String gpu, int cpuCores, int ramTotalMb,
                                         int ramAvailMb, boolean turnip) {
        String gpuLower = gpu.toLowerCase();

        // Alto: Adreno 7xx/8xx, Mali-G7xx/G8xx, 8+ cores, 8GB+ RAM, Turnip
        boolean highGpu = gpuLower.contains("adreno 7") || gpuLower.contains("adreno 8")
                || gpuLower.contains("mali-g7") || gpuLower.contains("mali-g8")
                || gpuLower.contains("apple");
        boolean highCpu = cpuCores >= 8;
        boolean highRam = ramTotalMb >= 8192;
        boolean highTurnip = turnip;

        // Bajo: Adreno 5xx/6xx antiguo, Mali-G3x/G5x, 4 cores, 4GB RAM o menos
        boolean lowGpu = gpuLower.contains("adreno 5") || gpuLower.contains("adreno 61")
                || gpuLower.contains("mali-g3") || gpuLower.contains("mali-g51");
        boolean lowRam = ramTotalMb <= 4096;
        boolean lowCpu = cpuCores <= 4;

        int score = 0;
        if (highGpu) score += 3;
        if (highCpu) score += 2;
        if (highRam) score += 3;
        if (highTurnip) score += 2;

        if (lowGpu) score -= 2;
        if (lowRam) score -= 2;
        if (lowCpu) score -= 1;

        if (score >= 6) return PerformanceTier.HIGH;
        if (score >= 2) return PerformanceTier.MEDIUM;
        return PerformanceTier.LOW;
    }
}





