package io.github.quangvnmc.applinkverify;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class ModernHook extends XposedModule {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean EARLY_ATTEMPT = new AtomicBoolean(false);

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        boolean systemServer = false;
        try {
            systemServer = param.isSystemServer();
        } catch (Throwable ignored) {
        }
        if (!systemServer) {
            return;
        }
        if (EARLY_ATTEMPT.compareAndSet(false, true)) {
            installFromVisibleLoader();
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            install(param.getClassLoader());
        } catch (Throwable ignored) {
        }
    }

    private void installFromVisibleLoader() {
        ClassLoader[] loaders = new ClassLoader[]{
                ModernHook.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        Set<ClassLoader> tried = new HashSet<>();
        for (ClassLoader loader : loaders) {
            if (loader == null || !tried.add(loader)) {
                continue;
            }
            try {
                Class.forName(Approver.SERVICE_CLASS, false, loader);
            } catch (Throwable ignored) {
                continue;
            }
            install(loader);
            return;
        }
    }

    private void install(ClassLoader classLoader) {
        if (classLoader == null) {
            return;
        }
        if (INSTALLED.get()) {
            return;
        }
        synchronized (ModernHook.class) {
            if (INSTALLED.get()) {
                return;
            }
            try {
                Class<?> service = Approver.findService(classLoader);
                int hooks = 0;
                for (Method method : collectMethods(service)) {
                    String name = method.getName();
                    if (!"approvalLevelForDomain".equals(name)
                            && !"filterToApprovedApp".equals(name)) {
                        continue;
                    }
                    try {
                        register(method);
                        hooks++;
                    } catch (Throwable ignored) {
                    }
                }
                if (hooks > 0) {
                    INSTALLED.set(true);
                    AppLinkConfig.warmUp();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void register(Method method) {
        if ("approvalLevelForDomain".equals(method.getName())) {
            hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Integer level = Approver.approvalLevelFor(
                                    chain.getThisObject(), chain.getArgs());
                            if (level != null) {
                                return level;
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
        } else {
            hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object original = chain.proceed();
                        try {
                            Object forced = Approver.forceApprovedList(
                                    chain.getThisObject(), original, chain.getArgs());
                            if (forced != null) {
                                return forced;
                            }
                        } catch (Throwable ignored) {
                        }
                        return original;
                    });
        }
        safeDeoptimize(method);
    }

    private static List<Method> collectMethods(Class<?> service) {
        List<Method> methods = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Class<?> type = service; type != null && type != Object.class;
                type = type.getSuperclass()) {
            try {
                for (Method method : type.getDeclaredMethods()) {
                    if (seen.add(method.toGenericString())) {
                        methods.add(method);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return methods;
    }

    private void safeDeoptimize(Method method) {
        try {
            deoptimize(method);
        } catch (Throwable ignored) {
        }
    }
}
