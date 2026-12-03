package io.github.watchlink.compat;

import org.junit.Test;
import static org.junit.Assert.*;

public class HostContractTest {
    public static class BaselineHost {
        public String value(int key) { return "old"; }
    }
    public static class UpdatedHost {
        public String value(int key) { return "new"; }
    }
    public static class ChangedReturn {
        public Object value(int key) { return "changed"; }
    }
    public static class ChangedStatic {
        public static String value(int key) { return "changed"; }
    }
    public abstract static class AbstractHost {
        public abstract String value(int key);
    }
    public interface Provider { String value(int key); }

    @Test public void differentHostsWithSameAbiRemainUsable() throws Exception {
        assertEquals("old", HostContract.declaredInstance(BaselineHost.class, "value", String.class, int.class)
                .invoke(new BaselineHost(), 1));
        assertEquals("new", HostContract.declaredInstance(UpdatedHost.class, "value", String.class, int.class)
                .invoke(new UpdatedHost(), 1));
    }

    @Test public void returnStaticAndArgumentChangesFailBeforeHookInstallation() {
        assertThrows(NoSuchMethodException.class,
                () -> HostContract.declaredInstance(ChangedReturn.class, "value", String.class, int.class));
        assertThrows(NoSuchMethodException.class,
                () -> HostContract.declaredInstance(ChangedStatic.class, "value", String.class, int.class));
        assertThrows(NoSuchMethodException.class,
                () -> HostContract.instance(BaselineHost.class, "value", String.class, long.class));
    }

    @Test public void interfaceContractIsReadableButAbstractMethodCannotBeHooked() throws Exception {
        assertEquals(String.class, HostContract.instance(Provider.class, "value", String.class, int.class).getReturnType());
        assertThrows(NoSuchMethodException.class,
                () -> HostContract.declaredInstance(AbstractHost.class, "value", String.class, int.class));
    }
}
