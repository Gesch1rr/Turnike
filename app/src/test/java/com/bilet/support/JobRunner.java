package com.bilet.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;

public final class JobRunner {

    private final ApplicationContext context;
    private final MutableClock clock;

    public JobRunner(ApplicationContext context, MutableClock clock) {
        this.context = context;
        this.clock = clock;
    }

    public void run(String jobSimpleName) {
        run(jobSimpleName, clock.instant());
    }

    public void run(String jobSimpleName, Instant now) {
        Object bean = findBean(jobSimpleName);
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        Method method = findRunOnce(targetClass);
        method.setAccessible(true);
        try {
            method.invoke(bean, now);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Job failed: " + jobSimpleName, cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot invoke runOnce on " + jobSimpleName, e);
        }
    }

    public boolean exists(String jobSimpleName) {
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type = context.getType(name);
            if (type != null && type.getSimpleName().equals(jobSimpleName)) {
                return true;
            }
        }
        return false;
    }

    private Object findBean(String jobSimpleName) {
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type = context.getType(name);
            if (type != null && type.getSimpleName().equals(jobSimpleName)) {
                return context.getBean(name);
            }
        }
        throw new IllegalStateException("Job bean not found: " + jobSimpleName);
    }

    private static Method findRunOnce(Class<?> type) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredMethod("runOnce", Instant.class);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new IllegalStateException("runOnce(Instant) method not found on " + type.getName());
    }
}
