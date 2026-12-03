// // License & Terms
//
// This file is part of **Cascara macOS Files**.
//
// **Cascara macOS Files** is free software: you can redistribute
// it and/or modify them without restriction under the terms of
// the MIT License.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
// MIT License for more details.

package io.github.qishr.cascara.macos.files;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class MacosMovedFileListener implements AutoCloseable {

    private static final AtomicLong CLASS_COUNTER = new AtomicLong(0);

    private final AtomicReference<Path> watchedPath = new AtomicReference<>();
    private final AtomicReference<MovedFileHandler> movedFileHandler = new AtomicReference<>();
    private final Object lock = new Object();

    private Pointer presenterClass;
    private Pointer registeredPresenter;

    // Strong per-instance references prevent GC while this listener is active
    private final Callback presentedItemUrlCallback;
    private final Callback presentedItemOperationQueueCallback;
    private final Callback presentedItemDidMoveCallback;

    private interface Foundation extends Library {
        Foundation INSTANCE = Native.load("Foundation", Foundation.class);

        Pointer objc_getClass(String className);
        Pointer sel_registerName(String selectorName);
        Pointer objc_msgSend(Pointer receiver, Pointer selector, Object... args);
    }

    private interface ObjCRuntime extends Library {
        ObjCRuntime INSTANCE = Native.load("objc", ObjCRuntime.class);

        Pointer objc_allocateClassPair(Pointer superclass, String name, int extraBytes);
        void objc_registerClassPair(Pointer cls);
        boolean class_addMethod(Pointer cls, Pointer name, Callback imp, String types);
        boolean class_addProtocol(Pointer cls, Pointer protocol);
        Pointer objc_getProtocol(String name);
    }

    @FunctionalInterface
    public interface MovedFileHandler {
        void onFileMoved(Path newPath);
    }

    public MacosMovedFileListener() {
        this.presentedItemUrlCallback = new Callback() {
            @SuppressWarnings("unused")
            public Pointer invoke(Pointer self, Pointer cmd) {
                Path current = watchedPath.get();
                if (current == null) {
                    return null;
                }
                return fileUrlFromPath(current);
            }
        };

        this.presentedItemOperationQueueCallback = new Callback() {
            @SuppressWarnings("unused")
            public Pointer invoke(Pointer self, Pointer cmd) {
                Pointer queueClass = Foundation.INSTANCE.objc_getClass("NSOperationQueue");
                return Foundation.INSTANCE.objc_msgSend(queueClass, sel("mainQueue"));
            }
        };

        this.presentedItemDidMoveCallback = new Callback() {
            @SuppressWarnings("unused")
            public void invoke(Pointer self, Pointer cmd, Pointer newUrl) {
                Path destination = pathFromFileUrl(newUrl);
                if (destination == null) {
                    return;
                }
                watchedPath.set(destination);
                MovedFileHandler handler = movedFileHandler.get();
                if (handler != null) {
                    handler.onFileMoved(destination);
                }
            }
        };
    }

    public void setHandler(MovedFileHandler handler) {
        movedFileHandler.set(handler);
    }

    public void watch(Path filePath) {
        if (!isMacOs() || filePath == null) {
            return;
        }
        Path normalized = filePath.toAbsolutePath().normalize();

        synchronized (lock) {
            unwatchLocked();
            watchedPath.set(normalized);

            try {
                Pointer cls = getOrCreatePresenterClassLocked();
                Pointer instance = Foundation.INSTANCE.objc_msgSend(
                        Foundation.INSTANCE.objc_msgSend(cls, sel("alloc")),
                        sel("init"));

                Pointer coordinatorClass = Foundation.INSTANCE.objc_getClass("NSFileCoordinator");
                Foundation.INSTANCE.objc_msgSend(
                        coordinatorClass,
                        sel("addFilePresenter:"),
                        instance);

                registeredPresenter = instance;
            } catch (RuntimeException e) {
                watchedPath.set(null);
            }
        }
    }

    public void unwatch() {
        if (!isMacOs()) {
            return;
        }
        synchronized (lock) {
            unwatchLocked();
        }
    }

    @Override
    public void close() {
        unwatch();
    }

    private void unwatchLocked() {
        Pointer instance = registeredPresenter;
        registeredPresenter = null;
        watchedPath.set(null);

        if (instance != null) {
            try {
                Pointer coordinatorClass = Foundation.INSTANCE.objc_getClass("NSFileCoordinator");
                Foundation.INSTANCE.objc_msgSend(
                        coordinatorClass,
                        sel("removeFilePresenter:"),
                        instance);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private Pointer getOrCreatePresenterClassLocked() {
        if (presenterClass != null) {
            return presenterClass;
        }

        String uniqueName = "CascaraFilePresenter_" + CLASS_COUNTER.incrementAndGet();
        Pointer nsObject = Foundation.INSTANCE.objc_getClass("NSObject");
        Pointer cls = ObjCRuntime.INSTANCE.objc_allocateClassPair(nsObject, uniqueName, 0);

        Pointer protocol = ObjCRuntime.INSTANCE.objc_getProtocol("NSFilePresenter");
        if (protocol != null) {
            ObjCRuntime.INSTANCE.class_addProtocol(cls, protocol);
        }

        // - (NSURL *)presentedItemURL
        ObjCRuntime.INSTANCE.class_addMethod(
                cls,
                sel("presentedItemURL"),
                presentedItemUrlCallback,
                "@@:");

        // - (NSOperationQueue *)presentedItemOperationQueue
        ObjCRuntime.INSTANCE.class_addMethod(
                cls,
                sel("presentedItemOperationQueue"),
                presentedItemOperationQueueCallback,
                "@:");

        // - (void)presentedItemDidMoveToURL:(NSURL *)newURL
        ObjCRuntime.INSTANCE.class_addMethod(
                cls,
                sel("presentedItemDidMoveToURL:"),
                presentedItemDidMoveCallback,
                "v@:@");

        ObjCRuntime.INSTANCE.objc_registerClassPair(cls);
        presenterClass = cls;
        return cls;
    }

    private static Pointer fileUrlFromPath(Path path) {
        Pointer nsStringClass = Foundation.INSTANCE.objc_getClass("NSString");
        Pointer nsUrlClass = Foundation.INSTANCE.objc_getClass("NSURL");

        Pointer nsPath = Foundation.INSTANCE.objc_msgSend(
                nsStringClass,
                sel("stringWithUTF8String:"),
                path.toString());

        return Foundation.INSTANCE.objc_msgSend(
                nsUrlClass,
                sel("fileURLWithPath:"),
                nsPath);
    }

    private static Path pathFromFileUrl(Pointer nsUrl) {
        if (nsUrl == null || Pointer.nativeValue(nsUrl) == 0L) {
            return null;
        }

        Pointer isFileUrlObj = Foundation.INSTANCE.objc_msgSend(nsUrl, sel("isFileURL"));
        if (isFileUrlObj == null || Pointer.nativeValue(isFileUrlObj) == 0L) {
            return null;
        }

        Pointer pathPtr = Foundation.INSTANCE.objc_msgSend(nsUrl, sel("path"));
        if (pathPtr == null || Pointer.nativeValue(pathPtr) == 0L) {
            return null;
        }

        Pointer utf8Ptr = Foundation.INSTANCE.objc_msgSend(pathPtr, sel("UTF8String"));
        if (utf8Ptr == null || Pointer.nativeValue(utf8Ptr) == 0L) {
            return null;
        }

        String rawPath = utf8Ptr.getString(0, "UTF-8");
        return rawPath != null ? Paths.get(rawPath) : null;
    }

    private static Pointer sel(String name) {
        return Foundation.INSTANCE.sel_registerName(name);
    }

    private static boolean isMacOs() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase().contains("mac");
    }
}