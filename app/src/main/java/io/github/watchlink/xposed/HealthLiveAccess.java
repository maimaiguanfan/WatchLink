package io.github.watchlink.xposed;

import androidx.annotation.RequiresApi;
import io.github.watchlink.live.LiveDeliverySources;
import io.github.watchlink.live.LiveWindowPayload;
import io.github.watchlink.live.PantanalFluidParser;
import io.github.watchlink.live.SourceGate;
import java.lang.reflect.Method;

/** Read Health's native switches on the PhoneService worker, before claiming the native callback. */
final class HealthLiveAccess {
    enum Decision { ALLOWED, MASTER_DENIED, APP_DENIED, ORIGIN_DENIED, ACCESS_UNAVAILABLE, SOURCE_DISABLED }

    private final Method master;
    private final Method application;

    HealthLiveAccess(Method master, Method application) {
        this.master = master;
        this.application = application;
    }

    @RequiresApi(34)
    static HealthLiveAccess resolve(AlarmObserverInstaller installer, HealthSymbolResolver.Symbols symbols) {
        HealthWechatSymbols names = HealthWechatSymbols.resolve(symbols);
        if (names == null) return null;
        try {
            Class<?> provider = installer.target(HealthWechatTakeover.PROVIDER);
            return new HealthLiveAccess(installer.staticMethod(provider,names.master(),boolean.class),
                    installer.staticMethod(provider,names.appEnabled(),boolean.class,String.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    Decision evaluate(LiveWindowPayload card) {
        return evaluate(card, false);
    }

    Decision evaluate(LiveWindowPayload card, boolean independentDelivery) {
        return evaluate(card, independentDelivery, SourceGate.UNSET);
    }

    static boolean independentCandidate(LiveWindowPayload card) {
        return LiveWindowPayload.SOURCE_UMS.equals(card.source())
                && LiveWindowPayload.EVENT_DELIVERY.equals(card.eventType())
                && LiveDeliverySources.eligible(card)
                && PantanalFluidParser.isConcretePackage(card.packageName())
                && !PantanalFluidParser.isExcludedPackage(card.packageName())
                && !PantanalFluidParser.isExcludedPackage(card.originPackage());
    }

    /**
     * Per-source gate matrix:
     * <ul>
     *   <li>{@link SourceGate#OFF}: {@link Decision#SOURCE_DISABLED} before any reflection — an
     *       explicit user choice must not depend on Health classes being resolvable;</li>
     *   <li>{@link SourceGate#ON}: {@link Decision#ALLOWED} after the Health master check — an
     *       explicit allow skips per-app/origin denials but never the Health fluid-cloud master
     *       switch;</li>
     *   <li>{@link SourceGate#UNSET}: original behavior (independent-delivery opt-in, then
     *       per-app and origin checks);</li>
     *   <li>any reflection failure: fail-closed {@link Decision#ACCESS_UNAVAILABLE}.</li>
     * </ul>
     */
    Decision evaluate(LiveWindowPayload card, boolean independentDelivery, SourceGate gate) {
        if (gate == SourceGate.OFF) return Decision.SOURCE_DISABLED;
        try {
            if (!Boolean.TRUE.equals(master.invoke(null))) return Decision.MASTER_DENIED;
            if (gate == SourceGate.ON) return Decision.ALLOWED;
            String pkg = card.packageName();
            String origin = card.originPackage();
            // The separate opt-in covers only a delivery from authenticated UMS, including
            // after correlation. It never claims a notification or authorizes another publisher.
            boolean independent = independentDelivery && independentCandidate(card);
            if (!independent && PantanalFluidParser.isConcretePackage(pkg) && !Boolean.TRUE.equals(application.invoke(null,pkg)))
                return Decision.APP_DENIED;
            if (!origin.equals(pkg) && PantanalFluidParser.isConcretePackage(origin)
                    && !Boolean.TRUE.equals(application.invoke(null,origin))) return Decision.ORIGIN_DENIED;
            return Decision.ALLOWED;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Decision.ACCESS_UNAVAILABLE;
        }
    }
}
