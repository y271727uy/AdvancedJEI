package com.y271727uy.advancedjei.integration.jei;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class JeiReflectionIntegration {
    private record FieldKey(Class<?> type, String name) {
    }

    private static final Map<FieldKey, Optional<Field>> FIELD_CACHE = new ConcurrentHashMap<>();

    private JeiReflectionIntegration() {
    }

    public static Object readField(Object target, String name) {
        if (target == null || name == null) return null;
        Field field = FIELD_CACHE.computeIfAbsent(
            new FieldKey(target.getClass(), name),
            JeiReflectionIntegration::resolveField
        ).orElse(null);
        if (field == null) return null;
        try {
            return field.get(target);
        } catch (IllegalAccessException error) {
            return null;
        }
    }

    private static Optional<Field> resolveField(FieldKey key) {
        for (Class<?> type = key.type(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(key.name());
                if (field.trySetAccessible()) {
                    return Optional.of(field);
                }
                return Optional.empty();
            } catch (NoSuchFieldException ignored) {
            }
        }
        return Optional.empty();
    }
}
