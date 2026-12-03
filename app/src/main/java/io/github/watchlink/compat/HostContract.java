package io.github.watchlink.compat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Validate the actual host ABI, independently of package version labels. */
public final class HostContract {
    private HostContract() {}

    public static Method instance(Class<?> owner, String name, Class<?> returns, Class<?>... args)
            throws NoSuchMethodException {
        return check(owner.getMethod(name, args), returns, false);
    }

    public static Method declaredInstance(Class<?> owner, String name, Class<?> returns, Class<?>... args)
            throws NoSuchMethodException {
        return check(owner.getDeclaredMethod(name, args), returns, true);
    }

    private static Method check(Method method, Class<?> returns, boolean concrete) throws NoSuchMethodException {
        int flags = method.getModifiers();
        if (method.getReturnType() != returns || Modifier.isStatic(flags)
                || concrete && Modifier.isAbstract(flags)) {
            throw new NoSuchMethodException("Host method contract changed");
        }
        return method;
    }
}
