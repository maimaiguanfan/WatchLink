package io.github.watchlink.xposed;
import org.junit.Test;
import org.junit.Assume;
import static org.junit.Assert.*;
public class OHealthSymbolResolverTest {
    @Test public void optionalInstalledApkContractsResolveUniquely() throws Exception {
        String apk=System.getenv("WATCHLINK_OHEALTH_APK"); Assume.assumeTrue(apk!=null);
        var symbols=OHealthSymbolResolver.resolve(null,apk);
        assertTrue("Missing anchors: "+symbols.keySet(),symbols.keySet().containsAll(OHealthSymbolResolver.REQUIRED));
        for(String tag:OHealthSymbolResolver.DEVICE_TAGS){assertNotNull(tag,symbols.get("DeviceMenu:"+tag));System.out.println(tag+"="+symbols.get("DeviceMenu:"+tag));}
        for(String key:new java.util.TreeSet<>(OHealthPanelSymbols.KEYS)){assertNotNull(key,symbols.get(key));System.out.println(key+"="+symbols.get(key));}
        for(String key:new java.util.TreeSet<>(OHealthEcgSymbols.KEYS)){assertNotNull(key,symbols.get(key));System.out.println(key+"="+symbols.get(key));}
        for(String key:new java.util.TreeSet<>(OHealthPhoneSymbols.KEYS)){assertNotNull(key,symbols.get(key));System.out.println(key+"="+symbols.get(key));}
        if (is613(symbols)) {
            verify613Symbols(symbols);
            return;
        }
        assertEquals("com.heytap.health.wallet.utils.j#o",symbols.get("UiAccount"));
        assertEquals("u",symbols.get("DeviceSelectedId"));
        assertEquals("j60.h0#k",symbols.get("PhoneSleepCardBind"));
        assertEquals("bq.r#i",symbols.get("PhoneDailyPermissionBind"));
        assertEquals("com.heytap.sports.record.details.cards.m4#i",symbols.get("PhoneSportPermissionBind"));
        assertEquals("com.heytap.sports.record.details.cards.m4#t",symbols.get("PhoneSportPermissionRender"));
        assertTrue(symbols.containsKey("WristTemperatureCard"));
        assertTrue(symbols.containsKey("HrvRepository"));
        for(String key:java.util.List.of("SleepScoreAlgorithm","HrvPreviewMode","HrvPreviewData","HomePullRefresh","HomeBaseCard","HomeBaseCardBind","HomeBaseCardRefresh","HomeCardClasses"))assertNotNull(key,symbols.get(key));
        assertTrue(symbols.get("HomeCardClasses").split(";").length>=10);
    }

    // The standalone APK contract checker supplies either version as WATCHLINK_OHEALTH_APK.
    static boolean is613(java.util.Map<String, String> symbols) {
        return "com.heytap.health.sleepcheck.jni.SleepAnalysisAlgorithm#sleepScoreOnly".equals(symbols.get("SleepScoreAlgorithm"));
    }

    static void verify613Symbols(java.util.Map<String, String> symbols) {
        var missing = new java.util.HashSet<>(OHealthSymbolResolver.REQUIRED);
        missing.removeAll(symbols.keySet());
        assertTrue("Missing 6.13.4 contracts " + missing, missing.isEmpty());
        assertEquals("isNeedOffsets", symbols.get("EcgPreviewBorder"));
        assertEquals("com.heytap.health.export.HealthServiceImpl#p4", symbols.get("EcgPreviewStyle"));
        assertEquals("l", symbols.get("HomeBaseCardBind"));
        assertEquals("jm.p#i", symbols.get("PhoneDailyPermissionBind"));
        assertEquals("com.heytap.health.step.detail.ui.stephistory2.detailitem.r#b", symbols.get("PhoneStepCardBind"));
        assertEquals("com.heytap.health.sleepcheck.jni.SleepAnalysisAlgorithm#sleepScoreOnly", symbols.get("SleepScoreAlgorithm"));
        assertEquals("com.heytap.device.data.utils.q0#p", symbols.get("SportFileRead"));
        assertEquals("qg.a#h", symbols.get("UiAccount"));
        assertEquals("u", symbols.get("DeviceSelectedId"));
        assertEquals("s20.h0#k", symbols.get("PhoneSleepCardBind"));
        assertEquals("com.heytap.sports.record.details.cards.k4#i", symbols.get("PhoneSportPermissionBind"));
        assertEquals("com.heytap.sports.record.details.cards.k4#v", symbols.get("PhoneSportPermissionRender"));
    }
}
