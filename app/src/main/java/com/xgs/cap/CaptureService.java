package com.xgs.cap;

import static android.graphics.Bitmap.CompressFormat.JPEG;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.IBinder;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

public class CaptureService extends ICaptureService.Stub {
    private boolean isServiceRunning = true;
    private int port;

    @Override
    public void destroy() {
        isServiceRunning = false;
    }

    @Override
    public void doCap(int port) {
        Log.d(MainActivity.TAG, "call doCap...");
        this.port = port;
        doAction();
    }

    /**
     * @noinspection BusyWait
     */
    public void doAction() {
        new Thread(){
            @Override
            public void run() {
                super.run();
                if (isServiceRunning) {
                    try (Socket socket = new Socket(InetAddress.getLocalHost(), port)) {
                        OutputStream out = socket.getOutputStream();

                        String path = captureSecureWindow();
                            if (path != null) {
                                out.write(("截图成功,保存在：" + path).getBytes(StandardCharsets.UTF_8));
                            } else {
                                out.write(("截图失败！").getBytes(StandardCharsets.UTF_8));
                            }

                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                }
            }
        }.start();

    }

    static String captureSecureWindow() {
        try {
            int[] size = getPhysicalDisplaySize();
            Log.d(MainActivity.TAG, "display size:" + size[0] + " x " + size[1]);

            Bitmap bitmap = captureBitmap(size[0], size[1]);
            if (bitmap == null) {
                Log.d(MainActivity.TAG, "screencap failed: bitmap is null");
                return null;
            }
            bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true);

            Date now = new Date();
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd_HH:mm:ss");
            String formattedString = sdf.format(now);

            String savePath = "/data/local/tmp/" + formattedString + ".jpg";
            File imageFile = new File(savePath);
            OutputStream outputStream = new FileOutputStream(imageFile);
            boolean success = bitmap.compress(JPEG, 100, outputStream);
            if (success) {
                Log.d(MainActivity.TAG, "screencap saved successfully to: " + imageFile.getAbsolutePath());
            } else {
                Log.d(MainActivity.TAG, "Failed to save screencap.");
                imageFile.delete();
            }
            return savePath;
        } catch (Exception e) {
            Log.d(MainActivity.TAG, "screencap err:" + e.getMessage());
            e.printStackTrace();
        }
        return null;
    }

    private static Bitmap captureBitmap(int width, int height) {
        Bitmap bitmap;

        // Android 14/15 AOSP path. This is the original implementation path.
        bitmap = captureByWindowScreenCapture(width, height);
        if (bitmap != null) {
            Log.d(MainActivity.TAG, "capture success by android.window.ScreenCapture");
            return bitmap;
        }

        bitmap = captureByWindowScreenCaptureDisplayArgs(width, height);
        if (bitmap != null) {
            Log.d(MainActivity.TAG, "capture success by android.window.ScreenCapture.DisplayCaptureArgs");
            return bitmap;
        }

        // Android 11~13 AOSP used SurfaceControl hidden APIs. OEM ROMs may expose slightly
        // different signatures, so keep several compatible fallbacks.
        bitmap = captureBySurfaceControlDisplayCaptureArgs(width, height);
        if (bitmap != null) {
            Log.d(MainActivity.TAG, "capture success by SurfaceControl.DisplayCaptureArgs");
            return bitmap;
        }

        bitmap = captureBySurfaceControlScreenshotToBuffer(width, height);
        if (bitmap != null) {
            Log.d(MainActivity.TAG, "capture success by SurfaceControl.screenshotToBuffer");
            return bitmap;
        }

        bitmap = captureBySurfaceControlScreenshot(width, height);
        if (bitmap != null) {
            Log.d(MainActivity.TAG, "capture success by SurfaceControl.screenshot");
        }
        return bitmap;
    }

    private static Bitmap captureByWindowScreenCapture(int width, int height) {
        try {
            Class<?> builderClass = Class.forName("android.window.ScreenCapture$CaptureArgs$Builder");
            Object builder = newInstance(builderClass);
            invokeOptional(builder, "setSourceCrop", new Class[]{Rect.class}, new Rect(0, 0, width, height));
            invokeOptional(builder, "setCaptureSecureLayers", new Class[]{boolean.class}, true);
            invokeOptional(builder, "setAllowProtected", new Class[]{boolean.class}, true);
            Object captureArgs = invokeRequired(builder, "build", new Class[]{});

            Class<?> screenCaptureClass = Class.forName("android.window.ScreenCapture");
            Object listener = invokeStaticRequired(screenCaptureClass, "createSyncCaptureListener", new Class[]{});

            Object windowManagerService = Class.forName("android.view.WindowManagerGlobal")
                    .getMethod("getWindowManagerService")
                    .invoke(null);
            Class<?> captureArgsClass = Class.forName("android.window.ScreenCapture$CaptureArgs");
            Class<?> listenerClass = Class.forName("android.window.ScreenCapture$ScreenCaptureListener");
            Method captureDisplay = getMethod(windowManagerService.getClass(), "captureDisplay",
                    int.class, captureArgsClass, listenerClass);
            captureDisplay.invoke(windowManagerService, 0, captureArgs, listener);

            Object buffer = invokeRequired(listener, "getBuffer", new Class[]{});
            return bitmapFromCaptureResult(buffer);
        } catch (Throwable e) {
            logFallbackError("android.window.ScreenCapture", e);
            return null;
        }
    }

    private static Bitmap captureByWindowScreenCaptureDisplayArgs(int width, int height) {
        try {
            Class<?> screenCaptureClass = Class.forName("android.window.ScreenCapture");
            Class<?> surfaceControlClass = Class.forName("android.view.SurfaceControl");
            IBinder displayToken = getDisplayToken(surfaceControlClass);
            if (displayToken == null) {
                Log.d(MainActivity.TAG, "ScreenCapture display token is null");
                return null;
            }

            Class<?> argsClass = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs");
            Class<?> builderClass = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs$Builder");
            Object builder = newBuilderWithDisplayToken(builderClass, displayToken);
            invokeOptional(builder, "setSourceCrop", new Class[]{Rect.class}, new Rect(0, 0, width, height));
            invokeOptional(builder, "setSize", new Class[]{int.class, int.class}, width, height);
            invokeOptional(builder, "setFrameScale", new Class[]{float.class}, 1.0f);
            invokeOptional(builder, "setCaptureSecureLayers", new Class[]{boolean.class}, true);
            invokeOptional(builder, "setAllowProtected", new Class[]{boolean.class}, true);
            Object captureArgs = invokeRequired(builder, "build", new Class[]{});

            Method captureDisplay = getMethod(screenCaptureClass, "captureDisplay", argsClass);
            Object result = captureDisplay.invoke(null, captureArgs);
            return bitmapFromCaptureResult(result);
        } catch (Throwable e) {
            logFallbackError("ScreenCapture.DisplayCaptureArgs", e);
            return null;
        }
    }

    private static Bitmap captureBySurfaceControlDisplayCaptureArgs(int width, int height) {
        try {
            Class<?> surfaceControlClass = Class.forName("android.view.SurfaceControl");
            IBinder displayToken = getDisplayToken(surfaceControlClass);
            if (displayToken == null) {
                Log.d(MainActivity.TAG, "SurfaceControl display token is null");
                return null;
            }

            Class<?> argsClass = Class.forName("android.view.SurfaceControl$DisplayCaptureArgs");
            Class<?> builderClass = Class.forName("android.view.SurfaceControl$DisplayCaptureArgs$Builder");
            Object builder = newBuilderWithDisplayToken(builderClass, displayToken);
            invokeOptional(builder, "setSourceCrop", new Class[]{Rect.class}, new Rect(0, 0, width, height));
            invokeOptional(builder, "setSize", new Class[]{int.class, int.class}, width, height);
            invokeOptional(builder, "setFrameScale", new Class[]{float.class}, 1.0f);
            invokeOptional(builder, "setCaptureSecureLayers", new Class[]{boolean.class}, true);
            invokeOptional(builder, "setAllowProtected", new Class[]{boolean.class}, true);
            Object captureArgs = invokeRequired(builder, "build", new Class[]{});

            Method captureDisplay = getMethod(surfaceControlClass, "captureDisplay", argsClass);
            Object result = captureDisplay.invoke(null, captureArgs);
            return bitmapFromCaptureResult(result);
        } catch (Throwable e) {
            logFallbackError("SurfaceControl.DisplayCaptureArgs", e);
            return null;
        }
    }

    private static Bitmap captureBySurfaceControlScreenshotToBuffer(int width, int height) {
        Class<?> surfaceControlClass;
        try {
            surfaceControlClass = Class.forName("android.view.SurfaceControl");
        } catch (Throwable e) {
            return null;
        }

        Rect crop = new Rect(0, 0, width, height);
        Object result;

        result = invokeStaticOptional(surfaceControlClass, "screenshotToBuffer",
                new Class[]{Rect.class, int.class, int.class, boolean.class, int.class},
                crop, width, height, false, 0);
        Bitmap bitmap = bitmapFromCaptureResult(result);
        if (bitmap != null) return bitmap;

        result = invokeStaticOptional(surfaceControlClass, "screenshotToBuffer",
                new Class[]{Rect.class, int.class, int.class, int.class}, crop, width, height, 0);
        bitmap = bitmapFromCaptureResult(result);
        if (bitmap != null) return bitmap;

        result = invokeStaticOptional(surfaceControlClass, "screenshotToBuffer",
                new Class[]{int.class, int.class}, width, height);
        return bitmapFromCaptureResult(result);
    }

    private static Bitmap captureBySurfaceControlScreenshot(int width, int height) {
        Class<?> surfaceControlClass;
        try {
            surfaceControlClass = Class.forName("android.view.SurfaceControl");
        } catch (Throwable e) {
            return null;
        }

        Rect crop = new Rect(0, 0, width, height);
        Object result;

        result = invokeStaticOptional(surfaceControlClass, "screenshot",
                new Class[]{Rect.class, int.class, int.class, boolean.class, int.class},
                crop, width, height, false, 0);
        Bitmap bitmap = bitmapFromCaptureResult(result);
        if (bitmap != null) return bitmap;

        result = invokeStaticOptional(surfaceControlClass, "screenshot",
                new Class[]{Rect.class, int.class, int.class, int.class}, crop, width, height, 0);
        bitmap = bitmapFromCaptureResult(result);
        if (bitmap != null) return bitmap;

        result = invokeStaticOptional(surfaceControlClass, "screenshot",
                new Class[]{int.class, int.class}, width, height);
        return bitmapFromCaptureResult(result);
    }

    private static Bitmap bitmapFromCaptureResult(Object result) {
        if (result == null) return null;
        if (result instanceof Bitmap) return (Bitmap) result;

        Object bitmap = invokeOptional(result, "asBitmap", new Class[]{});
        if (bitmap instanceof Bitmap) return (Bitmap) bitmap;

        return null;
    }

    private static IBinder getDisplayToken(Class<?> surfaceControlClass) {
        Object token = invokeStaticOptional(surfaceControlClass, "getInternalDisplayToken", new Class[]{});
        if (token instanceof IBinder) return (IBinder) token;

        try {
            Object ids = invokeStaticOptional(surfaceControlClass, "getPhysicalDisplayIds", new Class[]{});
            if (ids instanceof long[] && ((long[]) ids).length > 0) {
                token = invokeStaticOptional(surfaceControlClass, "getPhysicalDisplayToken",
                        new Class[]{long.class}, ((long[]) ids)[0]);
                if (token instanceof IBinder) return (IBinder) token;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object newBuilderWithDisplayToken(Class<?> builderClass, IBinder displayToken)
            throws Exception {
        try {
            Constructor<?> constructor = builderClass.getDeclaredConstructor(IBinder.class);
            constructor.setAccessible(true);
            return constructor.newInstance(displayToken);
        } catch (NoSuchMethodException ignored) {
            Object builder = newInstance(builderClass);
            invokeOptional(builder, "setDisplayToken", new Class[]{IBinder.class}, displayToken);
            return builder;
        }
    }

    private static Object newInstance(Class<?> cls) throws Exception {
        Constructor<?> constructor = cls.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static Object invokeRequired(Object receiver, String name, Class<?>[] parameterTypes,
                                         Object... args) throws Exception {
        Method method = getMethod(receiver.getClass(), name, parameterTypes);
        return method.invoke(receiver, args);
    }

    private static Object invokeStaticRequired(Class<?> cls, String name, Class<?>[] parameterTypes,
                                               Object... args) throws Exception {
        Method method = getMethod(cls, name, parameterTypes);
        return method.invoke(null, args);
    }

    private static Object invokeOptional(Object receiver, String name, Class<?>[] parameterTypes,
                                         Object... args) {
        if (receiver == null) return null;
        try {
            return invokeRequired(receiver, name, parameterTypes, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeStaticOptional(Class<?> cls, String name, Class<?>[] parameterTypes,
                                               Object... args) {
        try {
            return invokeStaticRequired(cls, name, parameterTypes, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method getMethod(Class<?> cls, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        try {
            Method method = cls.getMethod(name, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            Method method = cls.getDeclaredMethod(name, parameterTypes);
            method.setAccessible(true);
            return method;
        }
    }

    private static void logFallbackError(String path, Throwable throwable) {
        Throwable cause = throwable;
        if (throwable instanceof InvocationTargetException && throwable.getCause() != null) {
            cause = throwable.getCause();
        }
        Log.d(MainActivity.TAG, path + " unavailable: " + cause.getClass().getSimpleName()
                + ": " + cause.getMessage());
    }

    private static int[] getPhysicalDisplaySize() {
        int physicalWidth = 0;
        int physicalHeight = 0;
        int overrideWidth = 0;
        int overrideHeight = 0;
        try {
            String displaySize = runCmd("cmd window size").trim();
            String[] lines = displaySize.split("\\n");
            for (String line : lines) {
                int index = line.indexOf(": ");
                if (index < 0) continue;
                String value = line.substring(index + 2).trim();
                if (!value.contains("x")) continue;
                String[] widthAndHeight = value.split("x");
                int width = Integer.parseInt(widthAndHeight[0].trim());
                int height = Integer.parseInt(widthAndHeight[1].trim());
                if (line.startsWith("Override size")) {
                    overrideWidth = width;
                    overrideHeight = height;
                } else if (line.startsWith("Physical size")) {
                    physicalWidth = width;
                    physicalHeight = height;
                }
            }
        } catch (Throwable e) {
            Log.d(MainActivity.TAG, "parse display size failed: " + e.getMessage());
        }
        int width = overrideWidth > 0 ? overrideWidth : physicalWidth;
        int height = overrideHeight > 0 ? overrideHeight : physicalHeight;
        if (width <= 0 || height <= 0) {
            width = 1080;
            height = 1920;
        }
        return new int[]{width, height};
    }


    public static String runCmd(String cmd) {
        String result = "";
        try {
            java.lang.Process process = Runtime.getRuntime().exec(cmd);
            InputStream inputStream = process.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(inputStream));
            String line = "";
            while ((line = br.readLine()) != null) {
//                Log.d("XGS", line);
                result += line + "\n";
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return result;
    }
}
