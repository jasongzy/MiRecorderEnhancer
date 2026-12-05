package com.jasongzy.mirecorderenhancer;

import android.app.Activity;
import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

final class AsrBinding {
    private final Method serviceGetter;
    private final Method reload;
    private final Method enqueue;
    private final Method labels;
    private final Method types;
    private final Constructor<?> newConfig;
    private final Integer constructorArg;
    private final Constructor<?> newTask;
    private final Method buildTask;
    private final Writer path;
    private final Writer sha1;
    private final Writer language;
    private final Method recognizeTypeLookup;
    private final Field recognizeType;
    private final Field retryFlag;

    static AsrBinding bind(Map<String, String> symbols, ClassLoader loader) throws ReflectiveOperationException {
        return new AsrBinding(symbols, loader);
    }

    private AsrBinding(Map<String, String> symbols, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> task = type(loader, AsrMatcher.TASK);
        Class<?> config = type(loader, symbols.get("asr.config"));
        Class<?> service = type(loader, symbols.get("asr.service"));
        Class<?> util = type(loader, symbols.get("asr.languages"));
        serviceGetter = type(loader, AsrMatcher.ACTIVITY).getMethod(symbols.get("asr.serviceGetter"));
        reload = symbols.containsKey("asr.reload") ? service.getMethod(symbols.get("asr.reload")) : null;
        enqueue = service.getMethod(symbols.get("asr.enqueue"), task);
        labels = util.getMethod(symbols.get("asr.labels"));
        types = util.getMethod(symbols.get("asr.types"));
        constructorArg = symbols.containsKey("asr.constructorArg") ? Integer.valueOf(symbols.get("asr.constructorArg")) : null;
        newConfig = constructorArg == null ? config.getConstructor() : config.getConstructor(int.class);
        boolean builder = symbols.containsKey("asr.build");
        buildTask = builder ? config.getMethod(symbols.get("asr.build")) : null;
        newTask = builder ? null : task.getConstructor(config);
        path = writer(config, symbols.get("asr.path"), String.class, builder);
        sha1 = writer(config, symbols.get("asr.sha1"), String.class, builder);
        language = writer(config, symbols.get("asr.language"), int.class, builder);
        if (symbols.containsKey("asr.retryFlag")) {
            recognizeTypeLookup = type(loader, symbols.get("asr.lookupOwner")).getMethod(
                    symbols.get("asr.lookup"), Context.class, String.class);
            recognizeType = recognizeTypeLookup.getReturnType().getField(symbols.get("asr.resultType"));
            retryFlag = config.getField(symbols.get("asr.retryFlag"));
        } else {
            recognizeTypeLookup = null;
            recognizeType = null;
            retryFlag = null;
        }
    }

    Object service(Activity activity) throws ReflectiveOperationException {
        return serviceGetter.invoke(activity);
    }

    void reload(Activity activity) throws ReflectiveOperationException {
        if (reload == null) return;
        Object service = service(activity);
        if (service != null) reload.invoke(service);
    }

    List<String> languages() throws ReflectiveOperationException {
        return list(labels, String.class);
    }

    List<Integer> languageTypes() throws ReflectiveOperationException {
        return list(types, Integer.class);
    }

    void enqueue(Context context, Object service, String filePath, String hash, int languageType)
            throws ReflectiveOperationException {
        Object config = constructorArg == null ? newConfig.newInstance() : newConfig.newInstance(constructorArg);
        config = path.set(config, filePath);
        config = sha1.set(config, hash);
        config = language.set(config, languageType);
        if (retryFlag != null) {
            Object result = recognizeTypeLookup.invoke(null, context, hash);
            retryFlag.setBoolean(config, recognizeType.getInt(result) != -1);
        }
        enqueue.invoke(service, buildTask == null ? newTask.newInstance(config) : buildTask.invoke(config));
    }

    private static <T> List<T> list(Method getter, Class<T> type) throws ReflectiveOperationException {
        if (!(getter.invoke(null) instanceof List<?> result) || result.isEmpty()
                || !result.stream().allMatch(type::isInstance)) {
            throw new IllegalStateException("Unexpected transcription languages");
        }
        @SuppressWarnings("unchecked")
        List<T> values = (List<T>) result;
        return values;
    }

    private static Class<?> type(ClassLoader loader, String descriptor) throws ClassNotFoundException {
        if (descriptor == null || !descriptor.startsWith("L") || !descriptor.endsWith(";")) {
            throw new ClassNotFoundException("Missing transcription symbol");
        }
        return loader.loadClass(descriptor.substring(1, descriptor.length() - 1).replace('/', '.'));
    }

    private static Writer writer(Class<?> config, String name, Class<?> parameter, boolean builder)
            throws ReflectiveOperationException {
        if (builder) {
            Method method = config.getMethod(name, parameter);
            return (instance, value) -> method.invoke(instance, value);
        }
        Field field = config.getField(name);
        return (instance, value) -> {
            field.set(instance, value);
            return instance;
        };
    }

    private interface Writer {
        Object set(Object instance, Object value) throws ReflectiveOperationException;
    }
}
